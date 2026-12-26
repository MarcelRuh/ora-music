package app.oramusic.ui

/** Zustand der Wiedergabe – ein Wort fuer Anzeige und Vorlesen, nie nur eine Farbe. */
enum class PlayState(val label: String) {
    EMPTY("Nichts ausgewählt"),
    PAUSED("Pausiert"),
    LOADING("Lädt …"),
    PLAYING("Läuft gerade");

    /** Auch waehrend des Ladens haelt die grosse Taste an. */
    val canPause: Boolean get() = this == PLAYING || this == LOADING
}

fun NowPlaying.playState(): PlayState = when {
    title == null -> PlayState.EMPTY
    isBuffering -> PlayState.LOADING
    isPlaying -> PlayState.PLAYING
    else -> PlayState.PAUSED
}

/** Anteil 0..1; ohne bekannte Dauer 0. */
fun progressOf(positionMs: Long, durationMs: Long): Float =
    if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
