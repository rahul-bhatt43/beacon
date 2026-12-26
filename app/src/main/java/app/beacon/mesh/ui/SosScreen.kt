package app.beacon.mesh.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.location.Location
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MedicalServices
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.Mesh
import app.beacon.mesh.net.Alert
import app.beacon.mesh.net.AlertKind
import app.beacon.mesh.net.GeoFix
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val HOLD_MS = 1_200

private val AlertKind.icon: ImageVector
    get() = when (this) {
        AlertKind.MEDICAL -> Icons.Rounded.MedicalServices
        AlertKind.TRAPPED -> Icons.Rounded.Lock
        AlertKind.DANGER -> Icons.Rounded.Warning
        AlertKind.SAFE, AlertKind.CANCELLED -> Icons.Rounded.CheckCircle
    }

private val AlertKind.choice: String
    get() = when (this) {
        AlertKind.MEDICAL -> "I need medical help"
        AlertKind.TRAPPED -> "I'm trapped"
        AlertKind.DANGER -> "I'm in danger"
        AlertKind.SAFE -> "I'm safe"
        AlertKind.CANCELLED -> "Sent by mistake"
    }

@Composable
fun SosScreen(mesh: Mesh, onAllowLocation: () -> Unit, onLocationSettings: () -> Unit) {
    val mine by mesh.mySos.collectAsStateWithLifecycle()
    val alerts by mesh.alerts.collectAsStateWithLifecycle()
    val fix by mesh.myFix.collectAsStateWithLifecycle()
    val locationAllowed by mesh.locationAllowed.collectAsStateWithLifecycle()
    val locationOn by mesh.locationOn.collectAsStateWithLifecycle()
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(10_000); value = System.currentTimeMillis() }
    }

    DisposableEffect(locationAllowed) {
        mesh.setViewingAlerts(true)
        onDispose { mesh.setViewingAlerts(false) }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val active = mine?.takeIf { it.urgent }
        alerts.filter { it.urgent }.forEach { key(it.sender) { AlertCard(it, fix, now) } }

        AnimatedContent(active != null, label = "sos") { on ->
            if (on) active?.let { ActiveSos(mesh, it, now) } else {
                StartSos(mesh) { if (!locationAllowed) onAllowLocation() }
            }
        }

        if (!locationAllowed) {
            LocationHint("Allow location so people can find you. It works without internet.", "Allow", onAllowLocation)
        } else if (!locationOn) {
            LocationHint("Location is off, so an SOS can't say where you are.", "Turn on", onLocationSettings)
        }
        alerts.filterNot { it.urgent }.forEach { key(it.sender) { AlertCard(it, fix, now) } }
    }
}

@Composable
private fun StartSos(mesh: Mesh, onSent: () -> Unit) {
    var kind by rememberSaveable { mutableStateOf(AlertKind.MEDICAL) }
    var note by rememberSaveable { mutableStateOf("") }
    SoftCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AlertKind.entries.filter { it.urgent }.forEach { option ->
                    KindOption(option, option == kind) { kind = option }
                }
            }
            OutlinedTextField(
                note, { note = it.replace('\n', ' ').take(Alert.MAX_NOTE_CHARS) }, Modifier.fillMaxWidth(),
                label = { Text("Details, if you can") }, placeholder = { Text("Floor, landmark, injuries") },
                shape = MaterialTheme.shapes.medium, maxLines = 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            HoldButton { mesh.sendAlert(kind, note); note = ""; onSent() }
            Text(
                "Hold to send. Repeats to everyone in reach until you stop it. It does not call emergency services.",
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { mesh.sendAlert(AlertKind.SAFE, note); note = "" }) {
                Text("Just tell people I'm safe", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun KindOption(kind: AlertKind, selected: Boolean, onSelect: () -> Unit) = Surface(
    shape = MaterialTheme.shapes.medium,
    color = if (selected) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = if (selected) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(kind.icon, null)
        Text(kind.choice, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (selected) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(20.dp))
    }
}

/** Needs a deliberate hold so it can't go off in a pocket. Screen readers can activate it directly. */
@Composable
private fun HoldButton(onSend: () -> Unit) {
    val send by rememberUpdatedState(onSend)
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier.size(164.dp)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "Send SOS"
                onClick { send(); true }
            }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val ring = scope.launch { progress.animateTo(1f, tween(HOLD_MS, easing = LinearEasing)) }
                    // Timed separately: with animations turned off the ring fills at once.
                    val timer = scope.launch {
                        delay(HOLD_MS.toLong())
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        send()
                    }
                    tryAwaitRelease()
                    timer.cancel()
                    ring.cancel()
                    scope.launch { progress.animateTo(0f, tween(200)) }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            progress = { progress.value }, modifier = Modifier.fillMaxSize(), strokeWidth = 7.dp,
            color = MaterialTheme.colorScheme.error, trackColor = MaterialTheme.colorScheme.errorContainer,
        )
        Box(
            Modifier.size(134.dp)
                .graphicsLayer { val s = 1f - 0.05f * progress.value; scaleX = s; scaleY = s }
                .background(MaterialTheme.colorScheme.error, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("SOS", style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onError) }
    }
}

@Composable
private fun ActiveSos(mesh: Mesh, alert: Alert, now: Long) {
    val receivedBy by mesh.receivedBy.collectAsStateWithLifecycle()
    Surface(
        Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Your SOS is on", style = MaterialTheme.typography.headlineMedium)
            Text(
                listOf(alert.kind.choice, alert.note).filter { it.isNotEmpty() }.joinToString(". "),
                style = MaterialTheme.typography.titleMedium,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    when (receivedBy.size) {
                        0 -> "No one has received it yet. Beacon keeps trying."
                        1 -> "Received by ${receivedBy.values.first()}"
                        else -> "Received by ${receivedBy.size} people: ${receivedBy.values.take(4).joinToString()}"
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                val place = alert.fix?.let {
                    val age = if (now - it.time > 5 * 60_000) ", from ${ago(it.time, now)}" else ""
                    "Sharing your location, accurate to about ${it.accuracy.roundToInt()} m$age"
                }
                Text(place ?: "Your location isn't known yet", style = MaterialTheme.typography.bodyLarge)
            }
            Surface(
                onClick = { mesh.sendAlert(AlertKind.SAFE, "") }, shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.onError, contentColor = MaterialTheme.colorScheme.error,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "I'm safe now", Modifier.padding(17.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            TextButton(
                onClick = { mesh.sendAlert(AlertKind.CANCELLED, "") }, modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Text("Sent by mistake", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onError)
            }
        }
    }
}

@Composable
private fun AlertCard(alert: Alert, myFix: GeoFix?, now: Long) {
    val context = LocalContext.current
    Surface(
        Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, shadowElevation = 1.dp,
        color = if (alert.urgent) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = if (alert.urgent) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = if (alert.fix != null && alert.urgent) 6.dp else 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Avatar(alert.sender, alert.name, 44.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(alert.headline(), style = MaterialTheme.typography.titleMedium)
                    if (alert.note.isNotEmpty()) Text(alert.note, style = MaterialTheme.typography.bodyLarge)
                    if (alert.urgent) {
                        Text(whereabouts(alert.fix, myFix, now), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text("Last heard ${ago(alert.time, now)}", style = MaterialTheme.typography.bodyMedium)
                }
            }
            val fix = alert.fix
            if (fix != null && alert.urgent) {
                Row(Modifier.align(Alignment.End)) {
                    val color = MaterialTheme.colorScheme.onErrorContainer
                    TextButton(onClick = { copyPlace(context, fix) }) { Text("Copy location", color = color) }
                    TextButton(onClick = { openMap(context, fix, alert.name) }) { Text("Open map", color = color) }
                }
            }
        }
    }
}

@Composable
private fun LocationHint(text: String, action: String, onClick: () -> Unit) = SoftCard(Modifier.fillMaxWidth()) {
    Row(
        Modifier.padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick) { Text(action, style = MaterialTheme.typography.labelLarge) }
    }
}

fun Alert.headline() = when (kind) {
    AlertKind.MEDICAL -> "$name needs medical help"
    AlertKind.TRAPPED -> "$name is trapped"
    AlertKind.DANGER -> "$name is in danger"
    AlertKind.SAFE -> "$name is safe"
    AlertKind.CANCELLED -> "$name's SOS was a mistake"
}

private fun ago(time: Long, now: Long): String {
    val minutes = (now - time).coerceAtLeast(0) / 60_000
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        else -> "${minutes / 60} h ago"
    }
}

private val COMPASS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

private fun whereabouts(theirs: GeoFix?, mine: GeoFix?, now: Long): String {
    if (theirs == null) return "Location not known"
    val age = if (now - theirs.time > 5 * 60_000) ", as of ${ago(theirs.time, now)}" else ""
    if (mine == null) return "Location shared$age"
    val result = FloatArray(2)
    Location.distanceBetween(mine.latitude, mine.longitude, theirs.latitude, theirs.longitude, result)
    val metres = result[0]
    // Closer than the two positions are accurate, a direction would be made up.
    if (metres < mine.accuracy + theirs.accuracy) {
        return "Within about ${(mine.accuracy + theirs.accuracy).roundToInt()} m of you$age"
    }
    val direction = COMPASS[(((result[1] + 360) % 360) / 45).roundToInt() % 8]
    val distance = if (metres < 1_000) "${(metres / 10).roundToInt() * 10} m" else "${(metres / 100).roundToInt() / 10.0} km"
    return "About $distance $direction of you$age"
}

private fun copyPlace(context: Context, fix: GeoFix) {
    context.getSystemService(ClipboardManager::class.java)
        .setPrimaryClip(ClipData.newPlainText("Location", "${fix.latitude}, ${fix.longitude}"))
    Toast.makeText(context, "Location copied", Toast.LENGTH_SHORT).show()
}

private fun openMap(context: Context, fix: GeoFix, name: String) {
    val at = "${fix.latitude},${fix.longitude}"
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$at?q=$at(${Uri.encode(name)})")))
    } catch (_: ActivityNotFoundException) {
        copyPlace(context, fix)
    }
}
