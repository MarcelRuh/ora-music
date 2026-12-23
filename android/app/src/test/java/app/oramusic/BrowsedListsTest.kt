package app.oramusic

import app.oramusic.data.Track
import app.oramusic.playback.BrowsedLists
import app.oramusic.playback.LastSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowsedListsTest {
    private fun t(id: String) = Track(id = id, title = id)

    @Test fun earlierListIsStillFoundAfterOpeningAnother() {
        val lists = BrowsedLists()
        val album = listOf(t("1"), t("2"))
        lists.remember("album", album)
        lists.remember("folder", listOf(t("3")))
        assertEquals(album, lists.find("1"))
        assertNull(lists.find("9"))
    }

    @Test fun newestListWinsWhenTrackIsInSeveral() {
        val lists = BrowsedLists()
        val a = listOf(t("1"), t("2"))
        val b = listOf(t("1"), t("3"))
        lists.remember("a", a)
        lists.remember("b", b)
        assertEquals(b, lists.find("1"))
        lists.remember("a", a) // erneut geoeffnet
        assertEquals(a, lists.find("1"))
    }

    @Test fun pagesAreAppendedWithoutDuplicates() {
        val lists = BrowsedLists()
        lists.remember("all", listOf(t("1"), t("2")))
        lists.remember("all", listOf(t("2"), t("3")), append = true)
        assertEquals(listOf("1", "2", "3"), lists.find("1")?.map { it.id })
        lists.remember("all", listOf(t("4")))
        assertNull(lists.find("1"))
    }

    @Test fun oldestListIsDroppedAndEmptyListsAreIgnored() {
        val lists = BrowsedLists(max = 2)
        lists.remember("a", listOf(t("1")))
        lists.remember("b", listOf(t("2")))
        lists.remember("c", emptyList())
        assertEquals(1, lists.find("1")?.size)
        lists.remember("d", listOf(t("3")))
        assertNull(lists.find("1"))
        assertEquals(1, lists.find("2")?.size)
    }

    @Test fun lastSearchIsReusedOnlyForSameQueryServerAndShortTime() {
        var now = 1_000L
        val last = LastSearch(maxAgeMs = 100) { now }
        assertNull(last.get("s", "abba"))
        last.put("s", "abba", emptyList())
        assertEquals(emptyList<Track>(), last.get("s", "abba"))
        assertNull(last.get("s", "queen"))
        assertNull(last.get("anderer", "abba"))
        now += 101
        assertNull(last.get("s", "abba"))
    }
}
