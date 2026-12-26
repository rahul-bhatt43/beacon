package app.beacon.mesh.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// A signal-orange accent on quiet, slightly green greys. Orange is kept for "live" things only.
private val Light = lightColorScheme(
    primary = Color(0xFFD4420C), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE4D9), onPrimaryContainer = Color(0xFF6B1F02),
    secondaryContainer = Color(0xFFFFE4D9), onSecondaryContainer = Color(0xFF6B1F02),
    background = Color(0xFFF5F6F4), onBackground = Color(0xFF151A1A),
    surface = Color(0xFFF5F6F4), onSurface = Color(0xFF151A1A),
    surfaceVariant = Color(0xFFE8EBE8), onSurfaceVariant = Color(0xFF59625F),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFECEFEC),
    surfaceContainerHighest = Color(0xFFE3E7E3),
    outline = Color(0xFF87908D), outlineVariant = Color(0xFFDCE1DD),
    error = Color(0xFFB3141E), onError = Color.White,
    errorContainer = Color(0xFFFBDADA), onErrorContainer = Color(0xFF5C0A10),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFF7F4D), onPrimary = Color(0xFF2C0B00),
    primaryContainer = Color(0xFF4A1D0B), onPrimaryContainer = Color(0xFFFFD9CA),
    secondaryContainer = Color(0xFF4A1D0B), onSecondaryContainer = Color(0xFFFFD9CA),
    background = Color(0xFF0F1213), onBackground = Color(0xFFECEFED),
    surface = Color(0xFF0F1213), onSurface = Color(0xFFECEFED),
    surfaceVariant = Color(0xFF252B2B), onSurfaceVariant = Color(0xFFA3ADA9),
    surfaceContainerLowest = Color(0xFF14181A), surfaceContainerLow = Color(0xFF181D1E),
    surfaceContainer = Color(0xFF1B2021), surfaceContainerHigh = Color(0xFF242A2B),
    surfaceContainerHighest = Color(0xFF2D3435),
    outline = Color(0xFF7A8481), outlineVariant = Color(0xFF2B3232),
    error = Color(0xFFFF6B6E), onError = Color(0xFF330004),
    errorContainer = Color(0xFF551318), onErrorContainer = Color(0xFFFFDAD9),
)

// The phone's own typeface, so text matches the rest of the system.
private val Type = Typography(
    displaySmall = TextStyle(fontSize = 36.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

private val Rounded = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
)

@Composable
fun BeaconTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Dark else Light,
    typography = Type,
    shapes = Rounded,
    content = content,
)

/** Each person keeps the same colour everywhere, derived from their id. */
@Composable
fun personColors(id: Long): Pair<Color, Color> {
    val hues = floatArrayOf(168f, 205f, 48f, 335f, 95f, 228f, 188f, 28f)
    val hue = hues[((id xor (id ushr 32)) and 0x7).toInt()]
    return if (isSystemInDarkTheme()) {
        Color.hsl(hue, 0.30f, 0.24f) to Color.hsl(hue, 0.55f, 0.80f)
    } else {
        Color.hsl(hue, 0.45f, 0.88f) to Color.hsl(hue, 0.65f, 0.23f)
    }
}
