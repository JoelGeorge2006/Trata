package app.trata.core.flow

import app.trata.core.alert.AlertSender
import app.trata.core.alert.Language
import app.trata.core.alert.LatLon
import app.trata.core.alert.MedicalProfile
import app.trata.core.alert.SendKind
import app.trata.core.alert.SendResult
import app.trata.core.alert.TrataAlert
import app.trata.core.extract.Extraction
import app.trata.core.extract.Extractor
import app.trata.core.extract.YesNo
import app.trata.core.readback.Keys
import app.trata.core.readback.ReadBack
import app.trata.core.readback.Utterance
import app.trata.core.urgency.UrgencyRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

/** Microphone + VAD + ASR. Timestamps use the same clock as [SosFlow.clock]. */
interface Ears {
    /**
     * Wait up to [ListenSpec.noSpeechTimeoutMs] for speech, then record until end of speech (700 ms silence)
     * or [ListenSpec.maxSpeechMs], then transcribe. Never throws for "no speech": returns text = null.
     */
    suspend fun listen(spec: ListenSpec, onEvent: (EarEvent) -> Unit = {}): Heard
}

/** [fixedMs]: record exactly this long (no VAD), e.g. the 10 s SOS message. */
data class ListenSpec(val noSpeechTimeoutMs: Long, val maxSpeechMs: Long, val fixedMs: Long? = null)

enum class EarEvent { SPEECH_STARTED, SPEECH_ENDED }

data class Heard(
    val text: String?,
    val speechEndNanos: Long? = null,
    val asrDoneNanos: Long? = null,
    val audioMs: Long = 0,
    /** Local WAV of what was recorded (uploaded later by the outbox). */
    val audioFile: String? = null,
)

/** TTS or clip player. [say] returns when playback has finished (or failed). */
interface Mouth {
    /** @param onStart called when audio actually starts, with the clock time (latency measurement). */
    suspend fun say(u: Utterance, onStart: (Long) -> Unit = {})
}

fun interface Clock { fun nanos(): Long }

data class LocationSnapshot(val latLon: LatLon?, val ageSeconds: Long?, val manual: Boolean) {
    companion object { val NONE = LocationSnapshot(null, null, false) }
}

/** What the alert is built from besides speech. Must be fast and must not throw (it is wrapped anyway). */
interface AlertContext {
    suspend fun profile(): MedicalProfile?
    suspend fun location(): LocationSnapshot
}

enum class Status { IDLE, PROMPTING, LISTENING, TRANSCRIBING, SENDING, CONFIRMING, CONFIRMED, SENT, RECEIVED, RESCUE_COMING, FAILED }

data class Latency(
    val audioMs: Long,
    val asrMs: Long?,
    val extractMs: Long,
    /** End of speech → read-back audio starts. Budget: ≤ 3000 ms (spec §5.2). */
    val endToReadbackMs: Long?,
)

data class FlowState(
    val status: Status = Status.IDLE,
    val transcript: String? = null,
    val alert: TrataAlert? = null,
    val readBack: String? = null,
    val packetHex: String? = null,
    val sentKind: SendKind? = null,
    val latency: Latency? = null,
    val answer: YesNo? = null,
    val note: String? = null,
)

/**
 * The voice SOS conversation (spec §5.2, D19 "send first, correct after"):
 *
 * prompt → listen → ASR → extract → SEND SOS ‖ read-back → yes/no (5 s)
 *   yes → SOS_CONFIRMED · no → "say again" → listen → new SOS → read-back (max 1 loop) · silence → keep.
 *
 * Invariant: whatever fails (mic, ASR, TTS, an exception), an SOS is sent. Silence sends a bare SOS.
 */
class SosFlow(
    private val lang: Language,
    private val ears: Ears,
    private val mouth: Mouth,
    private val sender: AlertSender,
    private val context: AlertContext,
    private val clock: Clock,
    private val onState: (FlowState) -> Unit,
    private val onLatency: (Latency, FlowState) -> Unit = { _, _ -> },
    private val log: (String) -> Unit = {},
) {
    companion object {
        const val SILENCE_TIMEOUT_MS = 5_000L // D19 (amended): one 5 s timeout everywhere
        const val MAX_UTTERANCE_MS = 12_000L // spec §5.2 hard cap
        const val MAX_YESNO_MS = 4_000L // spec §5.2
    }

    private val extractor = Extractor(lang)
    private var state = FlowState()
    private var lastSent: TrataAlert? = null
    private var profileSent = false

    private fun update(f: (FlowState) -> FlowState) {
        state = f(state)
        onState(state)
    }

    /** Run one SOS conversation. [firstEars] replaces the mic for the first utterance (golden clip). */
    suspend fun run(firstEars: Ears = ears) {
        lastSent = null
        profileSent = false
        state = FlowState()
        try {
            safeSay(Utterance.of(Keys.PROMPT))
            update { it.copy(status = Status.LISTENING) }
            val heard = listen(firstEars, MAX_UTTERANCE_MS)
            attempt(heard, loop = 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("flow error: $e")
            update { it.copy(note = "error: ${e.message}") }
        } finally {
            // Never block the SOS: if nothing went out yet, send what we have (or a bare SOS).
            if (lastSent == null) withContext(NonCancellable) {
                val alert = runCatching { build(extractor.extract(state.transcript ?: "")) }.getOrElse { TrataAlert(headcount = 1) }
                send(alert, SendKind.SOS)
                update { it.copy(status = Status.SENT, alert = alert) }
            }
        }
    }

    private suspend fun listen(e: Ears, maxMs: Long): Heard = try {
        e.listen(ListenSpec(SILENCE_TIMEOUT_MS, maxMs)) { ev ->
            if (ev == EarEvent.SPEECH_ENDED) update { it.copy(status = Status.TRANSCRIBING) }
        }
    } catch (ex: CancellationException) {
        throw ex
    } catch (ex: Exception) {
        log("listen failed: $ex")
        Heard(null)
    }

    private suspend fun attempt(heard: Heard, loop: Int) {
        val t0 = clock.nanos()
        val extraction = extractor.extract(heard.text ?: "")
        val alert = build(extraction)
        val extractMs = (clock.nanos() - t0) / 1_000_000
        val readBack = ReadBack.build(alert, lang)
        update {
            it.copy(
                status = Status.SENDING, transcript = heard.text ?: "", alert = alert,
                readBack = readBack.text(lang), answer = null,
            )
        }

        var readbackStart: Long? = null
        coroutineScope {
            // Send in parallel with the read-back (spec §5.2): the SOS never waits for audio.
            val sending = async { send(alert, SendKind.SOS) }
            update { it.copy(status = Status.CONFIRMING) }
            safeSay(readBack) { readbackStart = it }
            sending.await()
        }
        val latency = Latency(
            audioMs = heard.audioMs,
            asrMs = if (heard.speechEndNanos != null && heard.asrDoneNanos != null) (heard.asrDoneNanos - heard.speechEndNanos) / 1_000_000 else null,
            extractMs = extractMs,
            endToReadbackMs = heard.speechEndNanos?.let { end -> readbackStart?.let { (it - end) / 1_000_000 } },
        )
        update { it.copy(latency = latency) }
        onLatency(latency, state)

        val answer = extractor.yesNo(listen(ears, MAX_YESNO_MS).text ?: "")
        update { it.copy(answer = answer) }
        when {
            answer == YesNo.YES -> {
                send(alert, SendKind.SOS_CONFIRMED)
                update { it.copy(status = Status.CONFIRMED) }
            }
            answer == YesNo.NO && loop == 0 -> {
                safeSay(Utterance.of(Keys.SAY_AGAIN))
                update { it.copy(status = Status.LISTENING) }
                val again = listen(ears, MAX_UTTERANCE_MS)
                if (again.text.isNullOrBlank()) {
                    update { it.copy(status = Status.SENT, note = "no correction heard; keeping what was sent") }
                } else {
                    attempt(again, loop = 1)
                }
            }
            else -> update { it.copy(status = Status.SENT) } // silence (or a 2nd "no"): keep what was sent
        }
    }

    private suspend fun build(e: Extraction): TrataAlert {
        val profile = runCatching { context.profile() }.getOrNull()
        val loc = runCatching { context.location() }.getOrDefault(LocationSnapshot.NONE)
        val flags = profile?.flags ?: emptySet()
        return TrataAlert(
            crisisType = e.crisis,
            headcount = e.headcount,
            injured = e.injured,
            floor = e.floor,
            medicalFlags = flags,
            bloodGroup = profile?.bloodGroup,
            urgency = UrgencyRule.score(e, flags),
            lastKnownLocation = loc.latLon,
            locationAgeSeconds = loc.ageSeconds,
            locationIsManual = loc.manual,
        )
    }

    private suspend fun send(alert: TrataAlert, kind: SendKind) {
        val r = runCatching { sender.send(alert, kind) }.getOrElse { SendResult.Failed(null, it.toString()) }
        lastSent = alert
        update { it.copy(packetHex = r.packetHex ?: it.packetHex, sentKind = kind, note = (r as? SendResult.Failed)?.reason) }
        // Spec §5.2: after an SOS, send the PROFILE (if one exists) right after it, once per conversation.
        if (kind == SendKind.SOS && !profileSent) {
            profileSent = true
            val p = runCatching { context.profile() }.getOrNull()
            if (p != null) runCatching { sender.send(alert, SendKind.PROFILE, p) }
        }
    }

    private suspend fun safeSay(u: Utterance, onStart: (Long) -> Unit = {}) {
        if (u.keys == listOf(Keys.PROMPT)) update { it.copy(status = Status.PROMPTING) }
        try {
            mouth.say(u, onStart)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("say failed: $e") // a broken voice must never stop the SOS
        }
    }
}
