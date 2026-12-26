package app.beacon.mesh.ui

import android.content.pm.PackageManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.beacon.mesh.BuildConfig
import app.beacon.mesh.Mesh
import app.beacon.mesh.net.Packet

@Composable
fun YouScreen(mesh: Mesh) {
    val name by mesh.name.collectAsStateWithLifecycle()
    val enabled by mesh.enabled.collectAsStateWithLifecycle()
    val relayed by mesh.relayed.collectAsStateWithLifecycle()
    val wifiPeers by mesh.wifiPeers.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val aware = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) }
    val mySos by mesh.mySos.collectAsStateWithLifecycle()
    val sosOn = mySos?.urgent == true
    var draft by rememberSaveable(name) { mutableStateOf(name) }
    val focus = LocalFocusManager.current
    val changed = draft.isNotBlank() && draft.trim() != name
    val save = {
        if (changed) mesh.setName(draft)
        focus.clearFocus()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SoftCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Avatar(mesh.selfId, name, 56.dp)
                    Column {
                        Text(name, style = MaterialTheme.typography.titleLarge)
                        Text(
                            "This is how others see you", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                NameField(draft, { draft = it }, save)
                AnimatedVisibility(changed) { PressButton("Save name", save, Modifier.fillMaxWidth()) }
            }
        }

        SoftCard(Modifier.fillMaxWidth()) {
            Row(
                Modifier.toggleable(enabled, enabled = !sosOn, role = Role.Switch, onValueChange = mesh::setEnabled).padding(18.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Stay reachable", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (sosOn) "Can't be turned off while your SOS is on."
                        else "Keeps running in the background and passes on messages for others. Uses some battery.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = enabled, onCheckedChange = null, enabled = !sosOn)
            }
        }

        SoftCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Wi-Fi", style = MaterialTheme.typography.titleMedium)
                val people = if (wifiPeers.size == 1) "1 phone" else "${wifiPeers.size} phones"
                Text(
                    if (wifiPeers.isEmpty()) "Not linked to any phone. Share a Wi-Fi network or hotspot to make calls."
                    else "Linked to $people. You can call them from a private chat.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    if (aware) "This phone supports Wi-Fi Aware." else "This phone doesn't support Wi-Fi Aware.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SoftCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("What others can see", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Everyone nearby and SOS, including its location, can be read by anyone in reach. Private chats " +
                        "can only be read by the two of you, but phones that pass them on can tell who is " +
                        "writing to whom.\n\nPeople choose their own names. To be sure who someone is, compare " +
                        "safety codes from the shield in your private chat.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Text(
            "Passed on $relayed ${if (relayed == 1) "item" else "items"} for others since starting\n" +
                "Beacon ${BuildConfig.VERSION_NAME}",
            Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun NameField(value: String, onChange: (String) -> Unit, onDone: () -> Unit) = OutlinedTextField(
    value = value, onValueChange = { onChange(it.take(Packet.MAX_NAME_CHARS)) },
    label = { Text("Your name") }, singleLine = true, shape = MaterialTheme.shapes.medium,
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions { onDone() },
    modifier = Modifier.fillMaxWidth(),
)
