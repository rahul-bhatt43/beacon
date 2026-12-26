package app.beacon.mesh.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.beacon.mesh.R

@Composable
fun WelcomeScreen(onDone: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val finish = { if (name.isNotBlank()) onDone(name) }
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 460.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The artwork has wide margins, so pull it back in line with the text.
            Icon(
                painterResource(R.drawable.ic_splash), null, Modifier.offset(x = (-28).dp).size(120.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                "Talk to people nearby, even with no signal", Modifier.semantics { heading() },
                style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                "Beacon sends messages from phone to phone over Bluetooth. No internet, SIM or account needed.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            NameField(name, { name = it }, finish)
            PressButton("Continue", finish, Modifier.fillMaxWidth(), enabled = name.isNotBlank())
            Text(
                "Android will ask to let Beacon find nearby devices and show notifications.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
