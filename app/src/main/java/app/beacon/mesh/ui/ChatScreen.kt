package app.beacon.mesh.ui

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.Mesh
import app.beacon.mesh.data.Delivery
import app.beacon.mesh.net.Packet
import app.beacon.mesh.voice.VoiceNote
import app.beacon.mesh.voice.VoicePlayer
import app.beacon.mesh.voice.VoiceRecorder
import java.io.File

private const val GROUP_GAP_MS = 5 * 60_000L

@Composable
fun PublicChat(mesh: Mesh) {
    val messages by mesh.messages.collectAsStateWithLifecycle()
    val bubbles = remember(messages) {
        messages.map {
            val hops = if (it.relays == 1) "1 phone" else "${it.relays} phones"
            Bubble(
                it.id, it.sender, it.name, it.text, it.time, it.mine, pending = it.mine && !it.handedOver,
                detail = if (it.mine) "sent" else if (it.relays > 0) "passed on by $hops" else null,
            )
        }
    }
    Conversation(
        bubbles, "No messages yet", "Say something now and it will reach people as soon as they come into range.",
        "Waiting for someone in range", "Message everyone nearby", mesh::send,
    )
}

@Composable
fun PrivateChat(mesh: Mesh, peerId: Long, name: String) {
    val directs by mesh.directs.collectAsStateWithLifecycle()
    val bubbles = remember(directs, peerId, name) {
        directs.filter { it.peer == peerId }.map {
            Bubble(
                it.id, if (it.mine) mesh.selfId else peerId, name, it.text, it.time, it.mine,
                pending = it.mine && it.delivery == Delivery.WAITING,
                detail = if (!it.mine) null else if (it.delivery == Delivery.DELIVERED) "delivered" else "on its way",
                voiceMs = it.voiceMs,
            )
        }
    }
    Conversation(
        bubbles, "Private chat with $name",
        "Only the two of you can read this. If $name is out of range, other phones carry it for you.",
        "Waiting for a phone in range", "Message $name", { mesh.sendDirect(peerId, it) },
        onVoice = { mesh.sendVoice(peerId, it) }, voiceFile = mesh::voiceFile,
    )
}

private data class Bubble(
    val id: Long, val sender: Long, val name: String, val text: String, val time: Long, val mine: Boolean,
    val pending: Boolean, val detail: String?, val voiceMs: Int = 0,
)

@Composable
private fun Conversation(
    bubbles: List<Bubble>, emptyTitle: String, emptyText: String, waiting: String, hint: String, onSend: (String) -> Unit,
    onVoice: ((VoiceNote) -> Unit)? = null, voiceFile: (Long) -> File? = { null },
) = Column(Modifier.fillMaxSize()) {
    if (bubbles.isEmpty()) EmptyChat(emptyTitle, emptyText, Modifier.weight(1f))
    else MessageList(bubbles, waiting, voiceFile, Modifier.weight(1f))
    Composer(hint, onSend, onVoice)
}

@Composable
private fun EmptyChat(title: String, text: String, modifier: Modifier) = Column(
    modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 40.dp, vertical = 24.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    horizontalAlignment = Alignment.CenterHorizontally,
) {
    Text(
        title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onBackground,
    )
    Text(
        text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun MessageList(messages: List<Bubble>, waiting: String, voiceFile: (Long) -> File?, modifier: Modifier) {
    val state = rememberLazyListState()
    val newestFirst = remember(messages) { messages.asReversed() }
    val newest = newestFirst.first()

    // Follow new messages, but leave someone alone while they read back.
    LaunchedEffect(newest.id) {
        if (newest.mine || state.firstVisibleItemIndex <= 2) state.animateScrollToItem(0)
    }
    LazyColumn(
        modifier.fillMaxWidth(), state = state, reverseLayout = true,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        itemsIndexed(newestFirst, key = { _, it -> it.id }) { index, message ->
            val above = newestFirst.getOrNull(index + 1)
            val below = newestFirst.getOrNull(index - 1)
            MessageRow(
                message, waiting, voiceFile, startsGroup = !message.follows(above), endsGroup = below?.follows(message) != true,
                modifier = Modifier.animateItem(),
            )
        }
    }
}

private fun Bubble.follows(above: Bubble?) =
    above != null && above.sender == sender && time - above.time < GROUP_GAP_MS

@Composable
private fun MessageRow(
    message: Bubble, waiting: String, voiceFile: (Long) -> File?, startsGroup: Boolean, endsGroup: Boolean, modifier: Modifier,
) {
    val mine = message.mine
    Row(
        modifier.fillMaxWidth().padding(top = if (startsGroup) 14.dp else 3.dp),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        if (!mine) {
            if (startsGroup) Avatar(message.sender, message.name, 34.dp) else Spacer(Modifier.width(34.dp))
            Spacer(Modifier.width(8.dp))
        }
        Column(
            Modifier.weight(1f, fill = false).padding(start = if (mine) 52.dp else 0.dp, end = if (mine) 0.dp else 40.dp),
            horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
        ) {
            if (!mine && startsGroup) {
                Text(
                    message.name, Modifier.padding(start = 4.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val shape = if (mine) {
                RoundedCornerShape(20.dp, if (startsGroup) 20.dp else 7.dp, if (endsGroup) 20.dp else 7.dp, 20.dp)
            } else {
                RoundedCornerShape(if (startsGroup) 20.dp else 7.dp, 20.dp, 20.dp, if (endsGroup) 20.dp else 7.dp)
            }
            Surface(
                shape = shape, shadowElevation = if (mine) 0.dp else 1.dp,
                color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,
            ) {
                if (message.voiceMs > 0) VoiceBubble(message.id, message.voiceMs, voiceFile) else SelectionContainer {
                    Text(
                        message.text, Modifier.widthIn(max = 460.dp).padding(horizontal = 14.dp, vertical = 9.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            if (endsGroup || message.pending) Caption(message, waiting)
        }
    }
}

@Composable
private fun Caption(message: Bubble, waiting: String) {
    val context = LocalContext.current
    val time = remember(message.time) {
        val day = if (DateUtils.isToday(message.time)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
        DateUtils.formatDateTime(context, message.time, DateUtils.FORMAT_SHOW_TIME or day)
    }
    val detail = if (message.pending) waiting else listOfNotNull(time, message.detail).joinToString()
    AnimatedContent(detail, label = "delivery") {
        Text(
            it, Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Composer(hint: String, onSend: (String) -> Unit, onVoice: ((VoiceNote) -> Unit)?) {
    val context = LocalContext.current
    val recorder = remember { VoiceRecorder(context.applicationContext) }
    var recording by remember { mutableStateOf(false) }
    val withMicrophone = rememberMicrophoneGate()
    // Leaving the chat or the app stops the microphone at once.
    LifecycleStartEffect(Unit) { onStopOrDispose { recorder.cancel(); recording = false } }
    if (recording && onVoice != null) {
        return RecordingBar(
            onDiscard = { recorder.cancel(); recording = false },
            onSend = { recording = false; recorder.finish()?.let(onVoice) },
        )
    }
    var draft by rememberSaveable { mutableStateOf("") }
    val haptics = LocalHapticFeedback.current
    val ready = draft.isNotBlank()
    val scale by animateFloatAsState(if (ready) 1f else 0.88f, label = "send")

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            Modifier.weight(1f), shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 2.dp,
        ) {
            BasicTextField(
                value = draft, onValueChange = { draft = it.take(Packet.MAX_TEXT_CHARS) },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                maxLines = 5, modifier = Modifier.fillMaxWidth(),
                decorationBox = { field ->
                    Box(
                        Modifier.heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 14.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (draft.isEmpty()) {
                            Text(
                                hint, style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        field()
                    }
                },
            )
        }
        if (!ready && onVoice != null) IconButton(
            onClick = {
                withMicrophone {
                    VoicePlayer.stop()
                    recording = recorder.start()
                    if (!recording) Toast.makeText(context, "The microphone is in use", Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.size(52.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) { Icon(Icons.Rounded.Mic, "Record voice message") } else IconButton(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSend(draft)
                draft = ""
            },
            enabled = ready,
            modifier = Modifier.size(52.dp).graphicsLayer { scaleX = scale; scaleY = scale },
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                disabledContentColor = MaterialTheme.colorScheme.outline,
            ),
        ) { Icon(Icons.Rounded.ArrowUpward, "Send") }
    }
}
