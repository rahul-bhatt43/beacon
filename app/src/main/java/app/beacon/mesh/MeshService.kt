package app.beacon.mesh

import android.Manifest
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.beacon.mesh.voice.Call

/** Keeps the mesh alive while the app is in the background, so this phone still relays for others. */
class MeshService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE) {
            mesh.setEnabled(false)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_DECLINE) {
            mesh.calls.hangUp()
            return START_STICKY
        }
        if (!showForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        current = this
        mesh.onServiceRunning(true)
        return START_STICKY
    }

    /** Also run when a call or SOS begins or ends, since Android ties permissions to it. */
    private fun showForeground(): Boolean {
        val pause = PendingIntent.getService(
            this, 1, Intent(this, MeshService::class.java).setAction(ACTION_PAUSE), PendingIntent.FLAG_IMMUTABLE,
        )
        val sos = mesh.mySos.value?.urgent == true
        val call = mesh.calls.call.value?.takeIf { it.phase == Call.Phase.ACTIVE }
        val notification = NotificationCompat.Builder(this, BeaconApp.CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.beacon_accent))
            .setContentTitle(if (call != null) "Call with ${call.name}" else if (sos) "Your SOS is on" else "Beacon is on")
            .setContentText(
                if (sos) "Repeating to everyone in reach. Open Beacon to stop it."
                else "Reachable by people nearby and passing on their messages"
            )
            .setContentIntent(BeaconApp.openApp(this))
            .setOngoing(true)
            .apply { if (!sos && call == null) addAction(0, "Pause", pause) }
            .build()
        val basic = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        try {
            // Let an SOS update its position, and a call use the microphone, with the screen off.
            var types = basic
            if (sos && LocationSource.allowed(this)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            if (call != null && Build.VERSION.SDK_INT >= 30 && mic == PackageManager.PERMISSION_GRANTED) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (types != basic) {
                try {
                    ServiceCompat.startForeground(this, 1, notification, types)
                } catch (e: SecurityException) {
                    // Android restarted us in the background: carry on with the last known position.
                    ServiceCompat.startForeground(this, 1, notification, basic)
                }
            } else {
                ServiceCompat.startForeground(this, 1, notification, basic)
            }
        } catch (e: RuntimeException) {
            // Permission revoked, or Android restarted us at a moment it forbids foreground work.
            Log.w("BeaconService", "Could not stay in the foreground", e)
            return false
        }
        return true
    }

    override fun onDestroy() {
        current = null
        mesh.onServiceRunning(false)
        super.onDestroy()
    }

    companion object {
        private const val ACTION_PAUSE = "pause"
        const val ACTION_DECLINE = "decline"
        private var current: MeshService? = null

        /** Main thread. Does nothing if the service isn't running. */
        fun refresh() {
            current?.showForeground()
        }
    }
}
