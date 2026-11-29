package app.trata.phone.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import app.trata.core.alert.Language
import app.trata.core.flow.Mouth
import app.trata.core.readback.Utterance
import app.trata.phone.audio.Engines
import app.trata.phone.audio.Wav
import app.trata.phone.audio.nowNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Stage voice (D18): concatenates pre-recorded per-language clips `files/clips/<hi|ta>/<key>.wav`
 * (spec §5.4). Any phrase group with a missing clip is spoken by [tts] instead, so a partial clip set still works.
 */
class ClipMouth(context: Context, private val tts: TtsMouth, private val lang: () -> Language) : Mouth {
    private val root = context.getExternalFilesDir("clips")

    fun dir(l: Language) = File(root, if (l == Language.HINDI) "hi" else "ta")
    fun clip(l: Language, key: String) = File(dir(l), "$key.wav")

    override suspend fun say(u: Utterance, onStart: (Long) -> Unit) {
        val l = lang()
        var started = false
        val first: (Long) -> Unit = { t -> if (!started) { started = true; onStart(t) } }
        val batch = mutableListOf<List<File>>()
        suspend fun flush() {
            if (batch.isNotEmpty()) { play(batch.toList(), first); batch.clear() }
        }
        for (group in u.groups) {
            val files = group.map { clip(l, it) }
            if (files.all { it.isFile }) {
                batch += files
            } else {
                flush()
                tts.speakText(Utterance(listOf(group)).text(l), l, first)
            }
        }
        flush()
    }

    /** Groups separated by 160 ms, words inside a group by 40 ms. Alarm stream, like the TTS. */
    private suspend fun play(groups: List<List<File>>, onStart: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val sr = Engines.SAMPLE_RATE
        val parts = ArrayList<FloatArray>()
        groups.forEachIndexed { gi, g ->
            if (gi > 0) parts += FloatArray(sr * 160 / 1000)
            g.forEachIndexed { wi, f ->
                if (wi > 0) parts += FloatArray(sr * 40 / 1000)
                runCatching { Wav.to16k(Wav.read(f)) }.onSuccess { parts += it }.onFailure { Log.w(TAG, "bad clip $f: $it") }
            }
        }
        val n = parts.sumOf { it.size }
        if (n == 0) return@withContext
        val pcm = ShortArray(n)
        var i = 0
        for (p in parts) for (s in p) pcm[i++] = (s.coerceIn(-1f, 1f) * 32767).toInt().toShort()
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(n * 2)
            .build()
        try {
            track.write(pcm, 0, n)
            track.play()
            onStart(nowNanos())
            delay(n * 1000L / sr + 80)
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    companion object { private const val TAG = "Trata/Clips" }
}
