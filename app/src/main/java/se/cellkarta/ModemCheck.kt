package se.cellkarta

import android.content.Context
import android.os.Build
import java.util.concurrent.TimeUnit

/**
 * Kontrollerar med root om telefonen kan ge riktiga IMSI-varningar:
 *  - finns modemets felsökningskanal (/dev/diag) i Qualcomm-telefoner, som Rayhunter läser,
 *  - finns Androids egen varning för IMSI- och IMEI-frågor (Android 16, om modemet stöder den).
 * Bara läsning. Körs i bakgrunden.
 */
object ModemCheck {

    private const val SCRIPT =
        "id; echo ---; ls -l /dev/diag 2>&1; echo ---; getprop ro.soc.model; getprop ro.board.platform; echo ---; " +
            "settings list global 2>/dev/null | grep -i -E 'cellular_security|identifier_disclosure|null_cipher'; " +
            "settings list secure 2>/dev/null | grep -i -E 'cellular_security|identifier_disclosure|null_cipher'; echo ---; " +
            "dumpsys phone 2>/dev/null | grep -i -E 'IdentifierDisclosure|NullCipher|CellularSecurity|SecurityAlgorithm' | head -n 15"

    fun run(ctx: Context): String {
        val output = runCatching {
            val p = ProcessBuilder("su", "-c", SCRIPT).redirectErrorStream(true).start()
            p.outputStream.close()
            val text = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(30, TimeUnit.SECONDS)) { p.destroy(); null } else text
        }.getOrNull()
        if (output == null || !output.contains("uid=0")) return ctx.getString(R.string.modem_no_root)

        val parts = output.split("---").map { it.trim() }
        val diag = parts.getOrNull(1).orEmpty()
        val chip = parts.getOrNull(2).orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val sys = (parts.getOrNull(3).orEmpty() + "\n" + parts.getOrNull(4).orEmpty())
            .lines().map { it.trim() }.filter { it.isNotEmpty() }

        val lines = ArrayList<String>()
        val hasDiag = diag.isNotEmpty() && !diag.contains("No such file", ignoreCase = true)
        lines += ctx.getString(if (hasDiag) R.string.modem_diag_yes else R.string.modem_diag_no)
        val release = Build.VERSION.RELEASE
        lines += when {
            Build.VERSION.SDK_INT < 36 -> ctx.tr(R.string.modem_android_old, release)
            sys.isNotEmpty() -> ctx.tr(R.string.modem_android16_yes, release)
            else -> ctx.tr(R.string.modem_android16_unknown, release)
        }
        if (chip.isNotEmpty()) lines += ctx.tr(R.string.modem_chip, chip.joinToString(" · "))
        if (hasDiag) lines += diag.lines().first()
        if (sys.isNotEmpty()) {
            lines += ""
            lines += ctx.getString(R.string.modem_found)
            lines += sys.take(15)
        }
        return lines.joinToString("\n")
    }
}
