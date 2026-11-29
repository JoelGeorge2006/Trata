package app.trata.core.online

import app.trata.core.readback.Keys
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

class SmsReplyTest {
    private val id = "6f1c2a8e-3b4d-4c5e-9f00-1a2b3c4d5e6f"

    @Test fun parsesTheBaseStationReplies() {
        assertEquals(SmsReply.Received("6f1c2a"), SmsReply.parse("TRATA RCVD 6f1c2a Rescue team got your SOS. Stay where you are."))
        assertEquals(SmsReply.Acked("6f1c2a", 15, 1),
            SmsReply.parse("TRATA ACK 6f1c2a ETA15 I1 Rescue team acknowledged. ETA 15 min. Help is coming."))
        assertEquals(SmsReply.Acked("6f1c2a", null, 8), SmsReply.parse("TRATA ACK 6F1C2A ETA? I8"))
        assertEquals(SmsReply.Closed("6f1c2a", "resolved"), SmsReply.parse("TRATA CLOSED 6f1c2a resolved"))
        assertNull(SmsReply.parse("TRATA SOS 6f1c2a CRIT collapse"))
        assertNull(SmsReply.parse("hello"))
        assertTrue(SmsReply.parse("TRATA RCVD 6f1c2a")!!.matches(id))
    }

    @Test fun repliesSpeakLikeOnlineStatus() {
        val speech = StatusSpeech()
        val now = "2026-11-30T14:05:00+05:30"
        val s1 = SmsReply.parse("TRATA RCVD 6f1c2a")!!.applyTo(null, id, now)
        assertEquals("open", s1.state)
        assertEquals(listOf(listOf(Keys.RECEIVED)), speech.onStatus(s1)!!.groups)

        val s2 = SmsReply.parse("TRATA ACK 6f1c2a ETA15 I1")!!.applyTo(s1, id, now)
        assertEquals("acknowledged", s2.state)
        val said = speech.onStatus(s2)!!.groups.flatten()
        assertTrue(Keys.RESCUE_ACK in said && Keys.num(15) in said && Keys.MINUTES in said && Keys.instr(1) in said, "$said")

        assertNull(speech.onStatus(SmsReply.parse("TRATA ACK 6f1c2a ETA15 I1")!!.applyTo(s2, id, now))) // repeat: silent

        val s3 = SmsReply.parse("TRATA CLOSED 6f1c2a resolved")!!.applyTo(s2, id, now)
        assertTrue(s3.isClosed)
        assertEquals(listOf(listOf(Keys.CLOSED)), speech.onStatus(s3)!!.groups)
        assertTrue(SmsReply.parse("TRATA ACK 6f1c2a ETA5 I2")!!.applyTo(s3, id, now).isClosed) // never reopens
    }

    @Test fun ackWithoutEarlierReceivedStillSaysReceivedFirst() {
        val s = SmsReply.parse("TRATA ACK 6f1c2a ETA10 I2")!!.applyTo(null, id, "t")
        val g = StatusSpeech().onStatus(s)!!.groups
        assertEquals(listOf(Keys.RECEIVED), g.first())
    }
}
