package app.trata.phone.online

import android.content.Context
import android.os.BatteryManager
import android.util.Log
import app.trata.core.online.ApiLocation
import app.trata.core.online.ApiResult
import app.trata.core.online.SosApi
import app.trata.core.online.SosRecord
import app.trata.core.online.SosStatus
import app.trata.core.online.StatusSpeech
import app.trata.core.online.UpdateRequest
import app.trata.core.readback.Utterance
import app.trata.phone.location.LocationStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Background delivery for open SOS records (online spec §3–§4):
 * - retries un-uploaded SOS with exponential backoff (2 s → 60 s); the UUID makes retries idempotent;
 * - sends "I am safe" and the SMS-fallback flag as idempotent updates (stable update ids);
 * - polls status every 4 s while open (30 s for 10 min after close) and turns changes into Hindi speech;
 * - sends location + battery every 30 s while open (first thing to cut).
 * Speech is held while a phone call is active.
 */
class Outbox(
    private val context: Context,
    private val api: SosApi,
    private val store: FileSosStore,
    private val location: LocationStore,
    private val speak: suspend (Utterance) -> Unit,
    /** Plays one responder message (voice note, then the translation in the caller's language). */
    private val playMessage: suspend (String, app.trata.core.online.ApiMessage) -> Unit = { _, _ -> },
) {
    /** The SOS shown on the Home screen (latest). */
    val current = MutableStateFlow<SosRecord?>(null)
    private val backoff = HashMap<String, Pair<Long, Long>>() // id → (next attempt at, delay)
    private var speech = StatusSpeech()
    private var speechFor: String? = null
    private val pendingSpeech = ArrayDeque<Utterance>()
    private var lastPoll = 0L
    private var lastLocation = 0L
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            current.value = store.latest()
            while (isActive) {
                runCatching { tick() }.onFailure { Log.w(TAG, "tick: ${it.javaClass.simpleName}") }
                delay(1_000)
            }
        }
    }

    fun stop() { job?.cancel() }

    /** A new SOS just finished the conversation: show it and announce SMS-only after the call. */
    fun onNewSos(r: SosRecord) {
        current.value = r
        speech = StatusSpeech()
        speechFor = r.request.id
        r.status?.let { s -> speech.onStatus(s)?.let(pendingSpeech::addLast) }
        if (!r.uploaded && r.smsSent) speech.onUploadFailedSmsSent()?.let(pendingSpeech::addLast)
        lastPoll = System.currentTimeMillis()
        lastLocation = System.currentTimeMillis()
    }

    suspend fun markSafe(id: String) {
        store.update(id) { it.copy(userSafe = true) }?.let { current.value = it }
    }

    private suspend fun tick() {
        val now = System.currentTimeMillis()
        for (r in store.all().take(20)) {
            val id = r.request.id
            if (!r.uploaded) {
                val (next, d) = backoff[id] ?: (0L to 2_000L)
                if (now < next) continue
                when (val res = api.create(r.request)) {
                    is ApiResult.Ok -> {
                        backoff.remove(id)
                        val up = store.update(id) { it.copy(uploaded = true, status = res.value) }
                        if (current.value?.request?.id == id) current.value = up
                        if (r.smsSent) api.update(id, UpdateRequest(stableId("sms", id), iso(), smsFallbackSent = true))
                        if (id == speechFor) speech.onStatus(res.value)?.let(pendingSpeech::addLast)
                        Log.i(TAG, "SOS uploaded on retry")
                    }
                    is ApiResult.Http -> if (res.status in 400..499 && res.status != 429) {
                        Log.e(TAG, "SOS rejected ${res.status} ${res.code}; will keep retrying slowly")
                        backoff[id] = (now + 60_000) to 60_000
                    } else backoff[id] = (now + d) to minOf(d * 2, 60_000)
                    is ApiResult.Network -> backoff[id] = (now + d) to minOf(d * 2, 60_000)
                }
                continue
            }
            if (r.audioPath != null && !r.audioUploaded) {
                val f = java.io.File(r.audioPath!!)
                if (!f.isFile) { store.update(id) { it.copy(audioUploaded = true) } }
                else {
                    val (next, d) = backoff["a:$id"] ?: (0L to 2_000L)
                    if (now >= next) {
                        val res = api.uploadAudio(id, f.readBytes())
                        if (res is ApiResult.Ok) { backoff.remove("a:$id"); store.update(id) { it.copy(audioUploaded = true) }; Log.i(TAG, "audio uploaded") }
                        else backoff["a:$id"] = (now + d) to minOf(d * 2, 60_000)
                    }
                }
            }
            if (r.userSafe && !r.userSafeUploaded) {
                val res = api.update(id, UpdateRequest(stableId("safe", id), iso(), userSafe = true))
                if (res is ApiResult.Ok) store.update(id) { it.copy(userSafeUploaded = true, status = res.value) }?.let {
                    if (current.value?.request?.id == id) current.value = it
                }
            }
        }

        // Poll the current SOS.
        val cur = current.value ?: return
        val id = cur.request.id
        if (!cur.uploaded) { flushSpeech(); return }
        val closedFor = cur.status?.closedAt?.let { runCatching { now - OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
        val interval = if (cur.status?.isClosed == true) 30_000L else 4_000L
        playNewMessages()
        if ((closedFor == null || closedFor < 10 * 60_000) && now - lastPoll >= interval) {
            lastPoll = now
            val res = api.status(id)
            if (res is ApiResult.Ok) applyStatus(id, res.value)
        }
        if (cur.status?.isClosed != true && now - lastLocation >= 30_000) {
            lastLocation = now
            val loc = location.snapshot()
            val res = api.update(
                id,
                UpdateRequest(
                    UUID.randomUUID().toString(), iso(),
                    location = loc.latLon?.let { ApiLocation(it.lat, it.lon, null, loc.ageSeconds, loc.manual) },
                    batteryPct = battery(context),
                ),
            )
            if (res is ApiResult.Ok) applyStatus(id, res.value)
        }
        flushSpeech()
    }

    private suspend fun applyStatus(id: String, s: SosStatus) {
        val up = store.update(id) { it.copy(status = s) } ?: return
        current.value = up
        if (id == speechFor) speech.onStatus(s)?.let(pendingSpeech::addLast)
    }

    /** Responder messages: played once each, never during a phone call (they wait until it ends). */
    private suspend fun playNewMessages() {
        if (inCall(context)) return
        val cur = current.value ?: return
        val todo = cur.status?.messages.orEmpty().filter { it.ready && it.id !in cur.playedMessages }
        for (m in todo) {
            runCatching { playMessage(cur.request.id, m) }.onFailure { Log.w(TAG, "message play failed: ${it.javaClass.simpleName}") }
            store.update(cur.request.id) { it.copy(playedMessages = it.playedMessages + m.id) }?.let { current.value = it }
        }
    }

    private suspend fun flushSpeech() {
        if (inCall(context)) return // after the call (online spec §3 step 7)
        while (true) {
            val u = pendingSpeech.removeFirstOrNull() ?: break
            runCatching { speak(u) }
        }
    }

    companion object {
        private const val TAG = "Trata/Outbox"
        fun stableId(kind: String, sosId: String): String = UUID.nameUUIDFromBytes("$kind:$sosId".toByteArray()).toString()
        fun iso(): String = OffsetDateTime.now().toString()
        fun battery(context: Context): Int? =
            context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    }
}
