package app.beacon.mesh.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Raised card with a soft shadow; in dark mode the lighter surface does the lifting. */
@Composable
fun SoftCard(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) = Surface(
    modifier = modifier,
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    shadowElevation = 1.dp,
) { Box(content = content) }

@Composable
fun Avatar(id: Long, name: String, size: Dp, modifier: Modifier = Modifier) {
    val (background, foreground) = personColors(id)
    Box(
        modifier.size(size).background(background, CircleShape).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        val initial = name.trim().let { if (it.isEmpty()) "?" else String(Character.toChars(it.codePointAt(0))) }
        Text(initial.uppercase(), color = foreground, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Main action button that gives slightly under the finger. */
@Composable
fun PressButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        if (pressed) 0.97f else 1f, spring(stiffness = Spring.StiffnessMediumLow), label = "press",
    )
    Button(
        onClick = onClick, enabled = enabled, interactionSource = interaction, shape = MaterialTheme.shapes.medium,
        modifier = modifier.heightIn(min = 54.dp).graphicsLayer { scaleX = scale; scaleY = scale },
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

fun distanceLabel(relays: Int) = when (relays) {
    0 -> "In direct range"
    1 -> "Through 1 phone"
    else -> "Through $relays phones"
}
