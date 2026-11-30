package app.trata.phone.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** A soft two-note chime (soothing, not an alarm beep) when the Trata bubble opens. */
object Chime {
    suspend fun play() = withContext(Dispatchers.IO) {
        runCatching {
            val sr = 22_050
            val notes = listOf(659.25 to 0.0, 987.77 to 0.16) // E5 then B5, gentle fifth
            val n = (sr * 1.1).toInt()
            val pcm = ShortArray(n)
            for ((f, start) in notes) {
                val s0 = (start * sr).toInt()
                for (i in s0 until n) {
                    val t = (i - s0).toDouble() / sr
                    val env = (1 - exp(-t * 60)) * exp(-t * 3.2)
                    val v = 0.16 * env * (sin(2 * PI * f * t) + 0.25 * sin(4 * PI * f * t))
                    pcm[i] = (pcm[i] + v * 32767).toInt().coerceIn(-32767, 32767).toShort()
                }
            }
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(n * 2).build()
            track.write(pcm, 0, n)
            track.play()
            delay(1_200)
            track.release()
        }
    }
}
