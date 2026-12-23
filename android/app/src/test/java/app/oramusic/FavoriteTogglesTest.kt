package app.oramusic

import app.oramusic.data.Track
import app.oramusic.ui.FavoriteToggles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FavoriteTogglesTest {
    private val server = linkedSetOf("a", "b", "c")
    private var online = true
    private val latency = ArrayDeque<Long>()
    private val ids = MutableStateFlow<Set<String>>(server.toSet())
    private val list = MutableStateFlow(tracks())
    private val toggles = FavoriteToggles(
        ids, list,
        send = { id, on ->
            delay(latency.removeFirstOrNull() ?: 1_000)
            if (online) { if (on) server += id else server -= id }
            online
        },
        fetch = { if (online) tracks() else null },
    )

    private fun tracks() = server.map { Track(id = it, title = it) }

    @Test fun slowerReadDoesNotUndoANewerTap() = runTest {
        val pending = FavoriteToggles(ids, list, send = { id, on ->
            if (on) server += id else server -= id
            true
        }, fetch = { tracks().also { if ("x" in server) delay(2_000) } })
        launch { pending.toggle("x") }
        advanceTimeBy(100)
        pending.toggle("x")
        advanceUntilIdle()
        assertEquals(server.toList(), list.value.map { it.id })
        assertEquals(server.toSet(), ids.value)
    }

    @Test fun failedRemovalPutsTheTitleBackInItsPlace() = runTest {
        online = false
        launch { toggles.toggle("b") }
        advanceTimeBy(100)
        assertEquals(listOf("a", "c"), list.value.map { it.id }) // sofort sichtbar
        advanceUntilIdle()
        assertEquals(setOf("a", "b", "c"), ids.value)
        assertEquals(listOf("a", "b", "c"), list.value.map { it.id })
    }

    @Test fun lastTapWinsEvenIfTheFirstRequestIsSlower() = runTest {
        latency += listOf(2_000L, 100L)
        launch { toggles.toggle("x") }
        advanceTimeBy(50)
        launch { toggles.toggle("x") }
        advanceUntilIdle()
        assertEquals(setOf("a", "b", "c"), ids.value)
        assertEquals(setOf("a", "b", "c"), server.toSet())
    }

    @Test fun heartShowsTheServerStateAfterTwoFailedTaps() = runTest {
        online = false
        launch { toggles.toggle("x") }
        advanceTimeBy(50)
        launch { toggles.toggle("x") }
        advanceUntilIdle()
        assertEquals(setOf("a", "b", "c"), ids.value)
    }
}
