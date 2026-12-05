package app.oramusic

import app.oramusic.data.Track
import app.oramusic.playback.BrowseIds
import app.oramusic.playback.QueueLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueLogicTest {
    @Test fun startIndexFindsTrackOrFallsBackToZero() {
        val ids = listOf("t_1", "t_2", "t_3")
        assertEquals(2, QueueLogic.startIndex(ids, "t_3"))
        assertEquals(0, QueueLogic.startIndex(ids, "t_9"))
    }

    @Test fun onlyServerTrackIdsArePlayable() {
        assertTrue(BrowseIds.isValidTrackId("t_" + "a".repeat(64)))
        assertFalse(BrowseIds.isValidTrackId("t_1"))
        assertFalse(BrowseIds.isValidTrackId("https://evil.example/x.mp3"))
        assertFalse(BrowseIds.isValidTrackId("t_" + "a".repeat(64) + "/../x"))
    }

    @Test fun streamPathFallback() {
        assertEquals("/api/tracks/t_1/stream", QueueLogic.streamPath(Track(id = "t_1", title = "A")))
        assertEquals("/x", QueueLogic.streamPath(Track(id = "t_1", title = "A", streamUrl = "/x")))
    }
}
