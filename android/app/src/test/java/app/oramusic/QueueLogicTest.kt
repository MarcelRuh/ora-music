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

    @Test fun resumeWindowKeepsCurrentTrackInside() {
        assertEquals(0 until 10, QueueLogic.resumeWindow(10, 3, 300))
        // lange Warteschlange: bis zu 50 davor, zusammen hoechstens 300
        assertEquals(450 until 750, QueueLogic.resumeWindow(1000, 500, 300))
        assertEquals(949 until 1000, QueueLogic.resumeWindow(1000, 999, 300))
        // unsinnige Position (z. B. alter Stand) bleibt im gueltigen Bereich
        assertEquals(0 until 3, QueueLogic.resumeWindow(3, 99, 300))
        assertEquals(0 until 3, QueueLogic.resumeWindow(3, -1, 300))
        assertTrue(QueueLogic.resumeWindow(0, 0, 300).isEmpty())
    }

    @Test fun offlineSearchFindsTitleArtistAndAlbumIgnoringCase() {
        val t = Track(id = "t_1", title = "Blue Monday", artist = "New Order", album = "Substance")
        assertTrue(QueueLogic.matches(t, " blue "))
        assertTrue(QueueLogic.matches(t, "NEW ORDER"))
        assertTrue(QueueLogic.matches(t, "substance"))
        assertFalse(QueueLogic.matches(t, "Depeche"))
        assertFalse(QueueLogic.matches(t, "  "))
        assertFalse(QueueLogic.matches(Track(id = "t_2", title = "A"), "order"))
    }

    @Test fun voiceSearchTriesWholeSentenceThenRecognizedParts() {
        assertEquals(
            listOf("Blue Monday von New Order", "Blue Monday", "New Order"),
            QueueLogic.searchTerms(" Blue Monday von New Order ", "Blue Monday", "  ", "New Order"),
        )
        // gleiche Begriffe nur einmal, leere Suche ("Spiel Musik") ergibt nichts
        assertEquals(listOf("New Order"), QueueLogic.searchTerms("New Order", null, null, "new order"))
        assertTrue(QueueLogic.searchTerms("  ", null, "", null).isEmpty())
        // Extras kommen von fremden Apps: Laenge begrenzen
        assertEquals(200, QueueLogic.searchTerms("x".repeat(100_000), null, null, null).single().length)
    }

    @Test fun preferArtistMovesMatchesToFrontAndKeepsOrder() {
        val a = Track(id = "t_1", title = "Song", artist = "Cover Band")
        val b = Track(id = "t_2", title = "Song", artist = "New Order")
        val c = Track(id = "t_3", title = "Song (Live)", artist = "New Order feat. X")
        assertEquals(listOf(b, c, a), QueueLogic.preferArtist(listOf(a, b, c), "new order"))
        assertEquals(listOf(a, b, c), QueueLogic.preferArtist(listOf(a, b, c), null))
        assertEquals(listOf(a, b, c), QueueLogic.preferArtist(listOf(a, b, c), "Unbekannt"))
    }

    @Test fun lastQueueBelongsToTheAccountThatPlayedIt() {
        val home = "https://musik.example.de"
        assertTrue(QueueLogic.mayResume(home, "anna", home, "anna"))
        assertFalse(QueueLogic.mayResume(home, "anna", home, "ben"))
        assertFalse(QueueLogic.mayResume(home, "anna", "https://andere.example.de", "anna"))
        assertTrue(QueueLogic.mayResume(null, null, home, "anna")) // von einer aelteren App-Version gespeichert
    }
}
