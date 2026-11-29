package app.trata.core.online

/**
 * Replies the base station sends by SMS when the phone has mobile network but no internet
 * (base/sms.py). They become the same [SosStatus] as an HTTP poll, so [StatusSpeech] speaks
 * them exactly like an online status change (voice first):
 *
 *   TRATA RCVD 6f1c2a ...                    → state "open"         → "message received"
 *   TRATA ACK 6f1c2a ETA15 I1 ...            → state "acknowledged" → "rescue team acknowledged", ETA, instruction
 *   TRATA CLOSED 6f1c2a resolved             → state "closed"       → "SOS closed"
 *
 * `ETA?` means no ETA. Text after the codes is for humans and ignored.
 */
sealed class SmsReply {
    abstract val sid: String

    data class Received(override val sid: String) : SmsReply()
    data class Acked(override val sid: String, val etaMin: Int?, val instruction: Int) : SmsReply()
    data class Closed(override val sid: String, val reason: String) : SmsReply()

    /** True if this reply is for the SOS with the given UUID (first 6 hex chars, dashes ignored). */
    fun matches(sosId: String): Boolean = sosId.replace("-", "").take(6).equals(sid, ignoreCase = true)

    /** Merge into the last known status. Never moves a closed SOS back to open. */
    fun applyTo(prev: SosStatus?, sosId: String, nowIso: String): SosStatus {
        val base = prev ?: SosStatus(id = sosId, state = "open", receivedAt = nowIso, updatedAt = nowIso)
        return when (this) {
            is Received -> base.copy(updatedAt = nowIso)
            is Acked -> base.copy(
                state = if (base.isClosed) base.state else "acknowledged",
                ack = Ack(at = nowIso, etaMin = etaMin, instruction = instruction),
                updatedAt = nowIso,
            )
            is Closed -> base.copy(state = "closed", closedAt = base.closedAt ?: nowIso, closeReason = reason, updatedAt = nowIso)
        }
    }

    companion object {
        private val RE = Regex("""\bTRATA\s+(RCVD|ACK|CLOSED)\s+([0-9a-fA-F]{6})\b(.*)""", RegexOption.DOT_MATCHES_ALL)
        private val ETA = Regex("""\bETA(\d{1,3}|\?)\b""")
        private val INSTR = Regex("""\bI(\d{1,2})\b""")

        fun parse(text: String): SmsReply? {
            val m = RE.find(text.trim()) ?: return null
            val sid = m.groupValues[2].lowercase()
            val rest = m.groupValues[3]
            return when (m.groupValues[1]) {
                "RCVD" -> Received(sid)
                "ACK" -> {
                    val eta = ETA.find(rest)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..254 }
                    val instr = INSTR.find(rest)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..8 } ?: 0
                    Acked(sid, eta, instr)
                }
                else -> Closed(sid, rest.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotBlank() } ?: "resolved")
            }
        }
    }
}
