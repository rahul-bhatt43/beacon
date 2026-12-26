package app.beacon.mesh.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.Mesh
import app.beacon.mesh.MeshStatus
import app.beacon.mesh.BeaconApp
import app.beacon.mesh.data.Contact
import app.beacon.mesh.net.Alert
import app.beacon.mesh.net.Peer

/** Where a notification can take you. */
sealed interface Destination {
    data object Sos : Destination
    data object Answer : Destination
    data class Chat(val peerId: Long) : Destination
}

private enum class Tab(val label: String, val title: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    CHAT("Chats", "Chats", Icons.Outlined.ChatBubbleOutline, Icons.Rounded.ChatBubble),
    SOS("SOS", "Emergency", Icons.Rounded.Sos, Icons.Rounded.Sos),
    NEARBY("Nearby", "Nearby", Icons.Rounded.Sensors, Icons.Rounded.Sensors),
    YOU("You", "You", Icons.Outlined.PersonOutline, Icons.Rounded.Person),
}

/** Header, status and navigation stay put; only the middle changes between tabs. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppShell(
    mesh: Mesh, destination: Destination?, onArrived: () -> Unit, onFix: (MeshStatus) -> Unit, onAllowLocation: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(Tab.CHAT) }
    var openChat by rememberSaveable { mutableStateOf<Long?>(null) }
    var showSafety by rememberSaveable { mutableStateOf(false) }
    val openConversation = { id: Long -> tab = Tab.CHAT; openChat = id }
    val call by mesh.calls.call.collectAsStateWithLifecycle()
    val wifiPeers by mesh.wifiPeers.collectAsStateWithLifecycle()
    var callHelp by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val withMicrophone = rememberMicrophoneGate()
    val answer = { withMicrophone { mesh.calls.answer() } }
    LaunchedEffect(destination) {
        when (destination) {
            null -> return@LaunchedEffect
            Destination.Sos -> tab = Tab.SOS
            Destination.Answer -> answer()
            is Destination.Chat -> openConversation(destination.peerId)
        }
        onArrived()
    }
    val contacts by mesh.contacts.collectAsStateWithLifecycle()
    val publicUnread by mesh.publicUnread.collectAsStateWithLifecycle()
    val unread = publicUnread + contacts.values.sumOf { it.unread }
    val chat = openChat.takeIf { tab == Tab.CHAT }
    BackHandler(chat != null) { openChat = null }
    ViewingEffect(mesh, chat)
    val alerts by mesh.alerts.collectAsStateWithLifecycle()
    val mySos by mesh.mySos.collectAsStateWithLifecycle()
    val urgent = alerts.filter { it.urgent }
    val sosBadge = urgent.isNotEmpty() || mySos?.urgent == true
    val pages = rememberSaveableStateHolder()
    val status by mesh.status.collectAsStateWithLifecycle()
    val peers by mesh.peers.collectAsStateWithLifecycle()

    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val wide = maxWidth >= 600.dp
        Row(Modifier.fillMaxSize()) {
            if (wide) Rail(tab, sosBadge, unread) { if (it == tab) openChat = null; tab = it }
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            // With the side rail there is no bottom bar to keep clear of the gesture area.
                            if (wide) WindowInsetsSides.End + WindowInsetsSides.Bottom else WindowInsetsSides.End
                        )
                    )
                    .imePadding()
            ) {
                val contact = chat?.let(contacts::get)
                val peer = peers.firstOrNull { it.id == chat }
                val chatName = contact?.name ?: peer?.name ?: "Private chat"
                if (chat == null || chat == Mesh.PUBLIC_CHAT) {
                    val inPublic = chat != null
                    Header(if (inPublic) "Everyone nearby" else tab.title, status, peers.size, if (inPublic) ({ openChat = null }) else null)
                } else {
                    ChatHeader(
                        chat, chatName, contact?.verified == true, when {
                            chat in wifiPeers -> "On the same Wi-Fi"
                            else -> peer?.let { distanceLabel(it.relays) } ?: "Out of range"
                        },
                        canCall = chat in wifiPeers,
                        onCall = {
                            if (chat in wifiPeers) withMicrophone { mesh.calls.start(chat, chatName) } else callHelp = true
                        },
                        onBack = { openChat = null }, onSafety = { showSafety = true },
                    )
                    if (callHelp) CallNeedsWifiDialog(
                        chatName, { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }, { callHelp = false },
                    )
                    if (showSafety) SafetySheet(
                        mesh, chat, chatName, contact?.verified == true, onClose = { showSafety = false },
                        onDelete = { showSafety = false; openChat = null; mesh.deleteChat(chat) },
                    )
                }
                ProblemBanner(status, onFix)
                if (tab != Tab.SOS) SosBanner(urgent, mySos?.urgent == true) { tab = Tab.SOS }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    AnimatedContent(
                        tab to chat,
                        transitionSpec = {
                            (fadeIn(tween(200, 60)) + scaleIn(tween(240, 60), 0.985f)) togetherWith fadeOut(tween(80))
                        },
                        label = "tab",
                    ) { (current, conversation) ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                            Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                                pages.SaveableStateProvider("${current.name}-$conversation") {
                                    when (current) {
                                        Tab.CHAT -> when (conversation) {
                                            null -> ChatsScreen(mesh, openConversation) { tab = Tab.NEARBY }
                                            Mesh.PUBLIC_CHAT -> PublicChat(mesh)
                                            else -> PrivateChat(mesh, conversation, nameOf(conversation, contacts, peers))
                                        }
                                        Tab.SOS -> SosScreen(mesh, onAllowLocation) { onFix(MeshStatus.LOCATION_OFF) }
                                        Tab.NEARBY -> NearbyScreen(mesh, openConversation)
                                        Tab.YOU -> YouScreen(mesh)
                                    }
                                }
                            }
                        }
                    }
                }
                if (!wide && !WindowInsets.isImeVisible) BottomBar(tab, sosBadge, unread) { if (it == tab) openChat = null; tab = it }
            }
        }
        call?.let { CallScreen(it, mesh.calls, onAnswer = answer) }
    }
}

@Composable
private fun Header(title: String, status: MeshStatus, peerCount: Int, onBack: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().statusBarsPadding().padding(start = if (onBack == null) 20.dp else 4.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(if (onBack == null) 12.dp else 4.dp),
) {
    if (onBack != null) BackButton(onBack)
    Text(
        title, Modifier.weight(1f).semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = if (onBack == null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground,
    )
    val live = status == MeshStatus.RUNNING && peerCount > 0
    val dot by animateColorAsState(
        if (live) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, label = "dot",
    )
    Surface(
        shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 1.dp,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            val label = when {
                status != MeshStatus.RUNNING -> "Off"
                peerCount == 0 -> "Searching"
                else -> "$peerCount in reach"
            }
            AnimatedContent(label, label = "status") {
                Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun BackButton(onBack: () -> Unit) =
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }

@Composable
private fun ChatHeader(
    id: Long, name: String, verified: Boolean, reach: String, canCall: Boolean, onCall: () -> Unit, onBack: () -> Unit, onSafety: () -> Unit,
) = Row(
    Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    BackButton(onBack)
    Avatar(id, name, 40.dp)
    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
        Text(
            name, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            if (verified) "Verified. $reach" else reach, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    IconButton(onClick = onCall) {
        Icon(
            Icons.Rounded.Call, if (canCall) "Call" else "Call, needs Wi-Fi",
            tint = if (canCall) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    IconButton(onClick = onSafety) {
        Icon(
            if (verified) Icons.Rounded.VerifiedUser else Icons.Outlined.Shield, "Safety code",
            tint = if (verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun nameOf(id: Long, contacts: Map<Long, Contact>, peers: List<Peer>) =
    contacts[id]?.name ?: peers.firstOrNull { it.id == id }?.name ?: "this person"

/** Marks the open chat as read and holds back its notifications, but only while really on screen. */
@Composable
private fun ViewingEffect(mesh: Mesh, chat: Long?) {
    val app = LocalContext.current.applicationContext as BeaconApp
    LifecycleStartEffect(chat) {
        mesh.setViewing(chat)
        if (chat != null) app.clearDirectNotification(chat)
        onStopOrDispose { mesh.setViewing(null) }
    }
}

@Composable
private fun ProblemBanner(status: MeshStatus, onFix: (MeshStatus) -> Unit) {
    val problem = when (status) {
        MeshStatus.RUNNING -> null
        MeshStatus.PAUSED -> "Beacon is paused. You can't send or receive." to "Resume"
        MeshStatus.NEEDS_PERMISSION -> "Beacon needs permission to find nearby phones." to "Allow"
        MeshStatus.BLUETOOTH_OFF -> "Bluetooth is off." to "Turn on"
        MeshStatus.LOCATION_OFF -> "This Android version needs Location on to find nearby phones." to "Settings"
    }
    AnimatedVisibility(
        problem != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut(),
    ) {
        val (text, action) = problem ?: return@AnimatedVisibility
        Surface(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
            shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                TextButton(onClick = { onFix(status) }) { Text(action, style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

/** Stays in view on every tab for as long as someone needs help. */
@Composable
private fun SosBanner(urgent: List<Alert>, mine: Boolean, onOpen: () -> Unit) {
    val text = when {
        urgent.size == 1 -> urgent.first().headline()
        urgent.size > 1 -> "${urgent.size} people nearby need help"
        mine -> "Your SOS is on"
        else -> return
    }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
    ) {
        Row(
            Modifier.clickable(onClick = onOpen).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text("View", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun TabIcon(tab: Tab, selected: Boolean, sosBadge: Boolean, unread: Int) = BadgedBox(
    badge = {
        if (tab == Tab.SOS && sosBadge) Badge()
        if (tab == Tab.CHAT && unread > 0) Badge(
            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary,
        ) { Text(if (unread > 99) "99+" else "$unread") }
    },
) { Icon(if (selected) tab.selectedIcon else tab.icon, null) }

@Composable
private fun BottomBar(selected: Tab, sosBadge: Boolean, unread: Int, onSelect: (Tab) -> Unit) = Surface(
    color = MaterialTheme.colorScheme.surfaceContainer, shadowElevation = 6.dp,
) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 0.dp) {
        Tab.entries.forEach { tab ->
            NavigationBarItem(
                selected = tab == selected, onClick = { onSelect(tab) },
                icon = { TabIcon(tab, tab == selected, sosBadge, unread) },
                label = { Text(tab.label) },
            )
        }
    }
}

@Composable
private fun Rail(selected: Tab, sosBadge: Boolean, unread: Int, onSelect: (Tab) -> Unit) = NavigationRail(
    containerColor = MaterialTheme.colorScheme.surfaceContainer,
) {
    Spacer(Modifier.weight(1f))
    Tab.entries.forEach { tab ->
        NavigationRailItem(
            selected = tab == selected, onClick = { onSelect(tab) },
            icon = { TabIcon(tab, tab == selected, sosBadge, unread) },
            label = { Text(tab.label) },
        )
    }
    Spacer(Modifier.weight(1f))
}
