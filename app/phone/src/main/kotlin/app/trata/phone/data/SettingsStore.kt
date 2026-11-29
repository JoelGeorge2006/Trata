package app.trata.phone.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import app.trata.core.alert.Language
import app.trata.core.alert.LatLon
import app.trata.core.alert.MedicalProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** A location fix. [timeMs] is wall-clock (Location.time / System.currentTimeMillis). */
@Serializable
data class Fix(val lat: Double, val lon: Double, val timeMs: Long, val accuracyM: Float? = null, val manual: Boolean = false) {
    fun latLon() = LatLon(lat, lon)
}

/** Everything the phone persists. Small, so one JSON file in DataStore. */
@Serializable
data class Settings(
    val language: Language? = null,
    val profile: MedicalProfile? = null,
    val lastFix: Fix? = null,
    /** Golden-clip and debug toggles live here too, so they survive restarts. */
    val armed: Boolean = false,
    /** The paired case (spec §4: one phone per case, MAC stored at setup). */
    val caseMac: String? = null,
    val caseName: String? = null,
    // Online mode (online spec §5, app/API.md)
    val serverUrl: String? = null,
    /** Device token: valid until logout or revocation, so an SOS is never blocked by a login screen. */
    val token: String? = null,
    val userName: String? = null,
    val userPhone: String? = null,
    /** Cached from the server at login for offline use (SMS + call target). */
    val responderPhone: String? = null,
    /** Listen for "Trata bachao" while armed (spike 1; can be switched off). */
    val wakeEnabled: Boolean = true,
)

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

private object SettingsSerializer : Serializer<Settings> {
    override val defaultValue = Settings()
    override suspend fun readFrom(input: InputStream): Settings = try {
        json.decodeFromString(Settings.serializer(), input.readBytes().decodeToString())
    } catch (e: Exception) {
        throw CorruptionException("bad settings", e)
    }
    override suspend fun writeTo(t: Settings, output: OutputStream) =
        output.write(json.encodeToString(Settings.serializer(), t).encodeToByteArray())
}

class SettingsStore(context: Context, scope: CoroutineScope) {
    private val store: DataStore<Settings> = DataStoreFactory.create(
        serializer = SettingsSerializer,
        // A corrupt file must never brick the SOS path: fall back to defaults.
        corruptionHandler = ReplaceFileCorruptionHandler { Settings() },
        scope = scope,
        produceFile = { File(context.filesDir, "settings.json") },
    )

    val flow: Flow<Settings> = store.data

    suspend fun get(): Settings = store.data.first()

    suspend fun update(f: (Settings) -> Settings) {
        store.updateData(f)
    }
}
