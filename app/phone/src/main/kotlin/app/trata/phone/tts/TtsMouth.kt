package app.trata.phone.tts

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import app.trata.core.alert.Language
import app.trata.core.flow.Mouth
import app.trata.core.readback.Utterance
import app.trata.phone.audio.nowNanos
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Android offline TTS behind [Mouth] (D18 build order). Picks an explicitly OFFLINE voice for hi-IN / ta-IN.
 * Played on the ALARM stream so a muted media volume can't silence the read-back.
 */
class TtsMouth(context: Context, private val lang: () -> Language) : Mouth {
    private val ready = CompletableDeferred<Boolean>()
    private val pending = ConcurrentHashMap<String, Pair<(Long) -> Unit, () -> Unit>>()

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready.complete(status == TextToSpeech.SUCCESS)
    }.apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) { pending[id]?.first?.invoke(nowNanos()) }
            override fun onDone(id: String) { pending.remove(id)?.second?.invoke() }
            @Deprecated("old API") override fun onError(id: String) { pending.remove(id)?.second?.invoke() }
            override fun onError(id: String, errorCode: Int) { pending.remove(id)?.second?.invoke() }
        })
    }

    @Volatile private var selectedFor: Language? = null

    /** True while the phone is speaking, and for 1.5 s after: the wake listener ignores its own voice. */
    @Volatile var speakingUntil: Long = 0
    fun isSpeaking(): Boolean = System.currentTimeMillis() < speakingUntil
    @Volatile var voiceName: String? = null
        private set

    /** Offline voice check for setup. Returns the voice, or null if none is installed offline. */
    suspend fun offlineVoice(l: Language): Voice? {
        if (withTimeoutOrNull(5_000) { ready.await() } != true) return null
        val loc = Locale.forLanguageTag(l.bcp47)
        return runCatching { tts.voices }.getOrNull().orEmpty()
            .filter { it.locale.language == loc.language }
            .filter { !it.isNetworkConnectionRequired }
            .filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }
            .sortedWith(compareByDescending<Voice> { it.locale.country == loc.country }.thenByDescending { it.quality })
            .firstOrNull()
    }

    private suspend fun select(l: Language): Boolean {
        if (selectedFor == l) return true
        val v = offlineVoice(l)
        if (v == null) {
            // Fall back to the language default, but never ask for a network voice.
            val r = tts.setLanguage(Locale.forLanguageTag(l.bcp47))
            Log.w(TAG, "no offline voice for $l; setLanguage=$r")
            if (r < TextToSpeech.LANG_AVAILABLE) return false
        } else {
            tts.voice = v
            voiceName = v.name
        }
        selectedFor = l
        return true
    }

    fun engineName(): String? = runCatching { tts.defaultEngine }.getOrNull()

    override suspend fun say(u: Utterance, onStart: (Long) -> Unit) {
        val l = lang()
        speakText(u.text(l), l, onStart)
    }

    /** Speak arbitrary text (profile confirmation). Returns when done, failed, or after a safety timeout. */
    suspend fun speakText(text: String, l: Language = lang(), onStart: (Long) -> Unit = {}) {
        if (withTimeoutOrNull(5_000) { ready.await() } != true) error("TTS engine not ready")
        if (!select(l)) error("no voice for $l")
        tts.setSpeechRate(0.9f) // calmer
        tts.setPitch(0.95f)
        val id = UUID.randomUUID().toString()
        val maxMs = 4_000L + text.length * 120L
        speakingUntil = System.currentTimeMillis() + maxMs
        withTimeoutOrNull(maxMs) {
            suspendCancellableCoroutine<Unit> { cont ->
                pending[id] = onStart to { if (cont.isActive) cont.resume(Unit) }
                cont.invokeOnCancellation { pending.remove(id); tts.stop() }
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
                if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, id) != TextToSpeech.SUCCESS) {
                    pending.remove(id); cont.resume(Unit)
                }
            }
        } ?: run { pending.remove(id); tts.stop(); Log.w(TAG, "speak timed out") }
        speakingUntil = System.currentTimeMillis() + 1_500
    }

    fun shutdown() = tts.shutdown()

    companion object { private const val TAG = "Trata/TTS" }
}
