package app.oramusic

import androidx.media3.common.Player
import app.oramusic.playback.RetryAfterSkip
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Test

/** ExoPlayer bleibt nach einem Fehler in STATE_IDLE; ein Titelwechsel allein laedt nichts. */
class RetryAfterSkipTest {
    private var state = Player.STATE_IDLE
    private var playWhenReady = true
    private var failed = true
    private var prepared = 0
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, m, _ ->
        when (m.name) {
            "getPlaybackState" -> state
            "getPlayWhenReady" -> playWhenReady
            "prepare" -> { prepared++; state = Player.STATE_BUFFERING; null }
            else -> throw UnsupportedOperationException(m.name)
        }
    } as Player
    private val listener: Player.Listener = RetryAfterSkip(player) { failed }

    private fun moved(reason: Int) {
        val p = Player.PositionInfo(null, 0, null, null, 0, 0L, 0L, -1, -1)
        listener.onPositionDiscontinuity(p, p, reason)
    }

    @Test fun nextTitleAfterAnErrorIsLoaded() {
        moved(Player.DISCONTINUITY_REASON_SEEK)
        assertEquals(1, prepared)
        moved(Player.DISCONTINUITY_REASON_SEEK) // laedt schon
        assertEquals(1, prepared)
    }

    @Test fun staysQuietWhenPausedOrStoppedOrChangedByTheApp() {
        playWhenReady = false; moved(Player.DISCONTINUITY_REASON_SEEK)
        playWhenReady = true; failed = false; moved(Player.DISCONTINUITY_REASON_SEEK)
        failed = true; moved(Player.DISCONTINUITY_REASON_REMOVE)
        assertEquals(0, prepared)
    }
}
