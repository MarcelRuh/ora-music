package app.oramusic.playback

import androidx.media3.common.Player

/**
 * Nach einem Wiedergabefehler (z. B. Funkloch) steht der Player in STATE_IDLE und laedt nichts mehr.
 * Wechselt jemand dann den Titel – App, Android Auto, Kopfhoerer oder Benachrichtigung –, wieder laden,
 * sonst bliebe der neue Titel stumm. Pausiert oder gestoppt bleibt es dabei.
 */
class RetryAfterSkip(
    private val player: Player,
    private val failed: () -> Boolean = { player.playerError != null },
) : Player.Listener {
    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK && player.playbackState == Player.STATE_IDLE &&
            player.playWhenReady && failed()
        ) player.prepare()
    }
}
