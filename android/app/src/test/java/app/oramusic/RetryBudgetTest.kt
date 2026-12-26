package app.oramusic

import app.oramusic.offline.RetryBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryBudgetTest {
    @Test fun brokenTrackIsNotRetriedForever() {
        val b = RetryBudget(max = 3)
        repeat(3) { assertTrue(b.take("defekt")) }
        assertFalse(b.take("defekt"))
        assertTrue("andere Titel bleiben unberührt", b.take("anderer"))
    }

    @Test fun waitsLongerAfterEachTryAndThenStops() {
        val b = RetryBudget(max = 3)
        val waits = List(3) { b.delayMs(listOf("a")).also { _ -> b.take("a") } }
        assertEquals(listOf(30_000L, 120_000L, 480_000L), waits)
        assertNull(b.delayMs(listOf("a")))
        assertNull(b.delayMs(emptyList()))
        assertEquals("ein neuer Fehler wartet nicht auf alte", 30_000L, b.delayMs(listOf("a", "neu")))
    }

    @Test fun manualRetryAndSuccessStartOver() {
        val b = RetryBudget(max = 1)
        b.take("a"); b.take("b")
        b.forget("a")
        assertTrue(b.take("a"))
        assertFalse(b.take("b"))
        b.reset()
        assertTrue(b.take("b"))
    }
}
