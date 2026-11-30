package app.trata.phone.audio

import android.content.Context
import android.util.Log
import app.trata.core.alert.Language
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/**
 * Offline speech engines (sherpa-onnx). The ASR model for the setup language is loaded ONCE (arm time,
 * ~1–3 s), never at SOS time. Models live in the app's external files dir, pushed by tools/push_models.sh.
 */
class Engines(private val context: Context) {
    /**
     * App-private `files/models` first (push_models.sh copies there with `run-as`: scoped storage can hide files that
     * adb pushed into Android/data), then the external files dir.
     */
    val modelsDir: File get() = File(context.filesDir, "models").takeIf { File(it, "silero_vad.onnx").isFile }
        ?: File(context.getExternalFilesDir(null), "models")

    @Volatile var recognizer: OfflineRecognizer? = null
        private set
    @Volatile var language: Language? = null
        private set
    @Volatile var loadMs: Long? = null
        private set
    @Volatile var error: String? = null
        private set

    private val lock = Any()

    fun vadModel(): File = File(modelsDir, "silero_vad.onnx")
    fun asrDir(lang: Language): File = File(modelsDir, if (lang == Language.HINDI) "hi" else "ta")

    fun modelsPresent(lang: Language): Boolean =
        vadModel().isFile && File(asrDir(lang), "model.int8.onnx").isFile && File(asrDir(lang), "tokens.txt").isFile

    /** Load (or switch to) [lang]. Safe to call repeatedly; returns null on success, else the error. */
    fun ensureLoaded(lang: Language): String? = synchronized(lock) {
        if (recognizer != null && language == lang) return null
        recognizer?.release()
        recognizer = null
        if (!modelsPresent(lang)) {
            error = "models missing in $modelsDir (run app/tools/push_models.sh)"
            return error
        }
        return try {
            val t0 = System.nanoTime()
            val dir = asrDir(lang)
            val cfg = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    nemo = OfflineNemoEncDecCtcModelConfig(model = File(dir, "model.int8.onnx").absolutePath),
                    tokens = File(dir, "tokens.txt").absolutePath,
                    numThreads = ASR_THREADS,
                    provider = "cpu",
                    debug = false,
                ),
                decodingMethod = "greedy_search",
            )
            recognizer = OfflineRecognizer(null, cfg)
            language = lang
            loadMs = (System.nanoTime() - t0) / 1_000_000
            error = null
            Log.i(TAG, "ASR $lang loaded in $loadMs ms")
            null
        } catch (t: Throwable) {
            error = "ASR load failed: $t"
            Log.e(TAG, error!!, t)
            error
        }
    }

    /** A fresh VAD per listen (cheap: a 2 MB model). [minSilenceS] = end-of-speech silence. */
    fun newVad(minSilenceS: Float = 0.7f, maxSpeechS: Float = 12f, threshold: Float = 0.5f): Vad = Vad(
        null,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadModel().absolutePath,
                threshold = threshold, // 0.4 for the wake phrase: catches quieter / farther speech
                minSilenceDuration = minSilenceS,
                minSpeechDuration = 0.25f,
                windowSize = VAD_WINDOW,
                maxSpeechDuration = maxSpeechS,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
        ),
    )

    /** Whole-utterance decode (IndicConformer CTC is offline, not streaming: spec §5.3). */
    fun transcribe(samples: FloatArray): String? {
        val r = recognizer ?: return null
        if (samples.isEmpty()) return ""
        val s = r.createStream()
        return try {
            s.acceptWaveform(samples, SAMPLE_RATE)
            r.decode(s)
            r.getResult(s).text.trim()
        } finally {
            s.release()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val VAD_WINDOW = 512 // 32 ms at 16 kHz (Silero v5)
        const val ASR_THREADS = 4 // Dimensity 7300: 4× A78 big cores
        private const val TAG = "Trata/Engines"
    }
}
