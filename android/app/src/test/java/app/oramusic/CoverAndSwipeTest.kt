package app.oramusic

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.oramusic.ui.CoverColors
import app.oramusic.ui.Swipes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverAndSwipeTest {
    private val texts = listOf(Color(0xFFF6F6FC), Color(0xFFB1B6CA), Color(0xFFFF659E), Color(0xFFFF9A7A), Color(0xFF63D9EA))
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test fun greyTransparentAndEmptyCoversHaveNoColour() {
        assertNull(CoverColors.pick(IntArray(100) { 0xFF808080.toInt() }))
        assertNull(CoverColors.pick(IntArray(100) { 0x10FF0000 }))
        assertNull(CoverColors.pick(IntArray(0)))
    }

    @Test fun strongestHueWins() {
        val c = CoverColors.pick(IntArray(100) { if (it < 30) 0xFF1040E0.toInt() else if (it < 40) 0xFFE01010.toInt() else 0xFFEEEEEE.toInt() })
        assertNotNull(c)
        assertTrue(c!!.blue > c.red && c.blue > c.green)
    }

    @Test fun everyBackgroundKeepsTextReadable() {
        val steps = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        for (r in steps) for (g in steps) for (b in steps) {
            val back = CoverColors.behind(Color(r, g, b), texts)
            texts.forEach { assertTrue("$r $g $b", contrast(it, back) >= 4.5f) }
        }
    }

    @Test fun darkColoursStayAsTheyAre() {
        val dark = Color(0.05f, 0.02f, 0.1f)
        assertEquals(dark, CoverColors.behind(dark, texts))
    }

    @Test fun swipeNeedsDistanceOrSpeed() {
        assertFalse(Swipes.passed(20f, 0f, 100f, 500f))
        assertTrue(Swipes.passed(40f, 0f, 100f, 500f))
        assertTrue(Swipes.passed(-10f, -900f, 100f, 500f))
        assertFalse("Schwung zurück bricht ab", Swipes.passed(60f, -900f, 100f, 500f))
        assertFalse(Swipes.passed(0f, 900f, 100f, 500f))
    }

    @Test fun playerFollowsSwingThenPosition() {
        assertTrue(Swipes.opens(0.1f, -900f, 500f))
        assertFalse(Swipes.opens(0.9f, 900f, 500f))
        assertTrue(Swipes.opens(0.6f, 0f, 500f))
        assertFalse(Swipes.opens(0.4f, 100f, 500f))
    }
}
