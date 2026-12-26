package app.oramusic.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Wann die Wiedergabe von selbst endet. */
sealed interface Sleep {
    /** [endsAt] in derselben Uhr wie [SleepTimer.now]. */
    data class At(val endsAt: Long) : Sleep
    data object EndOfTrack : Sleep
}

/**
 * Sleep-Timer für die Wiedergabe auf diesem Gerät. App und Player-Dienst laufen im selben Prozess und teilen
 * sich diese Instanz, deshalb braucht es keinen Befehl, den auch fremde Controller senden könnten.
 */
class SleepTimer(val now: () -> Long) {
    private val _state = MutableStateFlow<Sleep?>(null)
    val state: StateFlow<Sleep?> = _state.asStateFlow()

    fun startMinutes(minutes: Int) { _state.value = Sleep.At(now() + minutes.coerceIn(1, MAX_MINUTES) * 60_000L) }
    fun startEndOfTrack() { _state.value = Sleep.EndOfTrack }
    fun cancel() { _state.value = null }

    /** Nur beenden, wenn inzwischen kein neuer Timer gestellt wurde. */
    fun finish(done: Sleep) { _state.compareAndSet(done, null) }

    companion object {
        val CHOICES = listOf(10, 20, 30, 45, 60, 90)
        const val MAX_MINUTES = 12 * 60
        /** So lange vor dem Ende wird die Musik leiser. */
        const val FADE_MS = 20_000L

        /** Lautstärke-Faktor kurz vor Schluss. Quadratisch, weil das Ohr so ein gleichmäßiges Ausblenden hört. */
        fun factor(remainingMs: Long): Float {
            val x = (remainingMs.toFloat() / FADE_MS).coerceIn(0f, 1f)
            return x * x
        }

        fun label(remainingMs: Long): String {
            val s = (remainingMs.coerceAtLeast(0) + 999) / 1000
            return if (s >= 60) "noch ${(s + 59) / 60} Min." else "noch $s Sek."
        }
    }
}
