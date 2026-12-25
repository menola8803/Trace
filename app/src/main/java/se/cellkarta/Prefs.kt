package se.cellkarta

import android.content.Context
import androidx.core.content.edit

/**
 * Inställningar som sparas privat i appen. Säkerhetskopiering är avstängd i manifestet,
 * så OpenCellID-nyckeln lämnar aldrig telefonen.
 */
object Prefs {

    private const val FILE = "cellkarta"
    private const val KEY_API = "opencellid_key"
    private const val KEY_AUTO_UPDATE = "auto_update"
    private const val KEY_LANGUAGE = "language"
    private const val KEY_STORAGE_INFO = "storage_info_shown"
    private const val KEY_MAST_TIP = "mast_tip_shown"
    private const val KEY_EVENTS_SEEN = "events_seen"
    private const val KEY_MAST_DETAILS = "mast_details"
    private const val KEY_THEME = "theme"
    private const val KEY_TRI_MODE = "tri_mode"
    private const val KEY_TA = "timing_advance"
    private const val KEY_TRAFFIC = "app_traffic"
    private const val KEY_DNS_LOG = "dns_log"

    const val THEME_DARK = "dark"
    const val THEME_BEIGE = "beige"

    /** Triangulering: av, vid behov eller med fast intervall i minuter. */
    const val TRI_OFF = 0
    const val TRI_ON_DEMAND = -1
    /** Hittar masterna själv medan du spelar in och placerar ut dem på kartan. */
    const val TRI_AUTO = -2
    private const val KEY_LAST_UPDATE_CHECK = "last_update_check"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun apiKey(ctx: Context): String? = sp(ctx).getString(KEY_API, null)?.takeIf { it.isNotBlank() }

    fun setApiKey(ctx: Context, key: String?) = sp(ctx).edit {
        if (key.isNullOrBlank()) remove(KEY_API) else putString(KEY_API, key.trim())
    }

    fun autoUpdate(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_AUTO_UPDATE, true)

    fun setAutoUpdate(ctx: Context, on: Boolean) = sp(ctx).edit { putBoolean(KEY_AUTO_UPDATE, on) }

    fun lastUpdateCheck(ctx: Context): Long = sp(ctx).getLong(KEY_LAST_UPDATE_CHECK, 0L)

    fun setLastUpdateCheck(ctx: Context, ts: Long) = sp(ctx).edit { putLong(KEY_LAST_UPDATE_CHECK, ts) }

    /** Engelska är alltid förvalt. Svenska väljs under Inställningar → Språk. */
    fun language(ctx: Context): String = sp(ctx).getString(KEY_LANGUAGE, null) ?: Lang.EN

    fun setLanguage(ctx: Context, tag: String) = sp(ctx).edit { putString(KEY_LANGUAGE, tag) }

    fun storageInfoShown(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_STORAGE_INFO, false)

    fun setStorageInfoShown(ctx: Context) = sp(ctx).edit { putBoolean(KEY_STORAGE_INFO, true) }

    fun mastTipShown(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_MAST_TIP, false)

    fun setMastTipShown(ctx: Context) = sp(ctx).edit { putBoolean(KEY_MAST_TIP, true) }

    /** Tidpunkten då användaren senast tittade på händelselistan. */
    fun eventsSeen(ctx: Context): Long = sp(ctx).getLong(KEY_EVENTS_SEEN, 0L)

    fun setEventsSeen(ctx: Context, ts: Long) = sp(ctx).edit { putLong(KEY_EVENTS_SEEN, ts) }

    /** Visa mastinformation (operatör, mast, sektor, uppskattad plats, CellMapper). Av från början. */
    fun mastDetails(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_MAST_DETAILS, false)

    fun setMastDetails(ctx: Context, on: Boolean) = sp(ctx).edit { putBoolean(KEY_MAST_DETAILS, on) }

    /** Mörkt tema är förvalt, som i Alif. */
    fun theme(ctx: Context): String = sp(ctx).getString(KEY_THEME, null) ?: THEME_DARK

    fun setTheme(ctx: Context, name: String) = sp(ctx).edit { putString(KEY_THEME, name) }

    /** TRI_OFF, TRI_ON_DEMAND eller antal minuter mellan beräkningarna. Av från början. */
    fun triMode(ctx: Context): Int = sp(ctx).getInt(KEY_TRI_MODE, TRI_OFF).let { if (it > 0) TRI_AUTO else it }

    fun setTriMode(ctx: Context, mode: Int) = sp(ctx).edit { putInt(KEY_TRI_MODE, mode) }

    /** Exakt avstånd med Timing Advance: håller mobildata igång under inspelning. Av från början. */
    fun timingAdvance(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_TA, false)

    fun setTimingAdvance(ctx: Context, on: Boolean) = sp(ctx).edit { putBoolean(KEY_TA, on) }

    /** Apptrafik: data per app. Av från början. */
    fun appTraffic(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_TRAFFIC, false)

    fun setAppTraffic(ctx: Context, on: Boolean) = sp(ctx).edit { putBoolean(KEY_TRAFFIC, on) }

    /** Logga servernamn med det lokala VPN:et. Av från början. */
    fun dnsLog(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_DNS_LOG, false)

    fun setDnsLog(ctx: Context, on: Boolean) = sp(ctx).edit { putBoolean(KEY_DNS_LOG, on) }

    /** Live-kartans senaste utsnitt: latitud, longitud och zoom. */
    fun mapView(ctx: Context): Triple<Double, Double, Double>? {
        val p = sp(ctx)
        if (!p.contains("map_zoom")) return null
        return Triple(
            java.lang.Double.longBitsToDouble(p.getLong("map_lat", 0L)),
            java.lang.Double.longBitsToDouble(p.getLong("map_lon", 0L)),
            java.lang.Double.longBitsToDouble(p.getLong("map_zoom", 0L)),
        )
    }

    fun setMapView(ctx: Context, lat: Double, lon: Double, zoom: Double) = sp(ctx).edit {
        putLong("map_lat", java.lang.Double.doubleToRawLongBits(lat))
        putLong("map_lon", java.lang.Double.doubleToRawLongBits(lon))
        putLong("map_zoom", java.lang.Double.doubleToRawLongBits(zoom))
    }

    /** Spara grannceller (fysiskt nummer, kanal, signal) under inspelning. Av från början. */
    fun saveNeighbors(ctx: Context): Boolean = sp(ctx).getBoolean("save_neighbors", false)

    fun setSaveNeighbors(ctx: Context, on: Boolean) = sp(ctx).edit { putBoolean("save_neighbors", on) }

    const val TA_ALWAYS = 0
    const val TA_LIVE_ONLY = 1
    const val TA_CYCLE = 2

    /** När Timing Advance håller mobildatan igång: hela tiden, bara vid liveinspelning, eller växlande. */
    fun taMode(ctx: Context): Int = sp(ctx).getInt("ta_mode", TA_ALWAYS)

    fun setTaMode(ctx: Context, mode: Int) = sp(ctx).edit { putInt("ta_mode", mode) }
}
