package app.trata.core.alert

import app.trata.core.wire.WireMapper

/** Delivers an alert to the case. Phase 1: [LogSender]. Later: BleSender (spec §4). */
interface AlertSender {
    /** Must never throw: an SOS path cannot crash on a transport error. */
    suspend fun send(alert: TrataAlert, kind: SendKind, profile: MedicalProfile? = null): SendResult
}

sealed interface SendResult {
    /** The bytes that were (or would be) written, as uppercase hex. Phone packets carry device 0 / seq 0. */
    val packetHex: String?

    data class Accepted(override val packetHex: String, val transport: String) : SendResult
    data class Failed(override val packetHex: String?, val reason: String) : SendResult
}

/**
 * Logs every alert plus the packet it would produce. No radio, no network.
 * [log] is injected so `core` stays Android-free (the phone module passes Logcat + a JSONL file).
 */
class LogSender(private val log: (String) -> Unit) : AlertSender {
    override suspend fun send(alert: TrataAlert, kind: SendKind, profile: MedicalProfile?): SendResult =
        try {
            val bytes = when (kind) {
                SendKind.PROFILE -> WireMapper.encodeProfile(profile ?: MedicalProfile())
                else -> WireMapper.encodeAlert(alert, kind)
            }
            val hex = WireMapper.hex(bytes)
            log("send kind=$kind hex=$hex alert=$alert" + if (kind == SendKind.PROFILE) " profile=$profile" else "")
            SendResult.Accepted(hex, transport = "log")
        } catch (e: Exception) {
            log("send kind=$kind FAILED ${e.message} alert=$alert")
            SendResult.Failed(null, e.message ?: e.toString())
        }
}
