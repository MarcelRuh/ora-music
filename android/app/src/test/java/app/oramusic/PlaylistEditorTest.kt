package app.oramusic

import app.oramusic.data.Playlist
import app.oramusic.data.PlaylistDetail
import app.oramusic.data.Track
import app.oramusic.ui.PlaylistEditor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Langsame Verbindung (1 s je Anfrage), Server nummeriert nach jeder Aenderung neu (API.md). */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistEditorTest {
    private val stored = "abcdef".map { it.toString() }.toMutableList()
    private val detail = MutableStateFlow<PlaylistDetail?>(snapshot())
    private var online = true
    private var requests = 0
    private val editor = PlaylistEditor(
        detail,
        call = { block -> delay(1_000); requests++; if (online) block(); online },
        reload = { delay(1_000); if (online) detail.value = snapshot() },
    )

    private fun snapshot() = PlaylistDetail(
        Playlist(id = "p", name = "P"), stored.mapIndexed { i, id -> Track(id = id, title = id, position = i) },
    )
    private fun shown() = detail.value!!.tracks.joinToString("") { it.id }
    private fun positionOf(id: String) = detail.value!!.tracks.first { it.id == id }.position!!

    /** Tippen auf "Aus Playlist entfernen" bei dem gerade gezeigten Titel. */
    private fun TestScope.tapRemove(id: String) {
        val pos = positionOf(id)
        launch { editor.remove("p", pos) { stored.removeAt(pos); null } }
    }

    /** Tippen auf "Nach oben" bei dem gerade gezeigten Titel. */
    private fun TestScope.tapUp(id: String) {
        val from = positionOf(id)
        launch { editor.move("p", from, from - 1) { stored.add(from - 1, stored.removeAt(from)); null } }
    }

    @Test fun localDownloadPositionsAreNeverSentToServer() = runTest {
        detail.value = snapshot().copy(offline = true)
        tapRemove("a")
        advanceUntilIdle()
        assertEquals(0, requests)
        assertEquals("abcdef", shown())
    }

    @Test fun loadStartedDuringAnEditCannotReplaceItsResult() = runTest {
        tapRemove("a")
        advanceTimeBy(100)
        assertEquals(null, editor.unlessEdited("p") { delay(3_000); "old" })
        advanceUntilIdle()
    }

    @Test fun queuedEditsUseLastConfirmedVersion() = runTest {
        detail.value = snapshot().copy(playlist = Playlist("p", "P", updatedAt = "a"))
        val versions = mutableListOf<String?>()
        launch { editor.remove("p", 0) { version -> versions += version; "b" } }
        advanceTimeBy(100)
        launch { editor.update("p") { version -> versions += version; "c" } }
        launch { editor.move("p", 0, 1) { version -> versions += version; "d" } }
        advanceTimeBy(3_100)
        assertEquals(listOf("a", "b", "c"), versions)
        assertEquals("d", detail.value?.playlist?.updatedAt)
        advanceUntilIdle()
    }

    @Test fun twoQuickRemovalsHitTheTappedTitles() = runTest {
        tapRemove("c"); advanceTimeBy(100)
        tapRemove("e"); advanceUntilIdle()
        assertEquals("abdf", stored.joinToString(""))
        assertEquals("abdf", shown())
    }

    @Test fun twoQuickMovesFollowTheTappedTitle() = runTest {
        tapUp("c"); advanceTimeBy(100)
        tapUp("c"); advanceUntilIdle()
        assertEquals("cabdef", stored.joinToString(""))
        assertEquals("cabdef", shown())
    }

    @Test fun slowLoadDoesNotBringRemovedTitleBack() = runTest {
        launch {
            editor.unlessEdited("p") { snapshot().also { delay(5_000) } }?.let { detail.value = it }
        }
        advanceTimeBy(100)
        tapRemove("c"); advanceUntilIdle()
        assertEquals("abdef", shown())
    }

    /** Absicherung: Eine laufende Aenderung haelt das Oeffnen einer anderen Playlist nicht auf. */
    @Test fun otherPlaylistStillOpensWhileAnEditRuns() = runTest {
        tapRemove("c"); advanceTimeBy(100)
        assertEquals("other", editor.unlessEdited("q") { "other" })
        assertEquals(null, editor.unlessEdited("p") { "old" })
        advanceUntilIdle()
    }

    /** Absicherung: Ohne Netz bleibt nichts Halbes stehen, und Folgeschritte treffen keinen falschen Titel. */
    @Test fun failedEditRestoresListAndDropsEditsBuiltOnIt() = runTest {
        online = false
        tapRemove("c"); advanceTimeBy(100)
        tapRemove("e"); advanceUntilIdle()
        assertEquals("abcdef", shown())
        assertEquals("abcdef", stored.joinToString(""))
        online = true
        tapRemove("e"); advanceUntilIdle()
        assertEquals("abcdf", stored.joinToString(""))
        assertEquals("abcdf", shown())
    }

    /** Ausgeblendete Eintraege zaehlen in "position" mit. */
    @Test fun hiddenEntriesKeepTheirPlace() = runTest {
        detail.value = snapshot().let { d -> d.copy(tracks = d.tracks.filter { it.id != "b" }) }
        tapRemove("a"); advanceTimeBy(100)
        assertEquals(listOf(1, 2, 3, 4), detail.value!!.tracks.filter { it.id != "a" }.map { it.position })
        advanceUntilIdle()
    }
}
