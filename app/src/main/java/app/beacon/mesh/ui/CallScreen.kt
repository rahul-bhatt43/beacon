package app.beacon.mesh.ui

import android.os.SystemClock
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.beacon.mesh.voice.Call
import app.beacon.mesh.voice.Calls
import kotlinx.coroutines.delay

/** Covers everything, including on the lock screen, where nothing else of Beacon may show. */
@Composable
fun CallScreen(call: Call, calls: Calls, onAnswer: () -> Unit) {
    BackHandler { } // Ending a call takes a deliberate press of the red button.
    val seconds by produceState(0L, call.phase, call.connectedAt) {
        while (call.phase == Call.Phase.ACTIVE) {
            value = (SystemClock.elapsedRealtime() - call.connectedAt) / 1000
            delay(250)
        }
    }
    val status = when (call.phase) {
        Call.Phase.ENDED -> call.outcome
        Call.Phase.ACTIVE -> DateUtils.formatElapsedTime(seconds)
        Call.Phase.RINGING -> if (call.incoming) "is calling you" else if (call.reached) "Ringing" else "Calling"
    }
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            // Taps must not fall through to the chat underneath.
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {})
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (call.phase == Call.Phase.RINGING) Pulse()
                Avatar(call.peerId, call.name, 124.dp)
            }
            Spacer(Modifier.height(28.dp))
            Text(
                call.name, style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                status, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                // The running clock would be read out every second.
                modifier = if (call.phase == Call.Phase.ACTIVE) Modifier
                else Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.height(72.dp))
            AnimatedContent(call.phase == Call.Phase.RINGING && call.incoming, label = "controls") { asking ->
                Row(horizontalArrangement = Arrangement.spacedBy(if (asking) 72.dp else 28.dp)) {
                    if (asking) {
                        RoundAction(Icons.Rounded.CallEnd, "Decline", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError, onClick = { calls.hangUp() })
                        RoundAction(Icons.Rounded.Call, "Answer", Color(0xFF1B7F4B), Color.White, onClick = onAnswer)
                    } else {
                        val active = call.phase == Call.Phase.ACTIVE
                        Toggle(Icons.Rounded.MicOff, "Mute", call.muted, active) { calls.setMuted(!call.muted) }
                        RoundAction(
                            Icons.Rounded.CallEnd, "End", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError,
                            enabled = call.phase != Call.Phase.ENDED, onClick = { calls.hangUp() },
                        )
                        Toggle(Icons.AutoMirrored.Rounded.VolumeUp, "Speaker", call.speaker, active) { calls.setSpeaker(!call.speaker) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pulse() {
    val beat by rememberInfiniteTransition(label = "ring").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1500), RepeatMode.Restart), label = "ring",
    )
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier.size(124.dp).graphicsLayer {
            scaleX = 1f + 0.45f * beat
            scaleY = 1f + 0.45f * beat
            alpha = 0.22f * (1f - beat)
        }.background(color, CircleShape)
    )
}

@Composable
private fun Toggle(icon: ImageVector, label: String, on: Boolean, enabled: Boolean, onClick: () -> Unit) = RoundAction(
    icon, label,
    if (on) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.surfaceContainerHighest,
    if (on) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurface,
    enabled, state = if (on) "On" else "Off", onClick,
)

@Composable
private fun RoundAction(
    icon: ImageVector, label: String, color: Color, content: Color, enabled: Boolean = true, state: String? = null,
    onClick: () -> Unit,
) = Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Surface(
        onClick = onClick, enabled = enabled, shape = CircleShape, contentColor = content,
        color = if (enabled) color else color.copy(alpha = 0.4f),
        modifier = Modifier.size(72.dp).semantics {
            contentDescription = label
            if (state != null) stateDescription = state
        },
    ) { Box(contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size(30.dp)) } }
    // Tappable too, but silent for screen readers, which already have the button.
    Text(
        label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clickable(remember { MutableInteractionSource() }, null, enabled, onClick = onClick)
            .clearAndSetSemantics { },
    )
}

@Composable
fun CallNeedsWifiDialog(name: String, onWifiSettings: () -> Unit, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text("Connect over Wi-Fi to call", style = MaterialTheme.typography.titleLarge) },
    text = {
        Text(
            "Calls need both phones on the same Wi-Fi. No internet is needed:\n\n" +
                "1. Turn on the hotspot on one phone.\n" +
                "2. Join it from the other phone's Wi-Fi settings.\n" +
                "3. Wait until this chat says \"On the same Wi-Fi\".\n\n" +
                "Voice notes to $name work without Wi-Fi.",
            style = MaterialTheme.typography.bodyLarge,
        )
    },
    confirmButton = { TextButton({ onWifiSettings(); onClose() }) { Text("Wi-Fi settings") } },
    dismissButton = { TextButton(onClose) { Text("Close") } },
)
