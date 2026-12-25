package se.cellkarta

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.telephony.CellInfo
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.log10
import kotlin.math.max

/**
 * Live: alla celler telefonen hör just nu, starkast först, med en stapel per cell.
 * Celler med känd mast får ett streck där signalen borde ligga utifrån avståndet. Okända celler,
 * nya områdesnummer, 2G och onormalt starka celler markeras. När flera tecken sammanfaller visas
 * en varning: så brukar en falsk basstation (IMSI-catcher) synas. Det är tecken, inte bevis.
 */
class LivePanel(private val act: BaseActivity, private val root: FrameLayout) {

    private enum class Status { OK, ODD, ALERT, NEIGHBOR }

    private data class Row(val cell: HeardCell, val status: Status, val expected: Int?, val calibrated: Boolean, val reasons: List<String>)

    /** Det som inte ändras från sekund till sekund, per cell: hämtas från databasen högst en gång i minuten. */
    private data class Info(
        val known: Boolean, val seen: Boolean, val areaKnown: Boolean,
        val mast: Pair<Double, Double>?, val samples: List<Triple<Double, Double, Int>>, val at: Long,
    )

    private val d = act.resources.displayMetrics.density
    private val db by lazy { CellDb.get(act) }
    private val tm by lazy { act.getSystemService(TelephonyManager::class.java) }
    private val lm by lazy { act.getSystemService(LocationManager::class.java) }
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val infos = java.util.concurrent.ConcurrentHashMap<String, Info>()
    private val history = ArrayList<SignalChart.Point>()
    private var noNeighbors = 0
    private var view: FrameLayout? = null
    private lateinit var list: LinearLayout
    private lateinit var warning: TextView
    private lateinit var chart: SignalChart

    val isOpen get() = view != null

    /** Anropas när panelen öppnas eller stängs, till exempel för bakåtknappen. */
    var onChange: ((Boolean) -> Unit)? = null

    private fun color(res: Int) = ContextCompat.getColor(act, res)

    private fun text(s: String, colorRes: Int, sp: Float, bold: Boolean = false) = TextView(act).apply {
        text = s
        textSize = sp
        setTextColor(color(colorRes))
        if (bold) typeface = ResourcesCompat.getFont(act, R.font.jakarta_bold)
        setLineSpacing(2f * d, 1f)
    }

    fun open() {
        if (view != null) return
        val sheet = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(act, R.drawable.bg_panel)
            isClickable = true
            setPadding((20 * d).toInt(), (14 * d).toInt(), (12 * d).toInt(), (16 * d).toInt())
        }
        sheet.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                addView(text(act.getString(R.string.live_title), R.color.ink, 20f, bold = true))
                addView(text(act.getString(R.string.live_sub), R.color.muted, 12.5f))
            })
            addView(ImageButton(act).apply {
                setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
                setColorFilter(color(R.color.ink))
                background = null
                contentDescription = act.getString(R.string.close)
                layoutParams = LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt())
                setOnClickListener { close() }
            })
        })
        warning = text(act.getString(R.string.live_waiting), R.color.muted, 13.5f, bold = true).apply {
            setPadding(0, (10 * d).toInt(), (8 * d).toInt(), 0)
        }
        sheet.addView(warning)
        sheet.addView(text(act.getString(R.string.live_chart), R.color.dim, 11.5f).apply { setPadding(0, (10 * d).toInt(), 0, 0) })
        chart = SignalChart(act).apply { layoutParams = LinearLayout.LayoutParams(-1, (86 * d).toInt()).apply { rightMargin = (8 * d).toInt() } }
        sheet.addView(chart)
        list = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        sheet.addView(ScrollView(act).apply {
            layoutParams = LinearLayout.LayoutParams(-1, (act.resources.displayMetrics.heightPixels * 0.36).toInt())
            addView(list)
        })
        sheet.addView(text(act.getString(R.string.live_note), R.color.dim, 11.5f).apply {
            setPadding(0, (8 * d).toInt(), (8 * d).toInt(), 0)
        })

        val scrim = FrameLayout(act).apply {
            setBackgroundColor(color(R.color.scrim))
            elevation = 22 * d
            isClickable = true
            setOnClickListener { close() }
            addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        view = scrim
        onChange?.invoke(true)
        poll()
    }

    fun close() {
        handler.removeCallbacksAndMessages(null)
        val wasOpen = view != null
        view?.let { root.removeView(it) }
        view = null
        if (wasOpen) onChange?.invoke(false)
    }

    private val next = Runnable { poll() }

    @SuppressLint("MissingPermission")
    private fun poll() {
        if (view == null) return
        if (ContextCompat.checkSelfPermission(act, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            warning.text = act.getString(R.string.live_need_permission)
            return
        }
        try {
            tm.requestCellInfoUpdate(worker, object : TelephonyManager.CellInfoCallback() {
                override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                    handler.post { evaluate(cellInfo) }
                }

                override fun onError(errorCode: Int, detail: Throwable?) {
                    handler.post { evaluate(runCatching { tm.allCellInfo }.getOrNull().orEmpty()) }
                }
            })
        } catch (e: Exception) {
            evaluate(runCatching { tm.allCellInfo }.getOrNull().orEmpty())
        }
        handler.postDelayed(next, POLL_MS)
    }

    @SuppressLint("MissingPermission")
    private fun myLocation(): Location? = runCatching {
        val now = System.currentTimeMillis()
        lm.allProviders.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { now - it.time < 10 * 60_000L }
            .minByOrNull { it.accuracy + (now - it.time) / 1000f * 2f }
    }.getOrNull()

    private fun evaluate(raw: List<CellInfo>) {
        if (view == null) return
        val heard = CellReader.heard(raw)
        val loc = myLocation()
        act.lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) { runCatching { heard.map { row(it, loc) } }.getOrDefault(emptyList()) }
            show(rows)
        }
    }

    private fun info(c: HeardCell): Info? {
        val key = c.key ?: return null
        val now = System.currentTimeMillis()
        infos[key]?.takeIf { now - it.at < 60_000L }?.let { return it }
        val p = key.split(':')
        val known = db.knownPos(key) != null
        val siteKey = Triangulate.siteKeyOf(key)
        val found = siteKey?.let { db.found(it) }?.takeIf { it.quality != Triangulate.Quality.INSUFFICIENT }
        val mast = found?.let { it.lat to it.lon } ?: run {
            val site = Operators.mastId(key)?.second
            val cells = if (site != null && (p[0] == "LTE" || p[0] == "NR"))
                MastLookup.siteCells(db, p[0], p[1].toInt(), p[2].toInt(), site) else emptyList()
            if (cells.isNotEmpty()) cells.map { it.lat }.average() to cells.map { it.lon }.average() else db.knownPos(key)
        }
        return Info(
            known = known || found != null, seen = db.isSeen(key),
            areaKnown = db.areaKnown("${p[0]}:${p[1]}:${p[2]}:${p[3]}:"),
            mast = mast, samples = db.signalSamples(key, 300), at = now,
        ).also { infos[key] = it }
    }

    private fun row(c: HeardCell, loc: Location?): Row {
        val i = info(c) ?: return Row(c, Status.NEIGHBOR, null, false, emptyList())
        val reasons = ArrayList<String>()
        var status = Status.OK
        if (c.registered && c.radio == "GSM") { reasons += act.getString(R.string.live_reason_2g); status = Status.ALERT }
        if (!i.known && !i.seen) { reasons += act.getString(R.string.live_reason_unknown); status = Status.ALERT }
        if (!i.areaKnown) { reasons += act.tr(R.string.live_reason_area, (c.area ?: 0).toString()); status = Status.ALERT }

        // Väntad styrka: avståndet till masten och, om det finns, dina egna mätningar av cellen
        var expected: Int? = null
        var calibrated = false
        if (i.mast != null && loc != null) {
            val dist = max(30.0, Geo.km(loc.latitude, loc.longitude, i.mast.first, i.mast.second) * 1000)
            val own = i.samples.map { (la, lo, dbm) ->
                dbm + SLOPE * log10(max(30.0, Geo.km(la, lo, i.mast.first, i.mast.second) * 1000))
            }.sorted()
            val level = if (own.size >= 10) { calibrated = true; own[own.size / 2] } else GENERIC_LEVEL
            expected = (level - SLOPE * log10(dist)).toInt()
            val dev = (c.dbm ?: expected) - expected
            if (dev > (if (calibrated) 15 else 20)) {
                reasons += act.tr(R.string.live_reason_strong, dev)
                if (status == Status.OK) status = Status.ODD
            }
        }
        return Row(c, status, expected, calibrated, reasons)
    }

    private fun show(rows: List<Row>) {
        if (view == null) return
        list.removeAllViews()
        if (rows.isEmpty()) {
            warning.text = act.getString(R.string.live_no_cells)
            warning.setTextColor(color(R.color.muted))
            return
        }
        val serving = rows.firstOrNull { it.cell.registered }
        val neighbors = rows.count { !it.cell.registered }
        noNeighbors = if (serving != null && neighbors == 0) noNeighbors + 1 else 0

        // Varning när flera tecken sammanfaller för den anslutna cellen
        val signs = ArrayList<String>()
        var score = 0
        serving?.let { s ->
            score += s.reasons.size * 2
            if (s.status == Status.ODD && !s.calibrated) score -= 1
            signs += s.reasons
        }
        if (noNeighbors >= 3) { score += 1; signs += act.getString(R.string.live_reason_no_neighbors) }
        if (score >= 3) {
            warning.text = act.getString(R.string.live_alert_title) + ": " + signs.joinToString(", ")
            warning.setTextColor(color(R.color.danger))
        } else {
            warning.text = act.getString(R.string.live_calm) + if (signs.isNotEmpty()) " (" + signs.joinToString(", ") + ")" else ""
            warning.setTextColor(color(if (signs.isEmpty()) R.color.mint else R.color.gold))
        }

        // Kurva för den anslutna cellen, senaste fem minuterna
        val now = System.currentTimeMillis()
        serving?.cell?.dbm?.let { history += SignalChart.Point(now, it, serving.cell.key ?: serving.cell.shortId) }
        history.removeAll { now - it.ts > HISTORY_MS }
        chart.setData(now - HISTORY_MS, now, history.toList(), emptyList())
        chart.setCursor(now)

        rows.forEach { list.addView(rowView(it)) }
    }

    private fun rowView(r: Row): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, (10 * d).toInt(), (8 * d).toInt(), 0)
        val c = r.cell
        val name = if (c.key != null) {
            val p = c.key.split(':')
            "${Net.of(c.key).digit}G · ${Operators.name(p[1].toInt(), p[2].toInt())} · CI ${p[4]}"
        } else c.shortId
        val tag = act.getString(if (c.registered) R.string.live_connected else R.string.live_neighbor)
        addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(text("$name  ·  $tag", if (c.registered) R.color.ink else R.color.muted, 13f, bold = c.registered).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(text(c.dbm?.let { "$it dBm" } ?: "–", R.color.ink, 13f, bold = true))
        })
        val barColor = when (r.status) {
            Status.OK -> color(R.color.mint)
            Status.ODD -> color(R.color.gold)
            Status.ALERT -> color(R.color.danger)
            Status.NEIGHBOR -> color(R.color.dim)
        }
        addView(Bar(act, c.dbm, r.expected, barColor).apply {
            layoutParams = LinearLayout.LayoutParams(-1, (14 * d).toInt()).apply { topMargin = (4 * d).toInt() }
        })
        val sub = buildList {
            r.expected?.let { add(act.tr(if (r.calibrated) R.string.live_expected_own else R.string.live_expected, it)) }
            addAll(r.reasons)
        }
        if (sub.isNotEmpty()) addView(text(sub.joinToString(" · "), when (r.status) {
            Status.ALERT -> R.color.danger
            Status.ODD -> R.color.gold
            else -> R.color.dim
        }, 11.5f).apply { setPadding(0, (2 * d).toInt(), 0, 0) })
    }

    /** Stapel från −130 till −50 dBm, med ett streck där signalen borde ligga. */
    private class Bar(ctx: Context, val dbm: Int?, val expected: Int?, val fill: Int) : View(ctx) {
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(ctx, R.color.line) }
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
        private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(ctx, R.color.ink); strokeWidth = 2.5f * ctx.resources.displayMetrics.density
        }
        private fun x(v: Int) = width * ((v + 130).coerceIn(0, 80) / 80f)
        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            val top = h * 0.25f; val bottom = h * 0.75f
            val r = (bottom - top) / 2
            canvas.drawRoundRect(RectF(0f, top, width.toFloat(), bottom), r, r, track)
            dbm?.let { canvas.drawRoundRect(RectF(0f, top, max(x(it), bottom - top), bottom), r, r, bar) }
            expected?.let { val ex = x(it); canvas.drawLine(ex, 0f, ex, h, mark) }
        }
    }

    companion object {
        private const val POLL_MS = 3_000L
        private const val HISTORY_MS = 5 * 60_000L
        /** Hur mycket signalen avtar per tiofaldigt avstånd, i dB. */
        private const val SLOPE = 28.0
        /** Vanlig nivå i stad: cirka −80 dBm på 200 m och −100 dBm på 1 km. */
        private const val GENERIC_LEVEL = -15.6
    }
}
