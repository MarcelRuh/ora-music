package app.oramusic

import app.oramusic.playback.Crossfade
import app.oramusic.playback.Sleep
import app.oramusic.playback.SleepTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FadeTest {
    @Test fun sleepTimerFadesOutOnlyAtTheEnd() {
        assertEquals(1f, SleepTimer.factor(10 * 60_000), 0f)
        assertEquals(1f, SleepTimer.factor(SleepTimer.FADE_MS), 0f)
        assertEquals(0f, SleepTimer.factor(0), 0f)
        assertEquals(0f, SleepTimer.factor(-5), 0f)
        val steps = (20 downTo 0).map { SleepTimer.factor(it * 1_000L) }
        assertEquals(steps.sortedDescending(), steps)
    }

    @Test fun finishedTimerDoesNotCancelANewerOne() {
        var clock = 1_000L
        val t = SleepTimer { clock }
        t.startMinutes(10)
        val first = t.state.value!!
        assertEquals(Sleep.At(601_000), first)
        clock += 5_000
        t.startMinutes(20)
        t.finish(first)
        assertEquals(Sleep.At(1_206_000), t.state.value)
        t.startEndOfTrack(); t.finish(Sleep.EndOfTrack)
        assertNull(t.state.value)
    }

    @Test fun remainingTimeIsReadable() {
        assertEquals("noch 10 Min.", SleepTimer.label(600_000))
        assertEquals("noch 2 Min.", SleepTimer.label(61_000))
        assertEquals("noch 59 Sek.", SleepTimer.label(58_500))
        assertEquals("noch 0 Sek.", SleepTimer.label(-1))
    }

    private fun length(
        seconds: Int = 6, duration: Long = 200_000, seekable: Boolean = true, next: Boolean = true,
        one: Boolean = false, album: Boolean = false, sleep: Boolean = false,
    ) = Crossfade.lengthMs(seconds, duration, seekable, next, one, album, sleep)

    @Test fun crossfadeOnlyWhereItMakesSense() {
        assertEquals(6_000, length())
        assertEquals("aus", 0, length(seconds = 0))
        assertEquals("Album bleibt nahtlos", 0, length(album = true))
        assertEquals("Titel wiederholen", 0, length(one = true))
        assertEquals("letzter Titel", 0, length(next = false))
        assertEquals("Sleep-Timer am Titelende", 0, length(sleep = true))
        assertEquals("nicht spulbar", 0, length(seekable = false))
        assertEquals("zu kurz", 0, length(duration = 23_999))
        assertEquals("Länge unbekannt", 0, length(duration = Long.MIN_VALUE + 1))
    }

    @Test fun crossfadeKeepsPerceivedLoudness() {
        for (i in 0..10) {
            val (out, into) = Crossfade.gains(i / 10f)
            assertEquals(1f, out * out + into * into, 0.001f)
        }
        assertEquals(1f to 0f, Crossfade.gains(-1f))
        assertEquals(0f, Crossfade.gains(2f).first, 0.001f)
    }

    @Test fun secondPlayerCatchesUp() {
        assertEquals(1f, Crossfade.alignSpeed(0, 1_000), 0f)
        assertEquals(1.1f, Crossfade.alignSpeed(-100, 1_000), 0.001f)
        assertEquals(0.9f, Crossfade.alignSpeed(100, 1_000), 0.001f)
        assertTrue(Crossfade.alignSpeed(-5_000, 1_000) <= 1.25f)
        assertEquals(6, Crossfade.snap(7))
        assertEquals(0, Crossfade.snap(-3))
    }
}
