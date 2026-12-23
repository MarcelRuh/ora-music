package app.oramusic

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.oramusic.ui.OraColors
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    private fun checkText(role: String, foreground: Color, background: Color) {
        val fg = foreground.luminance()
        val bg = background.luminance()
        val contrast = (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
        assertTrue("$role contrast $contrast is below 4.5", contrast >= 4.5f)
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
        }
    }
}
