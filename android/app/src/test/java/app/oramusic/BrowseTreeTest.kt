package app.oramusic

import app.oramusic.data.Track
import app.oramusic.playback.BrowseIds
import app.oramusic.playback.QueueLogic
import app.oramusic.ui.formatMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseTreeTest {
    @Test fun onlyPlainAlbumIdsAreAccepted() {
        assertTrue(BrowseIds.isAlbum("a_" + "0f".repeat(32)))
        assertTrue(BrowseIds.isAlbum("a_1"))
        listOf("", "a_", "albums", "a_1/../../tracks", "a_1?x=1", "a_1#x", "a_ 1", "a_" + "0".repeat(500))
            .forEach { assertFalse(it, BrowseIds.isAlbum(it)) }
    }

    @Test fun pagesNeverFailOnOddRequests() {
        val items = (1..5).toList()
        assertEquals(listOf(1, 2), QueueLogic.pageOf(items, 0, 2))
        assertEquals(listOf(5), QueueLogic.pageOf(items, 2, 2))
        assertEquals(emptyList<Int>(), QueueLogic.pageOf(items, 3, 2))
        assertEquals(items, QueueLogic.pageOf(items, 0, Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), QueueLogic.pageOf(items, Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(emptyList<Int>(), QueueLogic.pageOf(items, -1, 2))
        assertEquals(emptyList<Int>(), QueueLogic.pageOf(items, 0, -1))
        assertEquals(emptyList<Int>(), QueueLogic.pageOf(items, 0, 0))
    }

    @Test fun overlongArtistHintIsShortened() {
        val a = Track(id = "t_1", title = "x", artist = "y".repeat(200))
        val b = Track(id = "t_2", title = "x", artist = "z")
        assertEquals(listOf(a, b), QueueLogic.preferArtist(listOf(b, a), "y".repeat(100_000)))
    }

    @Test fun longTracksShowHours() {
        assertEquals("0:00", formatMs(-5))
        assertEquals("3:07", formatMs(187_000))
        assertEquals("59:59", formatMs(3_599_000))
        assertEquals("1:00:00", formatMs(3_600_000))
        assertEquals("1:15:09", formatMs(4_509_000))
    }
}
