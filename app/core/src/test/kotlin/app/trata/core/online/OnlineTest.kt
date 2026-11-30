package app.trata.core.online

import app.trata.core.alert.BloodGroup
import app.trata.core.alert.CrisisType
import app.trata.core.alert.LatLon
import app.trata.core.alert.MedicalFlag
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.TrataAlert
import app.trata.core.alert.Urgency
import app.trata.core.flow.Clock
import app.trata.core.flow.EarEvent
import app.trata.core.flow.Ears
import app.trata.core.flow.Heard
import app.trata.core.flow.ListenSpec
import app.trata.core.flow.LocationSnapshot
import app.trata.core.flow.Mouth
import app.trata.core.readback.Utterance
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OnlineTest {
    // ---- activation (online spec §2) ----------------------------------------------------------------------

    @Test
    fun `wake phrase starts a 10 s countdown that ends in an SOS`() {
        val a = Activation()
        assertEquals(Activation.Action.StartCountdown(10_000, "wake_phrase"), a.wakePhrase(0))
        assertNull(a.tick(9_999))
        assertEquals(Activation.Action.StartSos("wake_phrase"), a.tick(10_000))
    }

    @Test
    fun `cancel phrase or button cancels, nothing is sent`() {
        val a = Activation()
        a.wakePhrase(0)
        assertEquals(Activation.Action.Cancelled, a.cancel())
        assertNull(a.tick(20_000))
        assertNull(a.powerPress(20_500), "a power press right after a cancel does nothing")
    }

    @Test
    fun `power press during countdown starts now`() {
        val a = Activation()
        a.screenButton(0)
        assertEquals(Activation.Action.StartSos("power_button"), a.powerPress(2_000))
    }

    @Test
    fun `power press alone does nothing, together with the phrase it skips the countdown`() {
        val a = Activation()
        assertNull(a.powerPress(0))
        assertEquals(Activation.Action.StartSos("wake_phrase"), a.wakePhrase(1_500))
        val b = Activation()
        assertNull(b.powerPress(0))
        assertTrue(b.wakePhrase(5_000) is Activation.Action.StartCountdown, "3 s apart is not 'together'")
    }

    @Test
    fun `no second activation while one is running`() {
        val a = Activation()
        a.wakePhrase(0); a.tick(10_000)
        assertNull(a.wakePhrase(11_000))
        assertNull(a.screenButton(11_000))
        a.finished()
        assertTrue(a.screenButton(12_000) is Activation.Action.StartCountdown)
    }

    @Test
    fun `wake and cancel commands`() {
        assertEquals(Commands.Command.WAKE, Commands.match("त्राता बचाओ"))
        assertEquals(Commands.Command.WAKE, Commands.match("ट्राटा बचाओ"))
        assertEquals(Commands.Command.WAKE, Commands.match("trata bachao"))
        assertEquals(Commands.Command.CANCEL, Commands.match("त्राता रुको"))
        assertEquals(Commands.Command.CANCEL, Commands.match("trata stop"))
        // Real IndicConformer output for "त्राता बचाओ" / "ट्राटा बचाओ" (macOS Lekha voice): the first letter is lost.
        assertEquals(Commands.Command.WAKE, Commands.match("्राता बचाओ"))
        assertEquals(Commands.Command.WAKE, Commands.match("त्राटा बचाओ"))
        assertEquals(Commands.Command.WAKE, Commands.match("बचाओ बचाओ"))
        assertEquals(Commands.Command.CANCEL, Commands.match("जाता रुको"))
        assertEquals(Commands.Command.CANCEL, Commands.match("रुको"))
        assertEquals(Commands.Command.CANCEL, Commands.match("त्राता कैंसल"))
        assertEquals(Commands.Command.CANCEL, Commands.match("trata cancel"))
        assertEquals(Commands.Command.WAKE_NOW, Commands.match("त्राता बचाओ तुरंत"))
        assertEquals(Commands.Command.WAKE_NOW, Commands.match("trata bachao immediately"))
        assertEquals(Commands.Command.WAKE_NOW, Commands.match("ट्राटा इमीडिएटली"))
        assertEquals(Commands.Command.WAKE_NOW, Commands.match("त्राता बचाओ इमिडिएटली"))
        assertTrue(Commands.isUrgent("इमीडिएट"), "a lone 'immediately' during the recording ends it early")
        assertTrue(Commands.isUrgent("turant madad"))
        assertFalse(Commands.isUrgent("बिल्डिंग गिर गई"))
        assertEquals(Commands.Command.CANCEL, Commands.match("बचाओ बिल्डिंग गिर गई त्राता कैंसिल"))
        assertEquals(Commands.Command.WAKE, Commands.match("बचाओ"), "reliability: bachao alone wakes (cancellable)")
        assertEquals(Commands.Command.WAKE, Commands.match("त्राता"))
        assertNull(Commands.match("वह जाता है"))
        assertNull(Commands.match("संदेश बचाव दल को मिल गया"), "the app's own status speech never wakes it")
        assertNull(Commands.match("बचाव दल ने संदेश देख लिया है। मदद आ रही है।"))

        assertNull(Commands.match("आज मौसम अच्छा है"))
    }

    // ---- SMS -----------------------------------------------------------------------------------------------

    private val demo = TrataAlert(
        crisisType = CrisisType.COLLAPSE, headcount = 3, injured = 1, floor = 3,
        medicalFlags = setOf(MedicalFlag.DIABETIC_INSULIN), urgency = Urgency.CRITICAL,
        lastKnownLocation = LatLon(12.9716, 77.5946),
    )

    @Test
    fun `sms format`() {
        assertEquals(
            "TRATA SOS 6f1c2a CRIT collapse P3 I1 F3 DIAB 14:03 maps.google.com/?q=12.97160,77.59460",
            SmsFormat.build("6f1c2a8e-3b4d-4c5e-9f00-1a2b3c4d5e6f", demo, "14:03"),
        )
        assertEquals(
            "TRATA SOS abcdef LOW ? P1 I? F? 09:00 LOC?",
            SmsFormat.build("abcdef00-0000", TrataAlert(headcount = 1, urgency = Urgency.LOW), "09:00"),
        )
        assertEquals("FB2", SmsFormat.build("x", TrataAlert(floor = -2), "1").split(" ")[7])
        assertEquals("FG", SmsFormat.build("x", TrataAlert(floor = 0), "1").split(" ")[7])
        val manual = SmsFormat.build("x", demo.copy(locationIsManual = true), "1")
        assertTrue(manual.endsWith("(manual)") && manual.length <= 160 && manual.all { it.code < 128 })
    }

    // ---- JSON matches API.md -------------------------------------------------------------------------------

    @Test
    fun `sos request json uses api md keys and enums`() {
        val req = SosRequest(
            id = "6f1c", createdAt = "2026-11-29T14:03:12+05:30", trigger = "wake_phrase", transcript = null, asrOk = false,
            fields = ApiEnums.fields(demo), urgency = ApiEnums.urgency(demo.urgency),
            medical = ApiEnums.medical(MedicalProfile(setOf(MedicalFlag.DIABETIC_INSULIN), BloodGroup.O_NEG)),
            location = ApiLocation(12.9716, 77.5946, 12f, 40, false), batteryPct = 54,
        )
        val o = Json.parseToJsonElement(ApiJson.encodeToString(SosRequest.serializer(), req)).jsonObject
        assertEquals(
            setOf("id", "created_at", "trigger", "language", "transcript", "asr_ok", "fields", "urgency", "medical", "location", "battery_pct", "sms_fallback_sent"),
            o.keys,
        )
        assertEquals("\"collapse\"", o["fields"]!!.jsonObject["crisis"].toString())
        assertEquals("null", o["transcript"].toString(), "unknowns are explicit nulls")
        assertEquals("\"critical\"", o["urgency"].toString())
        assertEquals("[\"diabetic_insulin\"]", o["medical"]!!.jsonObject["medical_flags"].toString())
        assertEquals("\"O-\"", o["medical"]!!.jsonObject["blood_group"].toString(), "ASCII minus")
        val status = ApiJson.decodeFromString(
            SosStatus.serializer(),
            """{"id":"6f1c","state":"acknowledged","received_at":"x","user_safe":false,"ack":{"at":"y","eta_min":15,"instruction":1},"closed_at":null,"close_reason":null,"updated_at":"y","future":1}""",
        )
        assertEquals(15, status.ack!!.etaMin)
    }

    // ---- flow ----------------------------------------------------------------------------------------------

    private var now = 0L

    private inner class FakeEars(private val text: String?) : Ears {
        override suspend fun listen(spec: ListenSpec, onEvent: (EarEvent) -> Unit): Heard {
            if (text == null) return Heard(null)
            onEvent(EarEvent.SPEECH_ENDED)
            return Heard(text, 1, 2, 3000)
        }
    }

    private val mouth = object : Mouth { override suspend fun say(u: Utterance, onStart: (Long) -> Unit) = Unit }

    private class FakeApi(val behaviour: String) : SosApi {
        val created = mutableListOf<SosRequest>()
        override suspend fun create(req: SosRequest): ApiResult<SosStatus> {
            created += req
            return when (behaviour) {
                "ok" -> ApiResult.Ok(SosStatus(req.id, "open"))
                "slow" -> { delay(60_000); ApiResult.Ok(SosStatus(req.id, "open")) }
                else -> ApiResult.Network("unreachable")
            }
        }
        override suspend fun update(sosId: String, req: UpdateRequest) = ApiResult.Network("n/a")
        override suspend fun status(sosId: String) = ApiResult.Network("n/a")
    }

    private val ctx = object : OnlineContext {
        override suspend fun profile() = MedicalProfile(setOf(MedicalFlag.DIABETIC_INSULIN), BloodGroup.O_POS)
        override suspend fun location() = LocationSnapshot(LatLon(12.9716, 77.5946), 40, false)
        override suspend fun responderPhone() = "+919800000000"
        override suspend fun batteryPct() = 54
        override fun newId() = "6f1c2a8e-3b4d-4c5e-9f00-1a2b3c4d5e6f"
        override fun isoNow() = "2026-11-29T14:03:12+05:30"
        override fun hhmm() = "14:03"
    }

    private class Recorder {
        val sms = mutableListOf<Pair<String, String>>()
        val calls = mutableListOf<String>()
        val saved = mutableListOf<SosRecord>()
    }

    private suspend fun runFlow(api: SosApi, text: String?, rec: Recorder, c: OnlineContext = ctx): SosRecord =
        runFlowOrNull(api, text, rec, c)!!

    private suspend fun runFlowOrNull(api: SosApi, text: String?, rec: Recorder, c: OnlineContext = ctx): SosRecord? =
        OnlineSosFlow(
            FakeEars(text), mouth, api, { to, t -> rec.sms += to to t; true }, { rec.calls += it; true },
            object : SosStore { override suspend fun save(r: SosRecord) { rec.saved += r } },
            c, Clock { now }, {},
        ).run("wake_phrase")

    @Test
    fun `online demo sentence uploads, no sms, then calls`() = runTest {
        val rec = Recorder()
        val api = FakeApi("ok")
        val r = runFlow(api, "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।", rec)
        val req = api.created.single()
        assertEquals(Fields("collapse", 3, 1, 3), req.fields)
        assertEquals("critical", req.urgency) // collapse + insulin
        assertTrue(r.uploaded && r.called && !r.smsSent)
        assertTrue(rec.sms.isEmpty())
        assertEquals(listOf("+919800000000"), rec.calls)
        assertFalse(rec.saved.first().uploaded, "saved locally before the upload")
    }

    @Test
    fun `server unreachable sends the sms, still calls`() = runTest {
        val rec = Recorder()
        val r = runFlow(FakeApi("down"), "बचाओ! बिल्डिंग गिर गई, हम तीन लोग हैं, माँ घायल है, तीसरी मंज़िल।", rec)
        assertTrue(!r.uploaded && r.smsSent && r.called)
        assertEquals("+919800000000", rec.sms.single().first)
        assertTrue(rec.sms.single().second.startsWith("TRATA SOS 6f1c2a CRIT collapse P3 I1 F3 DIAB 14:03"))
        assertTrue(rec.sms.single().second.contains("MSG: बचाओ"), "the spoken message goes in the SMS")
    }

    @Test
    fun `no reply within 5 s counts as down`() = runTest {
        val rec = Recorder()
        val r = runFlow(FakeApi("slow"), "बचाओ", rec)
        assertTrue(!r.uploaded && r.smsSent && r.called)
    }

    @Test
    fun `no speech still sends with headcount 1 and low urgency, and calls`() = runTest {
        val rec = Recorder()
        val noProfile = object : OnlineContext by ctx { override suspend fun profile(): MedicalProfile? = null }
        val api = FakeApi("ok")
        val r = runFlow(api, null, rec, noProfile)
        val req = api.created.single()
        assertEquals(Fields(null, 1, null, null), req.fields)
        assertEquals("low", req.urgency)
        assertFalse(req.asrOk)
        assertNull(req.transcript)
        assertTrue(r.called)
    }

    @Test
    fun `trata cancel in the message sends nothing, no sms, no call`() = runTest {
        val rec = Recorder()
        val api = FakeApi("ok")
        val r = runFlowOrNull(api, "बचाओ त्राता कैंसल", rec)
        assertNull(r)
        assertTrue(api.created.isEmpty() && rec.sms.isEmpty() && rec.calls.isEmpty() && rec.saved.isEmpty())
    }

    @Test
    fun `immediate sos calls without recording`() = runTest {
        val rec = Recorder()
        val api = FakeApi("ok")
        val flow = OnlineSosFlow(FakeEars("never used"), mouth, api, { to, t -> rec.sms += to to t; true }, { rec.calls += it; true },
            object : SosStore { override suspend fun save(r: SosRecord) { rec.saved += r } }, ctx, Clock { now }, {})
        val r = flow.runImmediate("wake_now")
        assertEquals(listOf("+919800000000"), rec.calls)
        assertTrue(r.called && r.uploaded)
        assertEquals("wake_now", api.created.single().trigger)
        assertNull(api.created.single().transcript)
    }

    @Test
    fun `status messages parse`() {
        val s = ApiJson.decodeFromString(SosStatus.serializer(),
            """{"id":"x","state":"open","messages":[{"id":"m1","at":"t","kind":"voice","text":"Help is coming","text_native":"मदद आ रही है","lang":"hi","has_audio":true,"ready":true}]}""")
        assertEquals("मदद आ रही है", s.messages.single().textNative)
        assertTrue(s.messages.single().hasAudio)
    }

    @Test
    fun `status speech speaks each change once`() {
        val s = StatusSpeech()
        assertEquals(listOf("received"), s.onStatus(SosStatus("x", "open"))!!.keys)
        assertNull(s.onStatus(SosStatus("x", "open")))
        assertEquals(listOf("rescue_ack", "num_15", "minutes", "instr_1"), s.onStatus(SosStatus("x", "acknowledged", ack = Ack(etaMin = 15, instruction = 1)))!!.keys)
        assertNull(s.onStatus(SosStatus("x", "acknowledged", ack = Ack(etaMin = 15, instruction = 1))))
        assertEquals(listOf("rescue_ack", "num_10", "minutes", "instr_1"), s.onStatus(SosStatus("x", "acknowledged", ack = Ack(etaMin = 10, instruction = 1)))!!.keys)
        assertEquals(listOf("closed"), s.onStatus(SosStatus("x", "closed", ack = Ack(etaMin = 10, instruction = 1)))!!.keys)
    }
}
