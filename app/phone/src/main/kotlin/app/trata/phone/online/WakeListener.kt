package app.trata.phone.online

import android.content.Context
import android.util.Log
import app.trata.core.flow.ListenSpec
import app.trata.core.online.Commands
import app.trata.phone.audio.Engines
import app.trata.phone.audio.MicEars
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class WakeStats(
    val running: Boolean = false,
    val since: Long = 0,
    val segments: Int = 0,
    val decoded: Int = 0,
    val wakes: Int = 0,
    val cancels: Int = 0,
    val asrMsTotal: Long = 0,
    val lastText: String = "",
)

/**
 * Spike 1, candidate B: offline "Trata bachao" / "Trata ruko" detection with the models we already ship.
 * Silero VAD cuts short speech segments (≤ 3 s, 400 ms end silence); each is decoded by IndicConformer and matched
 * by [Commands]. Only matched texts are written to `wake.log` (false-trigger audit); other speech is discarded.
 * The mic is exclusive: [stop] (and join) before the SOS conversation records, [start] after.
 */
class WakeListener(
    private val context: Context,
    private val engines: Engines,
    private val ears: MicEars,
    private val onCommand: (Commands.Command, String) -> Unit,
    /** True while the phone itself is speaking (never react to our own voice). */
    private val muted: () -> Boolean = { false },
) {
    val stats = MutableStateFlow(WakeStats())
    private var job: Job? = null
    private val log = File(context.getExternalFilesDir(null), "wake.log")

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        if (stats.value.since == 0L) stats.value = stats.value.copy(since = System.currentTimeMillis())
        stats.value = stats.value.copy(running = true)
        job = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (engines.recognizer == null) { delay(1_000); continue }
                val rec = ears.recordUtterance(ListenSpec(noSpeechTimeoutMs = 30_000, maxSpeechMs = 5_000), minSilenceS = 0.4f)
                if (rec == null) { delay(50); continue } // silence window or mic busy
                if (muted()) continue // our own TTS / chime
                // Decode the whole segment (the wake words usually START it), at most 6 s, padded with 0.4 s of silence
                // on both sides: the CTC model returns nothing for very short unpadded clips.
                val raw = rec.first.let { if (it.size > Engines.SAMPLE_RATE * 6) it.copyOf(Engines.SAMPLE_RATE * 6) else it }
                val pad = (Engines.SAMPLE_RATE * 0.4).toInt()
                val samples = FloatArray(raw.size + 2 * pad).also { raw.copyInto(it, pad) }
                stats.value = stats.value.copy(segments = stats.value.segments + 1)
                if (raw.size < Engines.SAMPLE_RATE / 4) continue
                val t0 = System.nanoTime()
                val text = engines.transcribe(samples) ?: continue
                val ms = (System.nanoTime() - t0) / 1_000_000
                val cmd = Commands.match(text)
                if (app.trata.phone.BuildConfig.DEBUG) {
                    Log.d(TAG, "segment ${rec.first.size / 16} ms → \"$text\" → $cmd")
                    runCatching { app.trata.phone.audio.Wav.write(File(context.getExternalFilesDir("wake"), "${System.currentTimeMillis()}.wav"), rec.first) }
                }
                stats.value = stats.value.copy(
                    decoded = stats.value.decoded + 1, asrMsTotal = stats.value.asrMsTotal + ms,
                    wakes = stats.value.wakes + if (cmd == Commands.Command.WAKE) 1 else 0,
                    cancels = stats.value.cancels + if (cmd == Commands.Command.CANCEL) 1 else 0,
                    lastText = if (cmd != null) text else stats.value.lastText,
                )
                if (cmd != null) {
                    Log.i(TAG, "command $cmd (${ms} ms ASR)")
                    runCatching {
                        log.appendText(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\t$cmd\t$text\n")
                    }
                    onCommand(cmd, text)
                }
            }
        }
    }

    /** Stop and wait until the mic is released. */
    suspend fun stop() {
        job?.let { it.cancel(); it.join() }
        job = null
        stats.value = stats.value.copy(running = false)
    }

    fun resetStats() { stats.value = WakeStats(running = job?.isActive == true, since = System.currentTimeMillis()) }

    companion object { private const val TAG = "Trata/Wake" }
}
