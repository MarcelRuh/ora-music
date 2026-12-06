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
}
