package app.beacon.mesh.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.Mesh
import app.beacon.mesh.MeshStatus
import app.beacon.mesh.net.Peer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun NearbyScreen(mesh: Mesh, onOpenChat: (Long) -> Unit) {
    val peers by mesh.peers.collectAsStateWithLifecycle()
    val status by mesh.status.collectAsStateWithLifecycle()
    val name by mesh.name.collectAsStateWithLifecycle()
    val running = status == MeshStatus.RUNNING

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "map") { ReachMap(mesh.selfId, name, peers, running) }
        if (peers.isEmpty()) item(key = "empty") {
            Column(
                Modifier.padding(horizontal = 24.dp, vertical = 8.dp).animateItem(),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    if (running) "No one in range yet" else "Not looking right now",
                    style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    if (running) "Others need Beacon open with Bluetooth on. Expect 10 to 50 metres per phone, less through walls."
                    else "Turn Beacon back on to see who is around.",
                    style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(peers, key = { it.id }) { peer ->
            SoftCard(Modifier.fillMaxWidth().animateItem()) {
                Row(
                    Modifier.fillMaxWidth().clickable(onClickLabel = "Open private chat") { onOpenChat(peer.id) }.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Avatar(peer.id, peer.name, 44.dp)
                    Column(Modifier.weight(1f)) {
                        Text(peer.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            distanceLabel(peer.relays), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text("Message", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** Ring sizes as a share of the map; the first leaves room around your own avatar. */
private val RINGS = listOf(0.46f, 0.73f, 1f)

/** Rings are hops, not metres: inner ring is direct range, further out goes through other phones. */
@Composable
private fun ReachMap(selfId: Long, selfName: String, peers: List<Peer>, running: Boolean) {
    val ring = MaterialTheme.colorScheme.outlineVariant
    val pulse = MaterialTheme.colorScheme.primary
    BoxWithConstraints(
        Modifier.widthIn(max = 380.dp).fillMaxWidth().aspectRatio(1.08f), contentAlignment = Alignment.Center,
    ) {
        val radius = minOf(maxWidth, maxHeight) / 2 - 24.dp
        if (running) {
            val progress by rememberInfiniteTransition(label = "pulse").animateFloat(
                0f, 1f, infiniteRepeatable(tween(3600, easing = LinearEasing)), label = "pulse",
            )
            Canvas(Modifier.fillMaxSize()) {
                for (offset in listOf(0f, 0.5f)) {
                    val at = (progress + offset) % 1f
                    drawCircle(pulse.copy(alpha = 0.13f * (1 - at)), radius.toPx() * (0.2f + 0.8f * at))
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            for (share in RINGS) drawCircle(ring, radius.toPx() * share, style = Stroke(1.dp.toPx()))
        }
        Avatar(selfId, selfName, 56.dp)
        peers.take(12).forEachIndexed { index, peer ->
            // Golden-angle spacing keeps people from overlapping.
            val angle = index * 2.39996 - PI / 2
            val distance = radius * RINGS[minOf(peer.relays, RINGS.lastIndex)]
            Box(Modifier.offset(distance * cos(angle).toFloat(), distance * sin(angle).toFloat())) {
                Avatar(peer.id, peer.name, 38.dp)
            }
        }
    }
}
