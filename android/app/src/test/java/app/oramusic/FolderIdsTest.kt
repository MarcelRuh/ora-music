package app.oramusic

import app.oramusic.playback.BrowseIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderIdsTest {
    @Test fun rootFolderId() {
        assertEquals("folders", BrowseIds.folderId(""))
        assertEquals("", BrowseIds.folderPath("folders"))
    }

    @Test fun nestedFolderRoundTrip() {
        val id = BrowseIds.folderId("Remix1/Extended")
        assertTrue(BrowseIds.isFolder(id))
        assertEquals("Remix1/Extended", BrowseIds.folderPath(id))
    }

    @Test fun otherIdsAreNoFolders() {
        assertFalse(BrowseIds.isFolder("album:1"))
        assertNull(BrowseIds.folderPath("album:1"))
    }

    @Test fun parentPath() {
        assertEquals("Remix1", BrowseIds.parentPath("Remix1/Extended"))
        assertEquals("", BrowseIds.parentPath("Remix1"))
    }

    @Test fun playlistIds() {
        val id = BrowseIds.playlistNodeId("p_0123456789abcdef")
        assertTrue(BrowseIds.isPlaylist(id))
        assertEquals("p_0123456789abcdef", BrowseIds.playlistId(id))
        assertFalse(BrowseIds.isFolder(id))
        // Nur echte Playlist-IDs des Servers werden akzeptiert
        assertNull(BrowseIds.playlistId("playlist:../x"))
        assertNull(BrowseIds.playlistId("p_0123456789abcdef"))
        assertNull(BrowseIds.playlistId(BrowseIds.FAVORITES))
    }
}
