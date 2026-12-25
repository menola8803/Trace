package se.cellkarta

import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.CellSignalStrengthNr
import java.util.Locale

/**
 * En cell som telefonen hör just nu.
 * Nyckeln har samma format som OpenCellID (radio:mcc:mnc:område:cell),
 * så att den kan jämföras direkt mot referensdatan.
 */
data class CellObs(
    val radio: String,
    val mcc: Int,
    val mnc: Int,
    val area: Int,
    val cid: Long,
    val dbm: Int?,
    val registered: Boolean,
    /** Avstånd till antennen enligt Timing Advance, i meter. Bara för den anslutna cellen, och bara ibland. */
    val taM: Double? = null,
) {
    val key: String get() = "$radio:$mcc:$mnc:$area:$cid"

    fun label(): String = Texts.cellLabel(key)

    fun describe(): String = label() + (dbm?.let { " · $it dBm" } ?: "")
}

/**
 * En cell som telefonen hör, även grannar utan fullständigt ID. Grannar känns igen på sitt
 * fysiska nummer ([pci]: PCI i 4G och 5G, PSC i 3G, BSIC i 2G) och kanal.
 * [key] finns bara när hela ID:t är känt.
 */
data class HeardCell(
    val radio: String,
    val pci: Int?,
    val channel: Int?,
    val dbm: Int?,
    val registered: Boolean,
    val key: String?,
    val area: Int?,
    val mcc: Int?,
    val mnc: Int?,
) {
    /** Grannens kortnamn, till exempel "4G PCI 123 · 6300" (kanal sist). */
    val shortId: String get() = buildString {
        append(Net.of("$radio:").digit).append("G")
        pci?.let { append(" PCI ").append(it) }
        channel?.let { append(" · ").append(it) }
    }
}

object CellReader {

    fun parse(list: List<CellInfo>): List<CellObs> = list.mapNotNull(::parseOne)

    /** Alla celler telefonen hör, anslutna och grannar, starkast först. */
    fun heard(list: List<CellInfo>): List<HeardCell> = list.mapNotNull { info ->
        val full = parseOne(info)
        fun ok(v: Int) = v != CellInfo.UNAVAILABLE && v >= 0
        fun sig(v: Int) = if (v == CellInfo.UNAVAILABLE || v >= 0) null else v
        when (info) {
            is CellInfoLte -> info.cellIdentity.let { id ->
                HeardCell("LTE", id.pci.takeIf(::ok), id.earfcn.takeIf(::ok), sig(info.cellSignalStrength.dbm),
                    info.isRegistered, full?.key, full?.area, id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull())
            }
            is CellInfoNr -> (info.cellIdentity as CellIdentityNr).let { id ->
                HeardCell("NR", id.pci.takeIf(::ok), id.nrarfcn.takeIf(::ok), sig((info.cellSignalStrength as CellSignalStrengthNr).dbm),
                    info.isRegistered, full?.key, full?.area, id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull())
            }
            is CellInfoWcdma -> info.cellIdentity.let { id ->
                HeardCell("UMTS", id.psc.takeIf(::ok), id.uarfcn.takeIf(::ok), sig(info.cellSignalStrength.dbm),
                    info.isRegistered, full?.key, full?.area, id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull())
            }
            is CellInfoGsm -> info.cellIdentity.let { id ->
                HeardCell("GSM", id.bsic.takeIf(::ok), id.arfcn.takeIf(::ok), sig(info.cellSignalStrength.dbm),
                    info.isRegistered, full?.key, full?.area, id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull())
            }
            else -> null
        }
    }.sortedWith(compareByDescending<HeardCell> { it.registered }.thenByDescending { it.dbm ?: -200 })

    private fun parseOne(info: CellInfo): CellObs? = when (info) {
        is CellInfoLte -> {
            val id = info.cellIdentity
            // Ett steg i 4G är 16 Ts tur och retur, vilket motsvarar cirka 78 m till antennen.
            val ta = info.cellSignalStrength.timingAdvance
            build("LTE", id.mccString, id.mncString, id.tac, id.ci.toLong(),
                info.cellSignalStrength.dbm, info.isRegistered,
                if (ta in 0..1282) ta * 78.12 else null)
        }
        is CellInfoNr -> {
            val id = info.cellIdentity as CellIdentityNr
            val nci = id.nci
            if (nci == CellInfo.UNAVAILABLE_LONG) null
            else {
                val ss = info.cellSignalStrength as CellSignalStrengthNr
                // 5G anger Timing Advance i mikrosekunder tur och retur (Android 14 och senare): 150 m per µs.
                val taUs = if (android.os.Build.VERSION.SDK_INT >= 34) ss.timingAdvanceMicros else CellInfo.UNAVAILABLE
                build("NR", id.mccString, id.mncString, id.tac, nci, ss.dbm, info.isRegistered,
                    if (taUs in 0..1282) taUs * 150.0 else null)
            }
        }
        is CellInfoWcdma -> {
            val id = info.cellIdentity
            build("UMTS", id.mccString, id.mncString, id.lac, id.cid.toLong(),
                info.cellSignalStrength.dbm, info.isRegistered)
        }
        is CellInfoGsm -> {
            val id = info.cellIdentity
            build("GSM", id.mccString, id.mncString, id.lac, id.cid.toLong(),
                info.cellSignalStrength.dbm, info.isRegistered)
        }
        else -> null
    }

    /** Grannceller saknar ofta fullständigt ID. De hoppas över eftersom de inte går att jämföra. */
    private fun build(
        radio: String, mccS: String?, mncS: String?, area: Int, cid: Long,
        dbm: Int, registered: Boolean, taM: Double? = null,
    ): CellObs? {
        val mcc = mccS?.toIntOrNull() ?: return null
        val mnc = mncS?.toIntOrNull() ?: return null
        if (area == CellInfo.UNAVAILABLE || area < 0) return null
        if (cid < 0 || cid == CellInfo.UNAVAILABLE.toLong()) return null
        val signal = if (dbm == CellInfo.UNAVAILABLE || dbm >= 0) null else dbm
        return CellObs(radio, mcc, mnc, area, cid, signal, registered, if (registered) taM else null)
    }
}
