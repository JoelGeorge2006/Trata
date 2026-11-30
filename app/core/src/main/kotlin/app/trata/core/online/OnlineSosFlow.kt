package app.trata.core.online

import app.trata.core.alert.Language
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.TrataAlert
import app.trata.core.extract.Extractor
import app.trata.core.flow.AlertContext
import app.trata.core.flow.Clock
import app.trata.core.flow.EarEvent
import app.trata.core.flow.Ears
import app.trata.core.flow.Heard
import app.trata.core.flow.ListenSpec
import app.trata.core.flow.LocationSnapshot
import app.trata.core.flow.Mouth
import app.trata.core.readback.Keys
import app.trata.core.readback.ReadBack
import app.trata.core.readback.Utterance
import app.trata.core.urgency.UrgencyRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T, val created: Boolean = true) : ApiResult<T>
    data class Http(val status: Int, val code: String?) : ApiResult<Nothing>
    data class Network(val message: String) : ApiResult<Nothing>
}

interface SosApi {
    suspend fun create(req: SosRequest): ApiResult<SosStatus>
    suspend fun update(sosId: String, req: UpdateRequest): ApiResult<SosStatus>
    suspend fun status(sosId: String): ApiResult<SosStatus>
    /** Upload the recorded 10 s message (16 kHz mono WAV). */
    suspend fun uploadAudio(sosId: String, wav: ByteArray): ApiResult<SosStatus> = ApiResult.Network("unsupported")
}

/** Sends one (multipart if needed) SMS. */
fun interface SmsSender { fun send(to: String, text: String): Boolean }
fun interface Dialer { fun dial(number: String): Boolean }

/** Local copy of every SOS (online spec §3 step 3). The outbox retries anything not uploaded. */
@Serializable
data class SosRecord(
    val request: SosRequest,
    val uploaded: Boolean = false,
    val smsSent: Boolean = false,
    val called: Boolean = false,
    val status: SosStatus? = null,
    val userSafe: Boolean = false,
    val userSafeUploaded: Boolean = false,
    val alert: TrataAlert,
    val audioPath: String? = null,
    val audioUploaded: Boolean = false,
    /** Responder messages already played on this phone (never replay). */
    val playedMessages: List<String> = emptyList(),
)

interface SosStore {
    suspend fun save(r: SosRecord)
}

/** What the phone knows about the user/server besides speech. */
interface OnlineContext : AlertContext {
    suspend fun responderPhone(): String?
    suspend fun batteryPct(): Int?
    fun newId(): String
    /** ISO 8601 with offset, and "HH:mm" for the SMS. */
    fun isoNow(): String
    fun hhmm(): String
}

enum class OnlineStatus { IDLE, PROMPTING, LISTENING, TRANSCRIBING, SENDING, SENT, SMS_ONLY, QUEUED, CALLING, ACKNOWLEDGED, CLOSED }

data class OnlineState(
    val status: OnlineStatus = OnlineStatus.IDLE,
    val transcript: String? = null,
    val alert: TrataAlert? = null,
    val record: SosRecord? = null,
    val note: String? = null,
    val sendMs: Long? = null,
)

/**
 * Online SOS (online spec §3): prompt → record (700 ms silence, 12 s cap) → recognise + extract + urgency →
 * save locally → upload (≤ 5 s) → SMS fallback if no reply → dial the responder. No read-back.
 *
 * Invariants: the record is saved before any network call; failed speech still sends (headcount 1, low);
 * the call is always placed if a responder number is known; nothing here throws to the caller.
 */
class OnlineSosFlow(
    private val ears: Ears,
    private val mouth: Mouth,
    private val api: SosApi,
    private val sms: SmsSender,
    private val dialer: Dialer,
    private val store: SosStore,
    private val ctx: OnlineContext,
    private val clock: Clock,
    private val onState: (OnlineState) -> Unit,
    private val log: (String) -> Unit = {},
    private val uploadTimeoutMs: Long = UPLOAD_TIMEOUT_MS,
) {
    companion object {
        const val UPLOAD_TIMEOUT_MS = 5_000L
        const val NO_SPEECH_MS = 5_000L
        const val MAX_UTTERANCE_MS = 12_000L
        /** MVP: after "Trata bachao" the next 10 s of audio is the SOS message. */
        const val RECORD_MS = 10_000L
    }

    @Volatile private var cancelled = false

    /** User cancel (overlay button / "Trata ruko") while recording: nothing is sent, no call. */
    fun cancel() { cancelled = true }

    private val extractor = Extractor(Language.HINDI)
    private var state = OnlineState()
    private fun update(f: (OnlineState) -> OnlineState) { state = f(state); onState(state) }

    /** "Trata bachao turant / immediately": no recording, call and send right now. */
    suspend fun runImmediate(trigger: String): SosRecord =
        withContext(NonCancellable) { deliver(trigger, Heard(null)) }

    suspend fun run(trigger: String): SosRecord? {
        state = OnlineState()
        var heard = Heard(null)
        try {
            update { it.copy(status = OnlineStatus.PROMPTING) }
            runCatching { mouth.say(Utterance.of(Keys.PROMPT)) }.onFailure { if (it is CancellationException) throw it }
            update { it.copy(status = OnlineStatus.LISTENING) }
            heard = try {
                ears.listen(ListenSpec(NO_SPEECH_MS, MAX_UTTERANCE_MS, fixedMs = RECORD_MS)) { e ->
                    if (e == EarEvent.SPEECH_ENDED) update { it.copy(status = OnlineStatus.TRANSCRIBING) }
                }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { log("listen failed: $e"); Heard(null) }
        } catch (e: CancellationException) {
            // Even a cancelled conversation (e.g. service stopping) must still deliver what it can.
            log("cancelled during capture")
        }
        if (cancelled) { log("cancelled by the user"); return null }
        // "Trata cancel" said during the 10 s: nothing is saved, sent, texted or called.
        if (heard.text != null && Commands.match(heard.text) == Commands.Command.CANCEL) { log("cancel phrase in the message"); return null }
        return withContext(NonCancellable) { deliver(trigger, heard) }
    }

    private suspend fun deliver(trigger: String, heard: Heard): SosRecord {
        val text = heard.text?.takeIf { it.isNotBlank() }
        val e = extractor.extract(text ?: "")
        val profile: MedicalProfile? = runCatching { ctx.profile() }.getOrNull()
        val loc = runCatching { ctx.location() }.getOrDefault(LocationSnapshot.NONE)
        val flags = profile?.flags.orEmpty()
        val alert = TrataAlert(
            crisisType = e.crisis, headcount = e.headcount, injured = e.injured, floor = e.floor,
            medicalFlags = flags, bloodGroup = profile?.bloodGroup, urgency = UrgencyRule.score(e, flags),
            lastKnownLocation = loc.latLon, locationAgeSeconds = loc.ageSeconds, locationIsManual = loc.manual,
        )
        val req = SosRequest(
            id = ctx.newId(), createdAt = ctx.isoNow(), trigger = trigger, transcript = text, asrOk = text != null,
            fields = ApiEnums.fields(alert), urgency = ApiEnums.urgency(alert.urgency), medical = ApiEnums.medical(profile),
            location = loc.latLon?.let { ApiLocation(it.lat, it.lon, null, loc.ageSeconds, loc.manual) },
            batteryPct = runCatching { ctx.batteryPct() }.getOrNull(),
        )
        var record = SosRecord(request = req, alert = alert, audioPath = heard.audioFile)
        safeSave(record)
        update { it.copy(status = OnlineStatus.SENDING, transcript = text ?: "", alert = alert, record = record) }

        // Calling has priority (user, 2026-11-30): dial first, then upload / SMS while the call connects.
        val responder = runCatching { ctx.responderPhone() }.getOrNull()
        if (responder != null) {
            val called = runCatching { dialer.dial(responder) }.getOrDefault(false)
            record = record.copy(called = called)
            safeSave(record)
            update { it.copy(status = OnlineStatus.CALLING, record = record, note = if (!called) "call failed" else null) }
        }

        // Upload, at most 5 s; no reply -> SMS with the spoken message (the outbox keeps retrying the upload).
        val t0 = clock.nanos()
        val r = runCatching { withTimeoutOrNull(uploadTimeoutMs) { api.create(req) } }.getOrNull()
        val sendMs = (clock.nanos() - t0) / 1_000_000
        if (r is ApiResult.Ok) {
            record = record.copy(uploaded = true, status = r.value)
            update { it.copy(record = record, sendMs = sendMs) }
        } else {
            log("upload failed in $sendMs ms: $r")
            val sent = responder != null &&
                runCatching { sms.send(responder, SmsFormat.withMessage(req.id, alert, ctx.hhmm(), text)) }.getOrDefault(false)
            record = record.copy(smsSent = sent)
            update {
                it.copy(
                    record = record, sendMs = sendMs,
                    note = if (responder == null) "no responder number: log in once with internet" else if (!sent) "SMS failed" else "sent by SMS",
                )
            }
        }
        safeSave(record)
        return record
    }

    private suspend fun safeSave(r: SosRecord) {
        runCatching { store.save(r) }.onFailure { log("store failed: $it") }
    }
}

/**
 * Status changes → Hindi speech (online spec §3 step 7): received, acknowledged + ETA + instruction, closed.
 * Stateful: each change is spoken once.
 */
class StatusSpeech {
    private var last: SosStatus? = null
    private var smsAnnounced = false

    fun onUploadFailedSmsSent(): Utterance? = if (smsAnnounced) null else { smsAnnounced = true; Utterance.of(Keys.SMS_SENT) }

    fun onStatus(s: SosStatus): Utterance? {
        val prev = last
        last = s
        val g = mutableListOf<List<String>>()
        if (prev == null) g += listOf(Keys.RECEIVED)
        val a = s.ack
        val pa = prev?.ack
        if (a != null && (pa == null || pa.etaMin != a.etaMin || pa.instruction != a.instruction)) {
            g += ReadBack.rescueAck(a.etaMin, a.instruction).groups
        }
        if (s.isClosed && prev?.isClosed != true) g += listOf(Keys.CLOSED)
        return if (g.isEmpty()) null else Utterance(g)
    }
}
