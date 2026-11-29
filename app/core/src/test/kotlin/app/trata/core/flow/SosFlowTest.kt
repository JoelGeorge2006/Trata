package app.trata.core.flow

import app.trata.core.alert.AlertSender
import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.Language
import app.trata.core.alert.LatLon
import app.trata.core.alert.LogSender
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.SendKind
import app.trata.core.alert.SendResult
import app.trata.core.alert.TrataAlert
import app.trata.core.alert.Urgency
import app.trata.core.readback.Utterance
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import trata.packet.TrataPacket

class SosFlowTest {
    private var now = 0L
    private val clock = Clock { now }

    /** Scripted ears: each listen() returns the next line (null = silence) and advances the fake clock. */
    private inner class ScriptEars(vararg lines: String?) : Ears {
        val queue = ArrayDeque(lines.toList())
        val specs = mutableListOf<ListenSpec>()
        override suspend fun listen(spec: ListenSpec, onEvent: (EarEvent) -> Unit): Heard {
            specs += spec
            val text = if (queue.isEmpty()) null else queue.removeFirst()
            if (text == null) { now += spec.noSpeechTimeoutMs * 1_000_000; return Heard(null) }
            now += 3_000_000_000
            val end = now
            onEvent(EarEvent.SPEECH_ENDED)
            now += 900_000_000 // ASR time
            return Heard(text, speechEndNanos = end, asrDoneNanos = now, audioMs = 3000)
        }
    }

    private inner class FakeMouth(val fail: Boolean = false) : Mouth {
        val said = mutableListOf<List<String>>()
        override suspend fun say(u: Utterance, onStart: (Long) -> Unit) {
            if (fail) throw IllegalStateException("no TTS voice")
            now += 100_000_000
            onStart(now)
            said += u.keys
            now += 1_500_000_000
        }
    }

    private class Recorder(private val inner: AlertSender = LogSender {}) : AlertSender {
        val sent = mutableListOf<Pair<SendKind, TrataAlert>>()
        val hex = mutableListOf<String?>()
        override suspend fun send(alert: TrataAlert, kind: SendKind, profile: MedicalProfile?): SendResult {
            sent += kind to alert
            return inner.send(alert, kind, profile).also { hex += it.packetHex }
        }
    }

    private val demoProfile = MedicalProfile(setOf(MedicalFlag.DIABETIC_INSULIN), BloodGroup.O_POS)

    private fun ctx(profile: MedicalProfile? = demoProfile) = object : AlertContext {
        override suspend fun profile() = profile
        override suspend fun location() = LocationSnapshot(LatLon(12.9716, 77.5946), 30, false)
    }

    private val hindiDemo = "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।"

    @Test
    fun `demo yes path sends SOS, PROFILE, SOS_CONFIRMED with demo vector bytes`() = runTest {
        val sender = Recorder()
        val states = mutableListOf<FlowState>()
        val mouth = FakeMouth()
        var latency: Latency? = null
        SosFlow(Language.HINDI, ScriptEars(hindiDemo, "हाँ"), mouth, sender, ctx(), clock, { states += it }, { l, _ -> latency = l }).run()

        assertEquals(listOf(SendKind.SOS, SendKind.PROFILE, SendKind.SOS_CONFIRMED), sender.sent.map { it.first })
        val alert = sender.sent[0].second
        assertEquals(CrisisType.COLLAPSE, alert.crisisType)
        assertEquals(Urgency.CRITICAL, alert.urgency)
        assertEquals(
            "114A2F0707BB4F202E3FFF101E311C6E",
            TrataPacket.toHex(TrataPacket.stamp(TrataPacket.hexToBytes(sender.hex[0]!!), 0x4A2F, 7)),
        )
        assertEquals(Status.CONFIRMED, states.last().status)
        assertEquals(listOf("prompt"), mouth.said[0])
        assertEquals(listOf("num_3", "people", "num_1", "injured", "ord_3", "floor", "correct_q"), mouth.said[1])
        // End of speech → read-back start = ASR 900 ms + 100 ms TTS start; extraction is instant on the fake clock.
        assertEquals(1000L, latency!!.endToReadbackMs)
        assertTrue(latency!!.endToReadbackMs!! <= 3000)
    }

    @Test
    fun `no then correction sends a second SOS and its read-back`() = runTest {
        val sender = Recorder()
        val mouth = FakeMouth()
        SosFlow(Language.HINDI, ScriptEars(hindiDemo, "नहीं", "हम चार लोग हैं, कोई घायल नहीं, तीसरी मंज़िल", "हां"), mouth, sender, ctx(null), clock, {}).run()
        assertEquals(listOf(SendKind.SOS, SendKind.SOS, SendKind.SOS_CONFIRMED), sender.sent.map { it.first })
        assertEquals(4, sender.sent[1].second.headcount)
        assertEquals(0, sender.sent[1].second.injured)
        assertEquals(4, sender.sent[2].second.headcount)
        assertTrue(mouth.said.any { it == listOf("say_again") })
    }

    @Test
    fun `only one correction loop`() = runTest {
        val sender = Recorder()
        val states = mutableListOf<FlowState>()
        SosFlow(Language.HINDI, ScriptEars(hindiDemo, "नहीं", "हम चार लोग हैं", "नहीं"), FakeMouth(), sender, ctx(null), clock, { states += it }).run()
        assertEquals(listOf(SendKind.SOS, SendKind.SOS), sender.sent.map { it.first })
        assertEquals(Status.SENT, states.last().status)
    }

    @Test
    fun `silence after read-back keeps what was sent and uses the 5 s timeout`() = runTest {
        val sender = Recorder()
        val ears = ScriptEars(hindiDemo, null)
        val states = mutableListOf<FlowState>()
        SosFlow(Language.HINDI, ears, FakeMouth(), sender, ctx(null), clock, { states += it }).run()
        assertEquals(listOf(SendKind.SOS), sender.sent.map { it.first })
        assertEquals(Status.SENT, states.last().status)
        assertTrue(ears.specs.all { it.noSpeechTimeoutMs == 5_000L })
    }

    @Test
    fun `total silence still sends a bare SOS with headcount 1`() = runTest {
        val sender = Recorder()
        SosFlow(Language.TAMIL, ScriptEars(null, null), FakeMouth(), sender, ctx(null), clock, {}).run()
        assertEquals(SendKind.SOS, sender.sent.single().first)
        assertEquals(1, sender.sent[0].second.headcount)
        assertEquals(Urgency.LOW, sender.sent[0].second.urgency)
        assertEquals(LatLon(12.9716, 77.5946), sender.sent[0].second.lastKnownLocation)
    }

    @Test
    fun `broken TTS and broken mic never block the SOS`() = runTest {
        val sender = Recorder()
        val brokenEars = object : Ears {
            override suspend fun listen(spec: ListenSpec, onEvent: (EarEvent) -> Unit): Heard = throw IllegalStateException("mic busy")
        }
        SosFlow(Language.HINDI, brokenEars, FakeMouth(fail = true), sender, ctx(null), clock, {}).run()
        assertEquals(listOf(SendKind.SOS), sender.sent.map { it.first })
    }

    @Test
    fun `tamil demo yes path`() = runTest {
        val sender = Recorder()
        val mouth = FakeMouth()
        SosFlow(
            Language.TAMIL,
            ScriptEars("காப்பாத்துங்க! பில்டிங் இடிஞ்சிடுச்சு, நாங்க மூணு பேரு இருக்கோம், அம்மாக்கு காயம், மூணாவது மாடி.", "ஆமா"),
            mouth, sender, ctx(), clock, {},
        ).run()
        assertEquals(listOf(SendKind.SOS, SendKind.PROFILE, SendKind.SOS_CONFIRMED), sender.sent.map { it.first })
        assertEquals(
            "114A2F0707BB4F202E3FFF101E311C6E",
            TrataPacket.toHex(TrataPacket.stamp(TrataPacket.hexToBytes(sender.hex[0]!!), 0x4A2F, 7)),
        )
        assertEquals(listOf("num_3", "people", "one_person_dat", "injured", "ord_3", "floor", "correct_q"), mouth.said[1])
    }
}
