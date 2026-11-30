package app.trata.phone.online

import android.util.Log
import app.trata.core.online.ApiErrorBody
import app.trata.core.online.ApiJson
import app.trata.core.online.ApiProfile
import app.trata.core.online.ApiResult
import app.trata.core.online.AuthResponse
import app.trata.core.online.LoginRequest
import app.trata.core.online.MeResponse
import app.trata.core.online.RegisterRequest
import app.trata.core.online.SosApi
import app.trata.core.online.SosRequest
import app.trata.core.online.SosStatus
import app.trata.core.online.UpdateRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * app/API.md v1 over HttpURLConnection (no extra dependencies). Never throws: every call returns an [ApiResult].
 * Never logs bodies, tokens or personal data (online spec §6).
 */
class HttpApi(private val baseUrl: suspend () -> String?, private val token: suspend () -> String?) : SosApi {

    override suspend fun create(req: SosRequest): ApiResult<SosStatus> =
        call("POST", "/api/sos", ApiJson.encodeToString(SosRequest.serializer(), req), SosStatus.serializer(), connectMs = 4_000, readMs = 5_000)

    override suspend fun update(sosId: String, req: UpdateRequest): ApiResult<SosStatus> =
        call("POST", "/api/sos/$sosId/updates", ApiJson.encodeToString(UpdateRequest.serializer(), req), SosStatus.serializer())

    override suspend fun status(sosId: String): ApiResult<SosStatus> = call("GET", "/api/sos/$sosId/status", null, SosStatus.serializer())

    override suspend fun uploadAudio(sosId: String, wav: ByteArray): ApiResult<SosStatus> =
        raw("/api/sos/$sosId/audio", wav, "audio/wav", SosStatus.serializer())

    /** Download bytes (responder voice note). Null on any failure. */
    suspend fun download(path: String): ByteArray? = withContext(Dispatchers.IO) {
        val base = baseUrl()?.trimEnd('/') ?: return@withContext null
        runCatching {
            val c = URL(base + path).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000; c.readTimeout = 20_000
            token()?.let { c.setRequestProperty("Authorization", "Bearer $it") }
            try { if (c.responseCode == 200) c.inputStream.use { it.readBytes() } else null } finally { c.disconnect() }
        }.getOrNull()
    }

    suspend fun login(r: LoginRequest): ApiResult<AuthResponse> =
        call("POST", "/api/auth/login", ApiJson.encodeToString(LoginRequest.serializer(), r), AuthResponse.serializer(), auth = false)

    suspend fun register(r: RegisterRequest): ApiResult<AuthResponse> =
        call("POST", "/api/auth/register", ApiJson.encodeToString(RegisterRequest.serializer(), r), AuthResponse.serializer(), auth = false)

    suspend fun me(): ApiResult<MeResponse> = call("GET", "/api/me", null, MeResponse.serializer())

    suspend fun putProfile(p: ApiProfile): ApiResult<ApiProfile> =
        call("PUT", "/api/me/profile", ApiJson.encodeToString(ApiProfile.serializer(), p), ApiProfile.serializer())

    suspend fun logout(): ApiResult<Unit> = call("POST", "/api/auth/logout", "{}", null)

    private suspend fun <T> raw(path: String, bytes: ByteArray, type: String, ser: KSerializer<T>): ApiResult<T> = withContext(Dispatchers.IO) {
        val base = baseUrl()?.trimEnd('/') ?: return@withContext ApiResult.Network("no server URL set")
        val conn = try { URL(base + path).openConnection() as HttpURLConnection } catch (e: Exception) { return@withContext ApiResult.Network("bad URL") }
        try {
            conn.requestMethod = "POST"; conn.connectTimeout = 8_000; conn.readTimeout = 30_000; conn.doOutput = true
            conn.setRequestProperty("Content-Type", type)
            token()?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
            Log.i(TAG, "POST ${path.substringAfterLast('/')} (${bytes.size} B) → $code")
            if (code in 200..299) ApiResult.Ok(ApiJson.decodeFromString(ser, text)) else ApiResult.Http(code, null)
        } catch (e: Exception) {
            ApiResult.Network(e.javaClass.simpleName)
        } finally { conn.disconnect() }
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> call(
        method: String, path: String, body: String?, ser: KSerializer<T>?,
        auth: Boolean = true, connectMs: Int = 8_000, readMs: Int = 10_000,
    ): ApiResult<T> = withContext(Dispatchers.IO) {
        val base = baseUrl()?.trimEnd('/') ?: return@withContext ApiResult.Network("no server URL set")
        val conn = try {
            URL(base + path).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return@withContext ApiResult.Network("bad server URL")
        }
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectMs
            conn.readTimeout = readMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Accept", "application/json")
            if (auth) token()?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.encodeToByteArray()) }
            }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)?.use { it.readBytes().decodeToString() } ?: ""
            Log.i(TAG, "$method ${path.substringBefore("/status")} → $code")
            if (code in 200..299) {
                val value: T = if (ser == null || text.isBlank()) Unit as T else ApiJson.decodeFromString(ser, text)
                ApiResult.Ok(value, created = code == 201)
            } else {
                val err = runCatching { ApiJson.decodeFromString(ApiErrorBody.serializer(), text).error.code }.getOrNull()
                ApiResult.Http(code, err)
            }
        } catch (e: IOException) {
            ApiResult.Network(e.javaClass.simpleName)
        } catch (e: Exception) {
            ApiResult.Network("bad response: ${e.javaClass.simpleName}")
        } finally {
            conn.disconnect()
        }
    }

    companion object { private const val TAG = "Trata/Http" }
}

fun ApiResult<*>.describe(): String = when (this) {
    is ApiResult.Ok -> "OK"
    is ApiResult.Http -> when (status) {
        401 -> "wrong phone number or password"
        409 -> if (code == "phone_taken") "this phone number is already registered" else "conflict"
        429 -> "too many attempts, wait a few minutes"
        else -> "server error $status${code?.let { " ($it)" } ?: ""}"
    }
    is ApiResult.Network -> "can't reach the server ($message)"
}
