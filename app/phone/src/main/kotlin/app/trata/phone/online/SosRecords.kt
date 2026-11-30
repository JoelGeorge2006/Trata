package app.trata.phone.online

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.util.Log
import app.trata.core.online.ApiJson
import app.trata.core.online.Dialer
import app.trata.core.online.SmsSender
import app.trata.core.online.SosRecord
import app.trata.core.online.SosStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Every SOS as a JSON file in app-private storage (online spec §3 step 3). Survives restarts; the outbox reads it. */
class FileSosStore(context: Context) : SosStore {
    private val dir = File(context.filesDir, "sos").apply { mkdirs() }
    private val lock = Mutex()

    override suspend fun save(r: SosRecord) = withContext(Dispatchers.IO) {
        lock.withLock {
            val tmp = File(dir, "${r.request.id}.json.tmp")
            tmp.writeText(ApiJson.encodeToString(SosRecord.serializer(), r))
            tmp.renameTo(File(dir, "${r.request.id}.json")) // atomic replace
            Unit
        }
    }

    suspend fun all(): List<SosRecord> = withContext(Dispatchers.IO) {
        lock.withLock {
            dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
                runCatching { ApiJson.decodeFromString(SosRecord.serializer(), f.readText()) }.getOrNull()
            }.sortedByDescending { it.request.createdAt }
        }
    }

    suspend fun latest(): SosRecord? = all().firstOrNull()

    suspend fun get(id: String): SosRecord? = all().firstOrNull { it.request.id == id }

    /** Read-modify-write one record. */
    suspend fun update(id: String, f: (SosRecord) -> SosRecord): SosRecord? {
        val cur = get(id) ?: return null
        val next = f(cur)
        save(next)
        return next
    }
}

/** Places the call from the service via TelecomManager (works without an activity; spike 2 checks the lock screen). */
class AndroidDialer(private val context: Context) : Dialer {
    @SuppressLint("MissingPermission")
    override fun dial(number: String): Boolean = try {
        val tm = context.getSystemService(TelecomManager::class.java)
        tm.placeCall(Uri.fromParts("tel", number, null), null)
        Log.i(TAG, "call placed")
        true
    } catch (e: Exception) {
        Log.e(TAG, "call failed: ${e.javaClass.simpleName}")
        false
    }

    companion object { private const val TAG = "Trata/Call" }
}

class AndroidSms(private val context: Context) : SmsSender {
    override fun send(to: String, text: String): Boolean = try {
        val sm = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java) else @Suppress("DEPRECATION") SmsManager.getDefault()
        val parts = sm.divideMessage(text)
        if (parts.size <= 1) sm.sendTextMessage(to, null, text, null, null) else sm.sendMultipartTextMessage(to, null, parts, null, null)
        Log.i("Trata/SMS", "fallback SMS handed to the radio (${text.length} chars, ${parts.size} part(s))")
        true
    } catch (e: Exception) {
        Log.e("Trata/SMS", "SMS failed: ${e.javaClass.simpleName}")
        false
    }
}

/** True while a phone call is active: status speech waits until the call is over (online spec §3 step 7). */
fun inCall(context: Context): Boolean {
    val mode = context.getSystemService(AudioManager::class.java)?.mode ?: return false
    return mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_RINGTONE
}
