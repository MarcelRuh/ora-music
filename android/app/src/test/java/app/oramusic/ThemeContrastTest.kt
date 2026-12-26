package app.oramusic

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.oramusic.ui.Ora
import app.oramusic.ui.OraColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lesbarkeit nach WCAG AA: 4,5:1 fuer Text, 3:1 fuer Symbole und Umrisse von Bedienelementen. */
class ThemeContrastTest {
    private fun check(role: String, foreground: Color, background: Color, min: Float) {
        val fg = foreground.luminance()
        val bg = background.luminance()
        val contrast = (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
        assertTrue("$role contrast $contrast is below $min", contrast >= min)
    }

    private fun checkText(role: String, foreground: Color, background: Color) = check(role, foreground, background, 4.5f)

    /** Dieselben Werte wie in der Web-Oberflaeche. */
    @Test fun sharedPaletteMatchesTheWebPlayer() {
        assertEquals(Color(0xFF0C0D13), Ora.Bg)
        assertEquals(Color(0xFF151721), Ora.Card)
        assertEquals(Color(0xFF202330), Ora.Muted)
        assertEquals(Color(0xFFF6F6FC), Ora.Text)
        assertEquals(Color(0xFFB1B6CA), Ora.MutedFg)
        assertEquals(Color(0xFFFF659E), Ora.Pink)
        assertEquals(Color(0xFFB599FF), Ora.Purple)
        assertEquals(Color(0xFF63D9EA), Ora.Blue)
    }

    @Test fun textOnSolidSurfacesIsLegible() {
        with(OraColors) {
            checkText("primary", onPrimary, primary)
            checkText("error", onError, error)
            checkText("secondary", onSecondary, secondary)
            checkText("tertiary", onTertiary, tertiary)
            checkText("surface", onSurface, surface)
            checkText("surfaceVariant", onSurfaceVariant, surfaceVariant)
            checkText("primaryContainer", onPrimaryContainer, primaryContainer)
            checkText("secondaryContainer", onSecondaryContainer, secondaryContainer)
            checkText("errorContainer", onErrorContainer, errorContainer)
        }
    }

    @Test fun accentsAndHintsAreLegibleOnEverySurface() {
        with(OraColors) {
            val surfaces = mapOf(
                "surface" to surface, "low" to surfaceContainerLow, "container" to surfaceContainer,
                "high" to surfaceContainerHigh, "highest" to surfaceContainerHighest, "primaryContainer" to primaryContainer,
            )
            surfaces.forEach { (name, bg) ->
                checkText("onSurfaceVariant/$name", onSurfaceVariant, bg)
                checkText("primary/$name", primary, bg)
                checkText("error/$name", error, bg)
                check("outline/$name", outline, bg, 3f)
            }
        }
    }
}
