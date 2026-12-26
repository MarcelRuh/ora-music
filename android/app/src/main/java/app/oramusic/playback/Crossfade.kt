package app.oramusic.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Reine Logik der Überblendung (Unit-Tests). */
object Crossfade {
    val CHOICES = listOf(0, 3, 6, 10)

    fun snap(seconds: Int): Int = CHOICES.minBy { kotlin.math.abs(it - seconds) }

    /**
     * Länge der Überblendung am Ende des laufenden Titels, 0 = keine. Aufeinanderfolgende Titel eines Albums
     * gehen immer nahtlos ineinander über (Live-Alben, Mixe), ebenso sehr kurze Titel.
     */
    fun lengthMs(
        seconds: Int, durationMs: Long, seekable: Boolean, hasNext: Boolean,
        repeatOne: Boolean, sameAlbumInOrder: Boolean, sleepAtTrackEnd: Boolean,
    ): Long {
        val ms = seconds * 1000L
        val possible = ms > 0 && seekable && hasNext && !repeatOne && !sameAlbumInOrder && !sleepAtTrackEnd
        return if (possible && durationMs >= ms * MIN_LENGTH_FACTOR) ms else 0L
    }

    /** Gleichbleibende Gesamtlautstärke: (ausklingender Titel, neuer Titel). */
    fun gains(progress: Float): Pair<Float, Float> {
        val a = progress.coerceIn(0f, 1f) * (PI / 2).toFloat()
        return cos(a).coerceIn(0f, 1f) to sin(a).coerceIn(0f, 1f)
    }

    /**
     * Tempo, mit dem der stumm mitlaufende zweite Player seinen Versatz [offsetMs] (positiv = voraus)
     * in [windowMs] aufholt.
     */
    fun alignSpeed(offsetMs: Long, windowMs: Long): Float =
        (1f - offsetMs.toFloat() / windowMs).coerceIn(0.75f, 1.25f)

    private const val MIN_LENGTH_FACTOR = 4
    /** Größerer Versatz wäre hörbar: dann lieber der normale nahtlose Übergang. */
    const val MAX_OFFSET_MS = 60L
}
