package app.oramusic

import app.oramusic.offline.OfflineKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineKeysTest {
    private val id = "t_" + "ab".repeat(32)

    @Test fun keysRoundTrip() {
        assertEquals("pl1", OfflineKeys.playlistId(OfflineKeys.playlist("pl1")))
        assertEquals("al1", OfflineKeys.albumId(OfflineKeys.album("al1")))
        assertEquals("Remix1/Extended", OfflineKeys.folderPath(OfflineKeys.folder("Remix1/Extended")))
        assertNull(OfflineKeys.playlistId(OfflineKeys.FAVORITES))
        assertNull(OfflineKeys.folderPath(OfflineKeys.album("x")))
    }

    @Test fun trackIdFromStreamPath() {
        assertEquals(id, OfflineKeys.trackIdFromPath("/api/tracks/$id/stream"))
        assertEquals(id, OfflineKeys.trackIdFromPath("/musik/api/tracks/$id/stream"))
        assertNull(OfflineKeys.trackIdFromPath("/api/tracks/$id/cover"))
        assertNull(OfflineKeys.trackIdFromPath("/api/tracks/t_xyz/stream"))
        assertNull(OfflineKeys.trackIdFromPath(null))
        assertEquals("t:$id", OfflineKeys.cacheKey(id))
    }

    @Test fun trackIdValidation() {
        assertTrue(OfflineKeys.isTrackId(id))
        assertFalse(OfflineKeys.isTrackId("t_123"))
        assertFalse(OfflineKeys.isTrackId("../$id"))
    }

    @Test fun folderContainment() {
        assertTrue(OfflineKeys.isInFolder("Remix1", "Remix1"))
        assertTrue(OfflineKeys.isInFolder("Remix1/Extended", "Remix1/"))
        assertFalse(OfflineKeys.isInFolder("Remix10", "Remix1"))
        assertTrue(OfflineKeys.isInFolder("irgendwas", ""))
    }

    @Test fun neededKeepsOrderWithoutDuplicates() {
        val n = OfflineKeys.needed(listOf(listOf("a", "b"), listOf("b", "c")))
        assertEquals(listOf("a", "b", "c"), n.toList())
    }
}
