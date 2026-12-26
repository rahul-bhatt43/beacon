package app.beacon.mesh.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.net.VoicePart
import app.beacon.mesh.voice.VoicePlayer
import java.io.File
import kotlinx.coroutines.delay

/** Runs an action once the microphone may be used, asking first if needed. */
@Composable
fun rememberMicrophoneGate(): (() -> Unit) -> Unit {
    val context = LocalContext.current
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) pending?.invoke()
        else Toast.makeText(context, "Allow the microphone for Beacon in Android's settings", Toast.LENGTH_LONG).show()
        pending = null
    }
    return { action ->
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
        if (granted == PackageManager.PERMISSION_GRANTED) action() else {
            pending = action
            ask.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

@Composable
fun VoiceBubble(id: Long, durationMs: Int, fileOf: (Long) -> File?) {
    val playing by VoicePlayer.playing.collectAsStateWithLifecycle()
    val mine = playing?.takeIf { it.id == id }
    val color = LocalContentColor.current
    Row(
        Modifier.padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton({ fileOf(id)?.let { VoicePlayer.toggle(id, it) } }) {
            Icon(
                if (mine != null) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                if (mine != null) "Stop" else "Play voice message", Modifier.size(28.dp),
            )
        }
        LinearProgressIndicator(
            progress = { mine?.progress ?: 0f }, modifier = Modifier.width(112.dp), color = color,
            trackColor = color.copy(alpha = 0.28f), gapSize = 0.dp, drawStopIndicator = {},
        )
        Text(
            DateUtils.formatElapsedTime(((durationMs + 500) / 1000).coerceAtLeast(1).toLong()),
            Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
fun RecordingBar(onDiscard: () -> Unit, onSend: () -> Unit) {
    val elapsed by produceState(0L) {
        val start = SystemClock.elapsedRealtime()
        while (value < VoicePart.MAX_DURATION_MS) {
            delay(100)
            value = (SystemClock.elapsedRealtime() - start).coerceAtMost(VoicePart.MAX_DURATION_MS.toLong())
        }
    }
    val blink by rememberInfiniteTransition(label = "rec").animateFloat(
        1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "rec",
    )
    val full = elapsed >= VoicePart.MAX_DURATION_MS
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            Modifier.weight(1f), shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 2.dp,
        ) {
            Row(
                Modifier.heightIn(min = 52.dp).padding(start = 18.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.size(10.dp).graphicsLayer { alpha = if (full) 1f else blink }
                        .background(MaterialTheme.colorScheme.error, CircleShape)
                )
                Text(DateUtils.formatElapsedTime(elapsed / 1000), style = MaterialTheme.typography.titleMedium)
                Text(
                    if (full) "30 seconds is the limit" else "Recording", Modifier.weight(1f), maxLines = 1,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onDiscard) { Icon(Icons.Rounded.DeleteOutline, "Discard recording") }
            }
        }
        IconButton(
            onSend, Modifier.size(52.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) { Icon(Icons.Rounded.ArrowUpward, "Send voice message") }
    }
}
