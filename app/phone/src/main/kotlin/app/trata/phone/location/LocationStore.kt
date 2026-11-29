package app.trata.phone.location

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import app.trata.core.flow.LocationSnapshot
import app.trata.phone.data.Fix
import app.trata.phone.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Last-known location (spec D1), fully offline: GPS works in airplane mode.
 * Every fix is persisted with its timestamp. A manual fix (entered at setup) is kept until a real GPS fix
 * replaces it, and is always flagged as manual. No fix ever → null.
 */
class LocationStore(private val context: Context, private val settings: SettingsStore, private val scope: CoroutineScope) {
    private val lm = context.getSystemService(LocationManager::class.java)
    private var listening = false

    private val listener = LocationListener { loc -> save(loc) }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        if (listening || !hasPermission() || lm == null) return
        listening = true
        // Seed from whatever the OS already knows (passive/GPS), then keep listening.
        listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.FUSED_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let(::save)
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            runCatching {
                if (lm.allProviders.contains(p)) lm.requestLocationUpdates(p, 30_000L, 10f, listener, Looper.getMainLooper())
            }.onFailure { Log.w(TAG, "no updates from $p: $it") }
        }
    }

    fun stop() {
        if (!listening) return
        listening = false
        runCatching { lm?.removeUpdates(listener) }
    }

    private fun save(loc: Location) {
        scope.launch {
            settings.update { s ->
                val prev = s.lastFix
                // Keep the newest real fix. A real fix always replaces a manual one.
                if (prev != null && !prev.manual && prev.timeMs >= loc.time) s
                else s.copy(lastFix = Fix(loc.latitude, loc.longitude, loc.time, if (loc.hasAccuracy()) loc.accuracy else null))
            }
        }
    }

    suspend fun setManual(lat: Double, lon: Double) {
        settings.update { it.copy(lastFix = Fix(lat, lon, System.currentTimeMillis(), null, manual = true)) }
    }

    suspend fun snapshot(): LocationSnapshot {
        val f = settings.get().lastFix ?: return LocationSnapshot.NONE
        val age = ((System.currentTimeMillis() - f.timeMs) / 1000).coerceAtLeast(0)
        return LocationSnapshot(runCatching { f.latLon() }.getOrNull(), age, f.manual)
    }

    companion object { private const val TAG = "Trata/Location" }
}
