package app.oramusic.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Gemeinsame Farben mit der Web-Oberflaeche. Auf den hellen Akzenten steht immer sehr dunkle Schrift. */
object Ora {
    val Bg = Color(0xFF0C0D13)
    val Card = Color(0xFF151721)
    val Muted = Color(0xFF202330)
    val MutedFg = Color(0xFFB1B6CA)
    val Border = Color(0xFF2C3042)
    val Pink = Color(0xFFFF659E)
    val Purple = Color(0xFFB599FF)
    val Blue = Color(0xFF63D9EA)
    val Ok = Color(0xFF5FE0B0)
    val Warn = Color(0xFFFFD66B)
    val Error = Color(0xFFFF9A7A)
    val Text = Color(0xFFF6F6FC)

    /** Schrift und Symbole auf Pink, Lila und Blau. */
    val OnAccent = Color(0xFF16070E)

    val Gradient = Brush.linearGradient(listOf(Pink, Purple))
    val Gradient3 = Brush.linearGradient(listOf(Pink, Purple, Blue))
}

internal val OraColors = darkColorScheme(
    primary = Ora.Pink,
    onPrimary = Ora.OnAccent,
    primaryContainer = Color(0xFF3A1A29),
    onPrimaryContainer = Color(0xFFFFDCE7),
    secondary = Ora.Purple,
    onSecondary = Color(0xFF140C24),
    secondaryContainer = Color(0xFF332A4D),
    onSecondaryContainer = Color(0xFFEAE1FF),
    tertiary = Ora.Blue,
    onTertiary = Color(0xFF04171B),
    tertiaryContainer = Color(0xFF12353C),
    onTertiaryContainer = Color(0xFFC9F4FB),
    background = Ora.Bg,
    onBackground = Ora.Text,
    surface = Ora.Bg,
    onSurface = Ora.Text,
    surfaceVariant = Ora.Muted,
    onSurfaceVariant = Ora.MutedFg,
    surfaceContainerLowest = Ora.Bg,
    surfaceContainerLow = Ora.Card,
    surfaceContainer = Ora.Card,
    surfaceContainerHigh = Ora.Muted,
    surfaceContainerHighest = Color(0xFF2A2E3E),
    outline = Color(0xFF8388A0),
    outlineVariant = Ora.Border,
    error = Ora.Error,
    onError = Color(0xFF240A02),
    errorContainer = Color(0xFF43211A),
    onErrorContainer = Color(0xFFFFDDD3),
)

private val OraShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Kraeftige Ueberschriften, ruhiger Fliesstext: die Groessen bleiben sp und wachsen mit der Systemschrift. */
private val OraTypography = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun OraTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = OraColors, shapes = OraShapes, typography = OraTypography, content = content)
}
