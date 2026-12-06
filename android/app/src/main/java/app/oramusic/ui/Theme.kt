package app.oramusic.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Ora-Design (wie proxora): dunkler Grund, Neon-Pink, Violett, Blau. */
object Ora {
    val Bg = Color(0xFF0A0A0F)
    val Card = Color(0xFF0D0D15)
    val Muted = Color(0xFF141422)
    val MutedFg = Color(0xFF8888AA)
    val Border = Color(0x2E8338EC)
    val Pink = Color(0xFFFF006E)
    val Purple = Color(0xFF8338EC)
    val Blue = Color(0xFF00B4D8)
    val Ok = Color(0xFF06D6A0)
    val Warn = Color(0xFFFFD60A)
    val Error = Color(0xFFFF5400)
    val Text = Color(0xFFEDEDF5)

    val Gradient = Brush.horizontalGradient(listOf(Pink, Purple))
    val Gradient3 = Brush.horizontalGradient(listOf(Pink, Purple, Blue))
}

private val OraColors = darkColorScheme(
    primary = Ora.Pink,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF3A0B26),
    onPrimaryContainer = Color(0xFFFFD9E6),
    secondary = Ora.Purple,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF24133F),
    onSecondaryContainer = Color(0xFFE6DAFF),
    tertiary = Ora.Blue,
    onTertiary = Color(0xFF00141A),
    background = Ora.Bg,
    onBackground = Ora.Text,
    surface = Ora.Bg,
    onSurface = Ora.Text,
    surfaceVariant = Ora.Muted,
    onSurfaceVariant = Ora.MutedFg,
    surfaceContainer = Ora.Card,
    surfaceContainerLow = Ora.Card,
    surfaceContainerHigh = Ora.Muted,
    surfaceContainerHighest = Color(0xFF1B1B2E),
    outline = Color(0x598338EC),
    outlineVariant = Ora.Border,
    error = Ora.Error,
    onError = Color.White,
)

private val OraShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(4.dp),
    medium = RoundedCornerShape(6.dp),
    large = RoundedCornerShape(8.dp),
    extraLarge = RoundedCornerShape(12.dp),
)

@Composable
fun OraTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = OraColors, shapes = OraShapes, typography = Typography(), content = content)
}
