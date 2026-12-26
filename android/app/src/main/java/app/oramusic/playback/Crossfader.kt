package app.oramusic.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Echte Überblendung: Ein zweiter Player spielt den Schluss des alten Titels aus, während der eigentliche Player
 * schon den nächsten beginnt. Warteschlange, Sitzung und Audiofokus bleiben beim eigentlichen Player. Ist der
 * zweite nicht rechtzeitig bereit oder nicht deckungsgleich, folgt der normale nahtlose Übergang.
 * Alle Aufrufe vom Main-Thread.
 */
@UnstableApi
internal class Crossfader(
    private val context: Context,
    private val main: ExoPlayer,
    private val sources: MediaSource.Factory,
    private val scope: CoroutineScope,
    /** Länge der Überblendung für den laufenden Titel, 0 = keine. */
    private val lengthMs: () -> Long,
    /** Lautstärke des laufenden Titels aus dem Angleichen. */
    private val gain: () -> PlaybackTuning.Gain,
    /** Übriger Faktor (Sleep-Timer), gilt für beide Player. */
    private val master: () -> Float,
    /** [factor] hat sich geändert. */
    private val onFactor: () -> Unit,
) {
    /** Lautstärke-Faktor des eigentlichen Players, außerhalb einer Überblendung 1. */
    var factor = 1f
        private set

    /** Titel, den der zweite Player gerade lädt oder spielt. */
    val trackId: String? get() = tail?.currentMediaItem?.mediaId

    private var tail: ExoPlayer? = null
    private val boost = Boost()
    private var job: Job? = null
    private var switching = false

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch {
            while (true) {
                val length = lengthMs()
                val remaining = main.duration - main.currentPosition
                if (length == 0L || main.duration == C.TIME_UNSET) { delay(IDLE_POLL_MS); continue }
                val untilPrepare = remaining - length - PREPARE_MS
                if (untilPrepare > 0) { delay(untilPrepare.coerceIn(POLL_MS, IDLE_POLL_MS)); continue }
                // Zu spät dran (z. B. kurz vor Schluss hineingespult): dieser Titel endet nahtlos
                if (remaining <= length + ALIGN_MS) { delay(POLL_MS); continue }
                fade(length)
                reset()
            }
        }
    }

    /** Pause, Spulen, Titelwechsel von Hand, Fehler: sofort nur noch der eigentliche Player. */
    fun stop() {
        job?.cancel()
        job = null
        reset()
    }

    /** Sprung oder Titelwechsel des eigentlichen Players. Den selbst ausgelösten Wechsel nicht abbrechen. */
    fun onJump(playing: Boolean) {
        if (switching) return
        stop()
        if (playing) start()
    }

    fun release() {
        stop()
        boost.release()
        tail?.release()
        tail = null
    }

    private suspend fun fade(length: Long) {
        val item = main.currentMediaItem ?: return
        val end = main.duration
        val begin = end - length
        val old = gain()
        val t = tail ?: ExoPlayer.Builder(context).setMediaSourceFactory(sources).build().also { tail = it }
        t.setAudioAttributes(main.audioAttributes, /* handleAudioFocus = */ false)
        t.volume = 0f
        t.playWhenReady = false
        t.setPlaybackSpeed(1f)
        t.setMediaItem(item, begin - ALIGN_MS)
        t.prepare()
        // Stumm mitlaufen lassen und den Startversatz ausgleichen
        waitFor(begin - ALIGN_MS)
        if (t.playbackState != Player.STATE_READY) return
        t.play()
        delay(SETTLE_MS)
        t.setPlaybackSpeed(Crossfade.alignSpeed(t.currentPosition - main.currentPosition, CORRECT_MS))
        delay(CORRECT_MS)
        t.setPlaybackSpeed(1f)
        waitFor(begin)
        val offset = t.currentPosition - main.currentPosition
        // Inzwischen kann sich auch etwas geändert haben: Warteschlange, Einstellung, Sleep-Timer
        if (!t.isPlaying || !main.isPlaying || abs(offset) > Crossfade.MAX_OFFSET_MS || lengthMs() != length) return

        boost.set(t.audioSessionId, old.boostMb)
        t.volume = old.volume * master()
        factor = 0f
        switching = true
        try { main.seekToNextMediaItem() } finally { switching = false }
        onFactor()
        while (t.playbackState == Player.STATE_READY || t.playbackState == Player.STATE_BUFFERING) {
            val progress = (t.currentPosition - begin).toFloat() / length
            if (progress >= 1f) break
            val (out, into) = Crossfade.gains(progress)
            t.volume = old.volume * out * master()
            factor = into
            onFactor()
            delay(STEP_MS)
        }
    }

    private suspend fun waitFor(position: Long) {
        while (true) {
            val left = position - main.currentPosition
            if (left <= 0) return
            delay(left.coerceIn(5, POLL_MS))
        }
    }

    private fun reset() {
        tail?.run { volume = 0f; stop(); clearMediaItems() }
        boost.set(C.AUDIO_SESSION_ID_UNSET, 0)
        if (factor != 1f) { factor = 1f; onFactor() }
    }

    private companion object {
        /** Vorlauf zum Laden des Schlusses. */
        const val PREPARE_MS = 10_000L
        const val ALIGN_MS = 2_500L
        const val SETTLE_MS = 700L
        const val CORRECT_MS = 1_000L
        const val POLL_MS = 100L
        const val IDLE_POLL_MS = 2_000L
        const val STEP_MS = 40L
    }
}
