package app.beacon.mesh

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.ui.AppShell
import app.beacon.mesh.ui.BeaconTheme
import app.beacon.mesh.ui.Destination
import app.beacon.mesh.ui.WelcomeScreen

class MainActivity : ComponentActivity() {
    private var askedBefore = false
    private var askedLocation = false

    /** Where a tapped notification leads, until the screen has gone there. */
    private var destination by mutableStateOf<Destination?>(null)

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mesh.syncService()
        mesh.refresh()
    }
    private val askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mesh.syncService()
        mesh.refresh()
    }
    private val turnOnBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        mesh.refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        showOverLockScreen(mesh.calls.call.value != null)
        enableEdgeToEdge()
        splash.setKeepOnScreenCondition { !mesh.loaded.value }
        splash.setOnExitAnimationListener { screen ->
            // Android shows no icon when opened from a notification, and then this getter throws.
            runCatching { screen.iconView }.getOrNull()
                ?.animate()?.scaleX(1.25f)?.scaleY(1.25f)?.setDuration(220)?.start()
            screen.view.animate().alpha(0f).setDuration(220).withEndAction(screen::remove).start()
        }
        askedBefore = savedInstanceState?.getBoolean(ASKED) ?: false
        askedLocation = savedInstanceState?.getBoolean(ASKED_LOCATION) ?: false
        if (savedInstanceState == null) readDestination(intent)

        setContent {
            BeaconTheme {
                val name by mesh.name.collectAsStateWithLifecycle()
                val mySos by mesh.mySos.collectAsStateWithLifecycle()
                // The background service needs location access only while an SOS is running.
                LaunchedEffect(mySos?.urgent) { mesh.syncService() }
                val call by mesh.calls.call.collectAsStateWithLifecycle()
                // Only a call may appear over the lock screen, and only for as long as it lasts.
                LaunchedEffect(call != null) { showOverLockScreen(call != null) }
                Crossfade(name.isNotEmpty(), animationSpec = tween(300), label = "welcome") { ready ->
                    if (ready) {
                        AppShell(mesh, destination, { destination = null }, ::fix, ::requestLocation)
                    } else {
                        WelcomeScreen { mesh.setName(it); requestPermissions() }
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun showOverLockScreen(show: Boolean) {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(show)
            setTurnScreenOn(show)
        } else {
            val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            if (show) window.addFlags(flags) else window.clearFlags(flags)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readDestination(intent)
    }

    private fun readDestination(intent: Intent) {
        destination = when {
            intent.action == BeaconApp.ANSWER -> Destination.Answer
            intent.getBooleanExtra(BeaconApp.EXTRA_SOS, false) -> Destination.Sos
            intent.hasExtra(BeaconApp.EXTRA_CHAT) -> Destination.Chat(intent.getLongExtra(BeaconApp.EXTRA_CHAT, 0))
            else -> return
        }
    }

    override fun onStart() {
        super.onStart()
        (application as BeaconApp).setVisible(true)
        mesh.syncService()
        mesh.refresh()
    }

    override fun onStop() {
        (application as BeaconApp).setVisible(false)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(ASKED, askedBefore)
        outState.putBoolean(ASKED_LOCATION, askedLocation)
    }

    private fun requestPermissions() {
        askedBefore = true
        val wanted = Mesh.requiredPermissions() +
            if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
        askPermissions.launch(wanted.toTypedArray())
    }

    private fun requestLocation() {
        val blocked = askedLocation && LocationSource.PERMISSIONS.none(::shouldShowRequestPermissionRationale)
        if (blocked) return openAppSettings()
        askedLocation = true
        askLocation.launch(LocationSource.PERMISSIONS.toTypedArray())
    }

    private fun openAppSettings() =
        open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private fun fix(status: MeshStatus) {
        when (status) {
            MeshStatus.RUNNING -> Unit
            MeshStatus.PAUSED -> mesh.setEnabled(true)
            MeshStatus.BLUETOOTH_OFF -> turnOnBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            MeshStatus.LOCATION_OFF -> open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            MeshStatus.NEEDS_PERMISSION -> {
                // After repeated refusals Android stops showing the dialog, so send people to settings.
                val blocked = askedBefore && Mesh.requiredPermissions().none(::shouldShowRequestPermissionRationale)
                if (blocked) openAppSettings() else requestPermissions()
            }
        }
    }

    private fun open(intent: Intent) = try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }

    private companion object {
        const val ASKED = "asked"
        const val ASKED_LOCATION = "askedLocation"
    }
}
