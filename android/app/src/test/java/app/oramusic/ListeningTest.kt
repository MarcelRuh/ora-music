package app.oramusic

import app.oramusic.data.HandoffState
import app.oramusic.playback.DeviceLabel
import app.oramusic.playback.HandoffPolicy
import app.oramusic.playback.HistoryOutbox
import app.oramusic.playback.ListenTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningTest {
    private val a = "t_" + "a".repeat(64)
    private val b = "t_" + "b".repeat(64)

    @Test fun trackCountsOnceAfterThirtySeconds() {
        val t = ListenTracker().apply { begin(a, playing = true, now = 0); length(200_000) }
        assertNull(t.due(29_999))
        assertEquals(a, t.due(30_000))
        assertNull("nur einmal", t.due(90_000))
    }

    @Test fun pausesDoNotCount() {
        val t = ListenTracker().apply { begin(a, playing = false, now = 0); length(200_000) }
        assertNull(t.due(500_000))
        t.playing(true, 500_000); t.playing(false, 520_000)
        assertNull(t.due(900_000))
        t.playing(true, 900_000)
        assertEquals(a, t.due(910_000))
    }

    @Test fun shortTracksCountAfterHalfAndRepeatsCountAgain() {
        val t = ListenTracker()
        repeat(2) { round ->
            val start = round * 20_000L
            t.begin(a, playing = true, now = start); t.length(20_000)
            assertNull(t.due(start + 9_000))
            assertEquals(a, t.due(start + 10_000))
        }
    }

    @Test fun skippedTracksAreNotReported() {
        val t = ListenTracker().apply { begin(a, playing = true, now = 0); length(200_000) }
        assertNull(t.due(5_000))
        t.begin(b, playing = true, now = 5_000)
        assertNull(t.due(34_000))
        assertEquals(b, t.due(35_000))
    }

    @Test fun offlineListensAreKeptInOrderWithLimit() {
        var s: String? = null
        for (id in listOf(a, b, a)) s = HistoryOutbox.add(s, id)
        assertEquals(listOf(a, b, a), HistoryOutbox.read(s))
        repeat(HistoryOutbox.MAX) { s = HistoryOutbox.add(s, b) }
        assertEquals(HistoryOutbox.MAX, HistoryOutbox.read(s).size)
        assertTrue(HistoryOutbox.read("quatsch,,").isEmpty())
        assertTrue(HistoryOutbox.read(null).isEmpty())
    }

    @Test fun restoredQueueNeverOverwritesOtherDevice() {
        val p = HandoffPolicy()
        assertFalse(p.due(0, 10, paused = true))
        p.onPlaying()
        assertTrue(p.due(0, 10, paused = false))
        assertFalse("leere Warteschlange", p.due(0, 0, paused = true))
    }

    @Test fun savesSparinglyWhilePlayingAndExactlyOnPause() {
        val p = HandoffPolicy().apply { onPlaying(); onSaved(HandoffState(listOf(a)), now = 0, supported = true) }
        assertFalse(p.due(59_999, 10, paused = false))
        assertTrue(p.due(60_000, 10, paused = false))
        assertFalse("große Liste seltener", p.due(60_000, 5_000, paused = false))
        assertTrue(p.due(HandoffPolicy.BIG_INTERVAL_MS, 5_000, paused = false))
        assertTrue(p.due(1_000, 5_000, paused = true))
        assertFalse(p.changed(HandoffState(listOf(a))))
        assertTrue(p.changed(HandoffState(listOf(a), positionMs = 5)))
    }

    @Test fun olderServerIsAskedOnlyOncePerAccount() {
        val p = HandoffPolicy().apply { onPlaying(); onSaved(HandoffState(listOf(a)), now = 0, supported = false) }
        assertFalse(p.due(1_000_000, 10, paused = true))
        p.reset(); p.onPlaying()
        assertTrue(p.due(1_000_000, 10, paused = true))
    }

    @Test fun onlyOtherDevicesAreOffered() {
        val own = DeviceLabel.make("Pixel 9", "a1b2")
        val twin = DeviceLabel.make("Pixel 9", "c3d4")
        assertNull(DeviceLabel.offer(HandoffState(listOf(a), device = own), own))
        assertNull(DeviceLabel.offer(null, own))
        assertNull(DeviceLabel.offer(HandoffState(emptyList(), device = twin), own))
        assertNull(DeviceLabel.offer(HandoffState(listOf(a), index = 3, device = twin), own))
        assertEquals(a, DeviceLabel.offer(HandoffState(listOf(a, a), index = 1, device = twin), own)?.trackIds?.last())
        assertEquals("Pixel 9", DeviceLabel.display(twin))
        assertEquals("Web #1 Browser", DeviceLabel.display("Web #1 Browser"))
        assertEquals("einem anderen Gerät", DeviceLabel.display(""))
    }
}
