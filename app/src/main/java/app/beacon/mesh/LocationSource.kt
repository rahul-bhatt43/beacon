package app.beacon.mesh

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.util.Log
import androidx.core.content.ContextCompat
import app.beacon.mesh.net.GeoFix

/** This phone's position from GPS (works offline) and, when there is one, the network. */
class LocationSource(
    private val context: Context,
    private val handler: Handler,
    private val onFix: (GeoFix) -> Unit,
) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var running = false
    private var best: Location? = null

    // A full object, not a lambda: older Android versions call every one of these methods.
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = offer(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Called by Android 9 and older")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    @SuppressLint("MissingPermission")
    fun update(wanted: Boolean) {
        val run = wanted && allowed(context)
        if (run == running) return
        running = run
        if (!run) {
            manager.removeUpdates(listener)
            return
        }
        val fine = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
        for (provider in manager.allProviders) {
            val usable = provider == LocationManager.NETWORK_PROVIDER ||
                (fine && provider == LocationManager.GPS_PROVIDER)
            if (!usable) continue
            try {
                manager.getLastKnownLocation(provider)
                    ?.takeIf { System.currentTimeMillis() - it.time < OLDEST_USEFUL_MS }?.let(::offer)
                manager.requestLocationUpdates(provider, INTERVAL_MS, 0f, listener, handler.looper)
            } catch (e: SecurityException) {
                Log.w("BeaconLocation", "$provider refused", e)
            }
        }
    }

    private fun offer(new: Location) {
        val old = best
        // Prefer accuracy, unless what we have is getting old.
        if (old != null && new.accuracy > old.accuracy * 1.5f && new.time - old.time < STALE_MS) return
        if (old != null && new.time < old.time) return
        best = new
        onFix(GeoFix(new.latitude, new.longitude, new.accuracy, new.time))
    }

    companion object {
        private const val INTERVAL_MS = 10_000L
        private const val STALE_MS = 60_000L
        private const val OLDEST_USEFUL_MS = 2 * 60 * 60_000L

        val PERMISSIONS = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

        fun allowed(context: Context) = PERMISSIONS.any { granted(context, it) }

        private fun granted(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}
