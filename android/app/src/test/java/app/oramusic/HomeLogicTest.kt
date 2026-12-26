package app.oramusic

import app.oramusic.data.HandoffState
import app.oramusic.data.HomeFeed
import app.oramusic.data.Track
import app.oramusic.data.Album
import app.oramusic.ui.HomeView
import app.oramusic.ui.QueueKeys
import app.oramusic.ui.StatsPeriod
import app.oramusic.ui.listenTime
import app.oramusic.ui.resumePoint
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeLogicTest {
    private val now = YearMonth.of(2026, 1)
    private fun track(id: String) = Track(id, "Titel $id")
    private fun state(ids: List<String>, index: Int, pos: Long = 5_000) =
        HandoffState(trackIds = ids, index = index, positionMs = pos, device = "Pixel")

    @Test fun periodsStepAcrossTheYearAndStopToday() {
        assertEquals("2026-01", StatsPeriod.current(monthly = true, now))
        assertEquals("2025-12", StatsPeriod.shift("2026-01", -1))
        assertEquals("2027", StatsPeriod.shift("2026", 1))
        assertTrue(StatsPeriod.hasNext("2025-12", now))
        assertFalse(StatsPeriod.hasNext("2026-01", now))
        assertFalse(StatsPeriod.hasNext("2026", now))
        assertEquals("Dezember 2025", StatsPeriod.label("2025-12"))
        assertEquals("2025", StatsPeriod.label("2025"))
    }

    @Test fun listenTimeReadsNaturally() {
        assertEquals(listOf("0 Min.", "59 Min.", "1 Std.", "3 Std. 20 Min."), listOf(0, 59, 60, 200).map(::listenTime))
    }

    @Test fun olderServerShowsWhatTheAppAlreadyKnows() {
        val albums = List(30) { Album("a$it", "Album $it") }
        val old = HomeView.of(null, albums)
        assertFalse(old.full)
        assertEquals(12, old.feed.albums.size)
        assertTrue(HomeView.of(HomeFeed(), albums).full)
    }

    @Test fun resumeKeepsDuplicatesAndPosition() {
        val known = listOf("a", "b").associateWith(::track)
        val p = resumePoint(state(listOf("a", "b", "a"), 2), known)!!
        assertEquals(listOf("a", "b", "a"), p.tracks.map { it.id })
        assertEquals(2, p.index)
        assertEquals(5_000L, p.positionMs)
    }

    @Test fun resumeSkipsDeletedTracks() {
        val known = listOf("b", "c").associateWith(::track)
        // "a" vor dem laufenden Titel fehlt: Stelle rutscht mit
        assertEquals(1 to 5_000L, resumePoint(state(listOf("a", "b", "c"), 2), known)!!.let { it.index to it.positionMs })
        // Der laufende selbst fehlt: nächster von vorn, am Ende der letzte
        assertEquals(0 to 0L, resumePoint(state(listOf("a", "b", "c"), 0), known)!!.let { it.index to it.positionMs })
        assertEquals(1 to 0L, resumePoint(state(listOf("b", "c", "a"), 2), known)!!.let { it.index to it.positionMs })
        assertNull(resumePoint(state(listOf("x"), 0), known))
    }

    @Test fun resumeToleratesBrokenIndex() {
        val known = mapOf("a" to track("a"))
        assertEquals(0 to 0L, resumePoint(state(listOf("a"), 9, -4), known)!!.let { it.index to it.positionMs })
        assertEquals(0 to 0L, resumePoint(state(listOf("a"), -1), known)!!.let { it.index to it.positionMs })
    }

    @Test fun queueKeysStayWithTheirEntry() {
        val keys = QueueKeys()
        val first = keys.update(listOf("a", "a", "b"))
        assertEquals(3, first.toSet().size)
        assertEquals(first, keys.update(listOf("a", "a", "b", "c")).take(3))
        // Das zweite "a" wird entfernt: Das erste und alle dahinter behalten ihre Schlüssel
        keys.removeAt(1)
        val after = keys.update(listOf("a", "b", "c"))
        assertEquals(listOf(first[0], first[2]), after.take(2))
        assertEquals(3, after.toSet().size)
    }

    @Test fun queueKeysNeverRepeat() {
        val keys = QueueKeys()
        val seen = keys.update(listOf("a", "b")).toMutableSet()
        assertTrue(keys.update(listOf("c", "d", "e")).all(seen::add))
        assertTrue(keys.update(emptyList()).isEmpty())
        keys.removeAt(5)
        assertTrue(keys.update(listOf("a")).all(seen::add))
    }
}
