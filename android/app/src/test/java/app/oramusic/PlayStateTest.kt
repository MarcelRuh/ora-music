package app.oramusic

import app.oramusic.ui.NowPlaying
import app.oramusic.ui.PlayState
import app.oramusic.ui.playState
import app.oramusic.ui.progressOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayStateTest {
    @Test fun statesAreTellableApart() {
        assertEquals(PlayState.EMPTY, NowPlaying().playState())
        assertEquals(PlayState.PAUSED, NowPlaying(title = "A").playState())
        assertEquals(PlayState.PLAYING, NowPlaying(title = "A", isPlaying = true).playState())
        // Laden zaehlt vor "laeuft": es ist noch nichts zu hoeren
        assertEquals(PlayState.LOADING, NowPlaying(title = "A", isPlaying = true, isBuffering = true).playState())
        assertEquals(PlayState.entries.size, PlayState.entries.map { it.label }.toSet().size)
    }

    @Test fun loadingCanBePaused() {
        assertTrue(PlayState.PLAYING.canPause)
        assertTrue(PlayState.LOADING.canPause)
        assertFalse(PlayState.PAUSED.canPause)
        assertFalse(PlayState.EMPTY.canPause)
    }

    @Test fun progressStaysInRange() {
        assertEquals(0f, progressOf(5_000, 0), 0f)
        assertEquals(0f, progressOf(-1, 10_000), 0f)
        assertEquals(0.5f, progressOf(5_000, 10_000), 0.001f)
        assertEquals(1f, progressOf(11_000, 10_000), 0f)
    }
}
