package app.trata.core.online

import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.TrataAlert
import app.trata.core.alert.Urgency
import java.util.Locale

/**
 * The SMS fallback of API.md: one ASCII message, ≤160 chars, no transcript.
 * `TRATA SOS 6f1c2a CRIT collapse P3 I1 F3 DIAB 14:03 maps.google.com/?q=12.97160,77.59460`
 */
object SmsFormat {
    const val MAX = 160

    fun build(id: String, alert: TrataAlert, hhmm: String): String {
        val u = when (alert.urgency) { Urgency.CRITICAL -> "CRIT"; Urgency.HIGH -> "HIGH"; else -> "LOW" }
        val crisis = alert.crisisType?.name?.lowercase() ?: "?"
        val p = "P" + (alert.headcount?.toString() ?: "?")
        val i = "I" + (alert.injured?.toString() ?: "?")
        val f = "F" + when (val fl = alert.floor) { null -> "?"; 0 -> "G"; in Int.MIN_VALUE..-1 -> "B${-fl}"; else -> "$fl" }
        val med = buildList {
            if (MedicalFlag.DIABETIC_INSULIN in alert.medicalFlags) add("DIAB")
            if (MedicalFlag.CANNOT_WALK in alert.medicalFlags) add("NOWALK")
            if (MedicalFlag.SEVERE_ALLERGY in alert.medicalFlags) add("ALRG")
        }
        val loc = alert.lastKnownLocation?.let {
            "maps.google.com/?q=" + String.format(Locale.US, "%.5f,%.5f", it.lat, it.lon) + if (alert.locationIsManual) " (manual)" else ""
        } ?: "LOC?"
        val parts = listOf("TRATA SOS", id.replace("-", "").take(6), u, crisis, p, i, f) + med + listOf(hhmm, loc)
        val text = parts.joinToString(" ")
        // ASCII only (Hindi would force UCS-2 and a 70-char limit); never exceed one SMS.
        val ascii = text.filter { it.code in 0x20..0x7E }
        return if (ascii.length <= MAX) ascii else ascii.take(MAX)
    }

    /** No mobile data: the ASCII summary plus what the user said (the 10 s message, as text). Sent as multipart. */
    fun withMessage(id: String, alert: TrataAlert, hhmm: String, transcript: String?): String {
        val head = build(id, alert, hhmm)
        val said = transcript?.trim()?.take(240)?.takeIf { it.isNotEmpty() } ?: return head
        return "$head\nMSG: $said"
    }
}
