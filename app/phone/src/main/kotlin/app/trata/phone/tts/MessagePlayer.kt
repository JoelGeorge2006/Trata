package app.trata.phone.tts

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import app.trata.core.online.ApiMessage
import app.trata.phone.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/**
 * Responder -> caller message on the phone, even if the call was never picked up:
 * a soft chime, the responder's own voice note (if any), then the translation in the caller's language (offline TTS).
 */
object MessagePlayer {
    suspend fun play(g: Graph, sosId: String, m: ApiMessage) {
        Log.i("Trata/Msg", "playing responder message ${m.id} (${m.kind})")
        app.trata.phone.audio.Chime.play()
        if (m.hasAudio) {
            val bytes = g.api.download("/api/sos/$sosId/messages/${m.id}/audio")
            if (bytes != null) {
                val f = File(g.app.cacheDir, "msg-${m.id}").apply { writeBytes(bytes) }
                playFile(g, f)
            }
        }
        val say = m.textNative?.takeIf { it.isNotBlank() } ?: m.text?.takeIf { it.isNotBlank() } ?: return
        g.tts.speakText("बचाव दल का संदेश: $say")
    }

    private suspend fun playFile(g: Graph, f: File) = withContext(Dispatchers.Main) {
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            mp.setDataSource(f.absolutePath)
            mp.prepare()
            g.tts.speakingUntil = System.currentTimeMillis() + mp.duration + 1_500 // wake listener ignores it
            withTimeoutOrNull(120_000) {
                suspendCancellableCoroutine<Unit> { c ->
                    mp.setOnCompletionListener { if (c.isActive) c.resume(Unit) }
                    mp.setOnErrorListener { _, _, _ -> if (c.isActive) c.resume(Unit); true }
                    mp.start()
                }
            }
        } catch (e: Exception) {
            Log.w("Trata/Msg", "voice note failed: ${e.javaClass.simpleName}")
        } finally {
            mp.release()
        }
    }
}
