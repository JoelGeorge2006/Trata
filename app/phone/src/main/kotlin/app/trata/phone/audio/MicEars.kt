package app.trata.phone.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import app.trata.core.flow.EarEvent
import app.trata.core.flow.Ears
import app.trata.core.flow.Heard
import app.trata.core.flow.ListenSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Wall time of the shared clock: elapsedRealtimeNanos keeps counting in deep sleep. */
fun nowNanos(): Long = SystemClock.elapsedRealtimeNanos()

/**
 * Mic → Silero VAD (end of speech = 700 ms silence, cap 12 s) → IndicConformer (spec §5.2).
 * Every utterance is saved as a WAV in [saveDir] (bench data, and the ASR spellings we feed back into tests).
 */
class MicEars(private val engines: Engines, private val saveDir: File?) : Ears {
    @Volatile var lastLevel: Float = 0f
        private set

    /** Live transcript while the 10 s message is recorded (partial decodes every ~1.5 s). */
    @Volatile var onPartial: ((String) -> Unit)? = null

    /** Set by "Trata bachao immediately" during the 10 s message: stop recording now and send what we have. */
    @Volatile var stopEarly: Boolean = false

    @SuppressLint("MissingPermission")
    override suspend fun listen(spec: ListenSpec, onEvent: (EarEvent) -> Unit): Heard = withContext(Dispatchers.IO) {
        val rec = (if (spec.fixedMs != null) recordFixed(spec.fixedMs!!, onEvent) else recordUtterance(spec, onEvent))
            ?: return@withContext Heard(null)
        val (samples, speechEnd) = rec
        val text = engines.transcribe(samples)
        val asrDone = nowNanos()
        var path: String? = null
        saveDir?.let { dir ->
            runCatching {
                val name = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date())
                val f = File(dir, "$name.wav")
                Wav.write(f, samples)
                File(dir, "$name.txt").writeText(text ?: "")
                path = f.absolutePath
            }
        }
        Log.i(TAG, "heard ${samples.size / 16} ms in ${(asrDone - speechEnd) / 1_000_000} ms ASR: $text")
        Heard(text?.takeIf { it.isNotBlank() }, speechEndNanos = speechEnd, asrDoneNanos = asrDone, audioMs = samples.size / 16L, audioFile = path)
    }

    /** Record exactly [ms] (the 10 s SOS message). Returns null only if the mic can't be opened. */
    @SuppressLint("MissingPermission")
    suspend fun recordFixed(ms: Long, onEvent: (EarEvent) -> Unit = {}): Pair<FloatArray, Long>? = withContext(Dispatchers.IO) {
        val minBuf = AudioRecord.getMinBufferSize(Engines.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Engines.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, Engines.VAD_WINDOW * 2 * 8))
        } catch (e: Exception) { Log.e(TAG, "mic unavailable: $e"); return@withContext null }
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return@withContext null }
        val total = (Engines.SAMPLE_RATE * ms / 1000).toInt()
        val out = FloatArray(total)
        val pcm = ShortArray(Engines.VAD_WINDOW)
        var got = 0
        stopEarly = false
        val partials = launch(Dispatchers.Default) {
            var lastLen = 0
            while (true) {
                delay(1_000)
                val n = got
                if (n - lastLen < Engines.SAMPLE_RATE / 3) continue
                lastLen = n
                val text = runCatching { engines.transcribe(out.copyOf(n)) }.getOrNull()
                if (!text.isNullOrBlank()) onPartial?.invoke(text)
            }
        }
        try {
            record.startRecording()
            onEvent(EarEvent.SPEECH_STARTED)
            while (got < total && !stopEarly) {
                ensureActive()
                val n = record.read(pcm, 0, minOf(pcm.size, total - got), AudioRecord.READ_BLOCKING)
                if (n <= 0) break
                var peak = 0f
                for (i in 0 until n) { val v = pcm[i] / 32768f; out[got + i] = v; peak = maxOf(peak, kotlin.math.abs(v)) }
                lastLevel = peak
                got += n
            }
        } finally {
            partials.cancelAndJoin()
            runCatching { record.stop() }
            record.release()
            lastLevel = 0f
        }
        onEvent(EarEvent.SPEECH_ENDED)
        out.copyOf(got) to nowNanos()
    }

    /** Record one utterance. Returns (samples, end-of-speech time) or null for silence / no mic. */
    @SuppressLint("MissingPermission")
    suspend fun recordUtterance(spec: ListenSpec, onEvent: (EarEvent) -> Unit = {}, minSilenceS: Float = 0.7f): Pair<FloatArray, Long>? =
        withContext(Dispatchers.IO) {
            val vad = runCatching { engines.newVad(minSilenceS, spec.maxSpeechMs / 1000f, if (minSilenceS <= 0.4f) 0.4f else 0.5f) }
                .getOrElse { Log.e(TAG, "VAD unavailable: $it"); return@withContext null }
            // 16-bit PCM: PCM_FLOAT capture on the CMF Phone 2 Pro (MediaTek) came out slowed ~2.4x (wrong rate).
            val minBuf = AudioRecord.getMinBufferSize(Engines.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, Engines.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, Engines.VAD_WINDOW * 2 * 8),
                )
            } catch (e: Exception) {
                Log.e(TAG, "mic unavailable: $e"); vad.release(); return@withContext null
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "mic not initialised"); record.release(); vad.release(); return@withContext null
            }
            if (record.sampleRate != Engines.SAMPLE_RATE) Log.w(TAG, "mic sample rate ${record.sampleRate}")
            val chunk = FloatArray(Engines.VAD_WINDOW)
            val pcm = ShortArray(Engines.VAD_WINDOW)
            val t0 = nowNanos()
            var startedAt = 0L
            var started = false
            var result: Pair<FloatArray, Long>? = null
            try {
                record.startRecording()
                while (true) {
                    ensureActive()
                    val n = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                    if (n <= 0) { Log.w(TAG, "mic read $n"); break }
                    for (i in 0 until n) chunk[i] = pcm[i] / 32768f
                    var peak = 0f
                    for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(chunk[i]))
                    lastLevel = peak
                    vad.acceptWaveform(if (n == chunk.size) chunk else chunk.copyOf(n))
                    val now = nowNanos()
                    if (!started && vad.isSpeechDetected()) {
                        started = true; startedAt = now; onEvent(EarEvent.SPEECH_STARTED)
                    }
                    if (!vad.empty()) {
                        result = vad.front().samples to now
                        vad.pop()
                        break
                    }
                    if (!started && (now - t0) / 1_000_000 > spec.noSpeechTimeoutMs) break
                    if (started && (now - startedAt) / 1_000_000 > spec.maxSpeechMs + 500) {
                        vad.flush()
                        if (!vad.empty()) result = vad.front().samples to now
                        break
                    }
                }
            } finally {
                runCatching { record.stop() }
                record.release()
                vad.release()
                lastLevel = 0f
            }
            if (result != null) onEvent(EarEvent.SPEECH_ENDED)
            result
        }

    companion object { private const val TAG = "Trata/Mic" }
}

/** Golden clip (spec §9): a pre-recorded utterance through the same ASR → extraction → send path. */
class WavEars(private val engines: Engines, private val file: File) : Ears {
    override suspend fun listen(spec: ListenSpec, onEvent: (EarEvent) -> Unit): Heard = withContext(Dispatchers.IO) {
        val samples = runCatching { Wav.to16k(Wav.read(file)) }.getOrElse { return@withContext Heard(null) }
        onEvent(EarEvent.SPEECH_ENDED)
        val end = nowNanos()
        val text = engines.transcribe(samples)
        Heard(text, speechEndNanos = end, asrDoneNanos = nowNanos(), audioMs = samples.size / 16L, audioFile = file.absolutePath)
    }
}
