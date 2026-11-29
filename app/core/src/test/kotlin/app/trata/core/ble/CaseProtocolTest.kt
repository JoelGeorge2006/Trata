package app.trata.core.ble

import app.trata.core.alert.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CaseProtocolTest {
    private fun status(state: Int, event: Int = 0, ack: Int = 0, eta: Int = 0xFF, instr: Int = 0, batt: Int = 90) =
        byteArrayOf(state.toByte(), event.toByte(), 8, ack.toByte(), eta.toByte(), instr.toByte(), 0x4A, 0x2F, batt.toByte())

    @Test
    fun `parse status`() {
        val s = CaseStatus.parse(status(4, ack = 2, eta = 15, instr = 1))!!
        assertEquals(CaseState.RESCUE_ACK, s.state)
        assertEquals(2, s.ackLevel)
        assertEquals(15, s.etaMin)
        assertEquals(1, s.instruction)
        assertEquals(0x4A2F, s.deviceId)
        assertEquals("TRATA-4A2F", s.deviceName)
        assertNull(CaseStatus.parse(status(3).copyOf(8)))
        assertNull(CaseStatus.parse(status(3))!!.etaMin)
    }

    @Test
    fun `uuids follow spec 4`() {
        assertEquals("54524154-4100-4000-8000-000000000001", CaseGatt.TX.toString())
        assertEquals("54524154-4100-4000-8000-000000000003", CaseGatt.CONTROL.toString())
    }

    @Test
    fun `voice feedback per spec 5_8`() {
        val f = CaseFeedback()
        f.newSos()
        assertNull(f.onStatus(CaseStatus.parse(status(1))!!))
        assertEquals(listOf("trying_again"), f.onStatus(CaseStatus.parse(status(2))!!)!!.keys)
        assertNull(f.onStatus(CaseStatus.parse(status(1))!!))
        assertNull(f.onStatus(CaseStatus.parse(status(2))!!), "trying again only once per SOS")
        assertEquals(listOf("received"), f.onStatus(CaseStatus.parse(status(3, ack = 1))!!)!!.keys)
        assertNull(f.onStatus(CaseStatus.parse(status(3, ack = 1))!!), "no repeat on an unchanged notify")
        val rescue = f.onStatus(CaseStatus.parse(status(4, ack = 2, eta = 15, instr = 1))!!)!!
        assertEquals(listOf("rescue_ack", "num_15", "minutes", "instr_1"), rescue.keys)
        assertEquals(
            "बचाव दल ने संदेश देख लिया है। मदद आ रही है।, 15 मिनट में, मदद आ रही है। जहां हैं वहीं रहिए।",
            rescue.text(Language.HINDI),
        )
        assertEquals(listOf("not_delivered"), CaseFeedback().onStatus(CaseStatus.parse(status(6))!!)!!.keys)
        assertEquals(listOf("battery_low"), CaseFeedback().onStatus(CaseStatus.parse(status(0, event = 3))!!)!!.keys)
        assertEquals(listOf("rescue_ack"), CaseFeedback().onStatus(CaseStatus.parse(status(4, ack = 2))!!)!!.keys)
    }
}
