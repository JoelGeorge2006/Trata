package app.trata.core.ble

import app.trata.core.readback.Keys
import app.trata.core.readback.ReadBack
import app.trata.core.readback.Utterance
import java.util.UUID

/**
 * Spec §4 GATT contract with the case. This is the BLE characteristic layout (STATUS/CONTROL), not the
 * 16-byte radio packet: packets are only ever built by packet/ (through WireMapper).
 */
object CaseGatt {
    val SERVICE: UUID = UUID.fromString("54524154-4100-4000-8000-000000000000")
    val TX: UUID = UUID.fromString("54524154-4100-4000-8000-000000000001")
    val STATUS: UUID = UUID.fromString("54524154-4100-4000-8000-000000000002")
    val CONTROL: UUID = UUID.fromString("54524154-4100-4000-8000-000000000003")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    const val NAME_PREFIX = "TRATA-"
    const val PING_INTERVAL_MS = 10_000L

    const val OP_PING: Byte = 0x01
    const val OP_ENTER_DISASTER: Byte = 0x02
    const val OP_STAND_DOWN: Byte = 0x03
    const val OP_SET_BARO_REF: Byte = 0x04

    /** ATT error the case returns for a bad CRC / type on TX. */
    const val ATT_INVALID_PACKET = 0x80
}

enum class CaseState(val code: Int) {
    IDLE(0), SENDING(1), RETRYING(2), DELIVERED(3), RESCUE_ACK(4), BEACON_FORCED_DEAD(5), BEACONING(6);
    companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } }
}

enum class CaseEvent(val code: Int) {
    NONE(0), BUTTON_SHORT(1), BUTTON_LONG(2), LOW_BATTERY(3);
    companion object { fun of(code: Int) = entries.firstOrNull { it.code == code } ?: NONE }
}

/** STATUS characteristic, 9 bytes (spec §4). */
data class CaseStatus(
    val state: CaseState?,
    val stateCode: Int,
    val event: CaseEvent,
    val lastSeq: Int,
    val ackLevel: Int,
    /** null = unknown (0xFF). */
    val etaMin: Int?,
    val instruction: Int,
    val deviceId: Int,
    val batteryPct: Int,
) {
    val deviceName: String get() = CaseGatt.NAME_PREFIX + "%04X".format(deviceId)

    companion object {
        fun parse(b: ByteArray): CaseStatus? {
            if (b.size < 9) return null
            fun u(i: Int) = b[i].toInt() and 0xFF
            return CaseStatus(
                state = CaseState.of(u(0)), stateCode = u(0), event = CaseEvent.of(u(1)), lastSeq = u(2),
                ackLevel = u(3), etaMin = u(4).takeIf { it != 0xFF }, instruction = u(5),
                deviceId = (u(6) shl 8) or u(7), batteryPct = u(8),
            )
        }
    }
}

/**
 * Spec §5.8: what the phone says when STATUS changes. Stateful per SOS conversation
 * ("trying again" is spoken once, at the first retry, not on every attempt).
 */
class CaseFeedback {
    private var last: CaseStatus? = null
    private var saidTryingAgain = false

    /** Call when the phone sends a new SOS: the retry clip may be spoken again for it. */
    fun newSos() { saidTryingAgain = false }

    /** Returns what to say for this notify, or null. */
    fun onStatus(s: CaseStatus): Utterance? {
        val prev = last
        last = s
        val changed = prev == null || prev.stateCode != s.stateCode || prev.ackLevel != s.ackLevel ||
            prev.etaMin != s.etaMin || prev.instruction != s.instruction
        val say = mutableListOf<List<String>>()
        if (changed) when (s.state) {
            CaseState.DELIVERED -> say += listOf(Keys.RECEIVED)
            CaseState.RESCUE_ACK -> say += ReadBack.rescueAck(s.etaMin, s.instruction).groups
            CaseState.RETRYING -> if (!saidTryingAgain) { saidTryingAgain = true; say += listOf(Keys.TRYING_AGAIN) }
            CaseState.BEACONING -> say += listOf(Keys.NOT_DELIVERED)
            else -> Unit
        }
        if (s.event == CaseEvent.LOW_BATTERY && prev?.event != CaseEvent.LOW_BATTERY) say += listOf(Keys.BATTERY_LOW)
        return if (say.isEmpty()) null else Utterance(say)
    }
}
