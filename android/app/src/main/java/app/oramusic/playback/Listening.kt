package app.oramusic.playback

import app.oramusic.data.HandoffState

/** Stellt fest, wann ein Titel als „gehört“ zählt: nach 30 Sekunden oder der halben Länge, je Durchlauf einmal. */
class ListenTracker {
    private var id: String? = null
    private var heardMs = 0L
    private var since: Long? = null
    private var durationMs = 0L
    private var reported = false

    /** Neuer Titel oder derselbe noch einmal von vorn. Pausen und Spulen zählen nicht als Hören. */
    fun begin(id: String?, playing: Boolean, now: Long) {
        this.id = id
        heardMs = 0
        durationMs = 0
        reported = false
        since = if (playing) now else null
    }

    fun playing(on: Boolean, now: Long) {
        since?.let { heardMs += now - it }
        since = if (on) now else null
    }

    fun length(ms: Long) { if (ms > 0) durationMs = ms }

    /** Der Titel, sobald er gemeldet werden soll, danach null. */
    fun due(now: Long): String? {
        val needed = if (durationMs > 0) minOf(ENOUGH_MS, durationMs / 2) else ENOUGH_MS
        val heard = heardMs + (since?.let { now - it } ?: 0)
        if (reported || heard < needed) return null
        reported = true
        return id
    }

    companion object { const val ENOUGH_MS = 30_000L }
}

/** Unterwegs ohne Server Gehörtes, das später gemeldet wird. */
object HistoryOutbox {
    const val MAX = 500

    fun add(stored: String?, id: String): String = (read(stored) + id).takeLast(MAX).joinToString(",")
    fun read(stored: String?): List<String> = stored?.split(',')?.filter(BrowseIds::isValidTrackId).orEmpty()
}

/**
 * Entscheidet, wann der eigene Stand an den Server geht, damit ein anderes Gerät ihn fortsetzen kann.
 * Gespeichert wird nur nach echter Wiedergabe auf diesem Gerät. Ein nur wiederhergestellter oder gerade
 * übernommener Stand überschreibt also nie den des anderen Geräts.
 */
class HandoffPolicy {
    private var played = false
    private var savedAt: Long? = null
    private var saved: HandoffState? = null
    private var unsupported = false

    fun onPlaying() { played = true }

    /** Anderes Konto oder geleerte Warteschlange. */
    fun reset() { played = false; savedAt = null; saved = null; unsupported = false }

    /** [paused] = gerade angehalten: der genaue Stand soll sofort weg, sonst nur in Abständen. */
    fun due(now: Long, size: Int, paused: Boolean): Boolean {
        if (!played || unsupported || size == 0) return false
        val at = savedAt ?: return true
        return paused || now - at >= if (size > BIG_QUEUE) BIG_INTERVAL_MS else INTERVAL_MS
    }

    fun changed(state: HandoffState): Boolean = state != saved

    fun onSaved(state: HandoffState, now: Long, supported: Boolean) {
        saved = state
        savedAt = now
        unsupported = !supported
    }

    companion object {
        /** Obergrenze des Servers, mehrfach enthaltene Titel zählen mehrfach. */
        const val MAX_TRACKS = 10_000
        private const val BIG_QUEUE = 500
        const val INTERVAL_MS = 60_000L
        const val BIG_INTERVAL_MS = 5 * 60_000L
    }
}

/**
 * Gerätename mit kurzer Kennung: Zwei gleiche Handys bleiben unterscheidbar, angezeigt wird nur der Name.
 */
object DeviceLabel {
    private val TAG = Regex(" #[0-9a-f]{4}$")

    fun make(model: String, tag: String): String = model.trim().ifEmpty { "Android" }.take(40).trim() + " #" + tag
    fun display(device: String): String = device.replace(TAG, "").ifBlank { "einem anderen Gerät" }

    /** Stand eines anderen Geräts, der sich fortsetzen lässt; der eigene wird nie angeboten. */
    fun offer(state: HandoffState?, own: String): HandoffState? =
        state?.takeIf { it.device != own && it.index in it.trackIds.indices && BrowseIds.isValidTrackId(it.trackIds[it.index]) }
}
