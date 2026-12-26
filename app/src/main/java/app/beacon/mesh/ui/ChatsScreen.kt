package app.beacon.mesh.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.Mesh

@Composable
fun ChatsScreen(mesh: Mesh, onOpen: (Long) -> Unit, onFindPeople: () -> Unit) {
    val messages by mesh.messages.collectAsStateWithLifecycle()
    val directs by mesh.directs.collectAsStateWithLifecycle()
    val contacts by mesh.contacts.collectAsStateWithLifecycle()
    val publicUnread by mesh.publicUnread.collectAsStateWithLifecycle()
    val latest = remember(directs) { directs.associateBy { it.peer }.values.sortedByDescending { it.time } }

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = Mesh.PUBLIC_CHAT) {
            val last = messages.lastOrNull()
            ChatRow(
                "Everyone nearby", last?.let { "${if (it.mine) "You" else it.name}: ${it.text}" } ?: "Public chat with anyone in reach",
                last?.time, publicUnread, verified = false, onClick = { onOpen(Mesh.PUBLIC_CHAT) },
            ) {
                Box(
                    Modifier.size(48.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Sensors, null, tint = MaterialTheme.colorScheme.onPrimary) }
            }
        }
        items(latest, key = { it.peer }) { last ->
            val contact = contacts[last.peer]
            val name = contact?.name ?: "Someone"
            ChatRow(
                name, if (last.mine) "You: ${last.text}" else last.text, last.time, contact?.unread ?: 0,
                contact?.verified == true, { onOpen(last.peer) }, Modifier.animateItem(),
            ) { Avatar(last.peer, name, 48.dp) }
        }
        if (latest.isEmpty()) item(key = "hint") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "Private chats appear here. Choose someone nearby to start one.", textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onFindPeople) { Text("See who's nearby", style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@Composable
private fun ChatRow(
    title: String, preview: String, time: Long?, unread: Int, verified: Boolean, onClick: () -> Unit,
    modifier: Modifier = Modifier, picture: @Composable () -> Unit,
) = SoftCard(modifier.fillMaxWidth()) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        picture()
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (verified) Icon(
                    Icons.Rounded.VerifiedUser, "Verified", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                preview, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (time != null) {
                val context = LocalContext.current
                val flags = if (DateUtils.isToday(time)) DateUtils.FORMAT_SHOW_TIME
                else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
                Text(
                    DateUtils.formatDateTime(context, time, flags), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (unread > 0) Badge(
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            ) { Text(if (unread > 99) "99+" else "$unread") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafetySheet(
    mesh: Mesh, peerId: Long, name: String, verified: Boolean, onClose: () -> Unit, onDelete: () -> Unit,
) {
    val code = remember(peerId) { mesh.safetyCode(peerId) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Is this really $name?", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Meet in person and open this screen on both phones. If the numbers match, nobody is posing as either " +
                    "of you.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                // Two rows of three groups are easier to read aloud than one long line.
                code?.split(' ')?.chunked(3)?.joinToString("\n") { it.joinToString("  ") } ?: "Not available yet",
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.shapes.medium)
                    .padding(vertical = 18.dp),
                style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center,
            )
            if (verified) {
                Text("You marked $name as verified.", style = MaterialTheme.typography.bodyLarge)
                TextButton({ mesh.setVerified(peerId, false) }, Modifier.fillMaxWidth()) { Text("Remove verification") }
            } else {
                PressButton(
                    "The numbers match", { mesh.setVerified(peerId, true); onClose() }, Modifier.fillMaxWidth(),
                    enabled = code != null,
                )
            }
            TextButton({ if (confirmDelete) onDelete() else confirmDelete = true }, Modifier.fillMaxWidth()) {
                Text(
                    if (confirmDelete) "Tap again to delete it from this phone" else "Delete this chat",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
