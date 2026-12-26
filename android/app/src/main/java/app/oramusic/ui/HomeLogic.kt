package app.oramusic.ui

import app.oramusic.data.Album
import app.oramusic.data.HandoffState
import app.oramusic.data.HomeFeed
import app.oramusic.data.Track
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

/** Startseite. [full] = Server ab 2.0, der auch Verlauf, Mixe und Statistik liefert. */
data class HomeView(val feed: HomeFeed, val full: Boolean) {
    companion object {
        private const val ROW = 12

        /** Ältere Server und unterwegs ohne Netz: nur, was die App ohnehin schon hat. Favoriten liest die Ansicht selbst. */
        fun of(feed: HomeFeed?, albums: List<Album>): HomeView =
            if (feed != null) HomeView(feed, full = true) else HomeView(HomeFeed(albums = albums.take(ROW)), full = false)
    }
}

/** Zeitraum der Statistik in der Schreibweise des Servers: "2026-12" oder "2026". */
object StatsPeriod {
    fun current(monthly: Boolean, now: YearMonth = YearMonth.now()): String = if (monthly) now.toString() else now.year.toString()

    fun isMonth(period: String): Boolean = '-' in period

    fun shift(period: String, by: Long): String =
        if (isMonth(period)) YearMonth.parse(period).plusMonths(by).toString() else (period.toInt() + by).toString()

    /** Weiter als bis heute lässt sich nicht blättern. */
    fun hasNext(period: String, now: YearMonth = YearMonth.now()): Boolean = period < current(isMonth(period), now)

    fun label(period: String): String {
        if (!isMonth(period)) return period
        val m = YearMonth.parse(period)
        return m.month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.GERMAN) + " " + m.year
    }
}

/** Hörzeit in Worten, z. B. "3 Std. 20 Min.". */
fun listenTime(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> "$m Min."
        m == 0 -> "$h Std."
        else -> "$h Std. $m Min."
    }
}

fun greeting(hour: Int): String = when (hour) {
    in 5..10 -> "Guten Morgen"
    in 11..17 -> "Hallo"
    else -> "Guten Abend"
}

/** Angebot, die Warteschlange eines anderen Geräts hier fortzusetzen. */
data class HandoffOffer(val state: HandoffState, val device: String, val title: String?)

/** Stelle, an der es weitergeht. */
data class ResumePoint(val tracks: List<Track>, val index: Int, val positionMs: Long)

/** Inzwischen gelöschte Titel fallen heraus. Fehlt der laufende, beginnt der nächste vorhandene von vorn. */
fun resumePoint(state: HandoffState, known: Map<String, Track>): ResumePoint? {
    val tracks = state.trackIds.mapNotNull { known[it] }
    if (tracks.isEmpty()) return null
    val index = state.trackIds.take(state.index.coerceAtLeast(0)).count { it in known }
    val position = if (state.trackIds.getOrNull(state.index) in known) state.positionMs.coerceAtLeast(0) else 0L
    return ResumePoint(tracks, index.coerceAtMost(tracks.size - 1), position)
}

/** Ein Platz in der Warteschlange. [key] bleibt gleich, auch wenn derselbe Titel mehrfach vorkommt. */
data class QueueEntry(val key: Long, val id: String, val title: String, val artist: String?, val coverUrl: String?)

/**
 * Feste Schlüssel für die Warteschlange. Der Player kennt nur Titel-IDs, und die dürfen doppelt sein; ohne eigene
 * Schlüssel träfe das Wegwischen bei Duplikaten in der Anzeige den falschen.
 */
class QueueKeys {
    private var ids: List<String> = emptyList()
    private var keys: List<Long> = emptyList()
    private var next = 0L

    fun removeAt(index: Int) {
        if (index !in ids.indices) return
        ids = ids.filterIndexed { i, _ -> i != index }
        keys = keys.filterIndexed { i, _ -> i != index }
    }

    /** Neuer Stand vom Player: Was vorn und hinten gleich geblieben ist, behält seine Schlüssel. */
    fun update(now: List<String>): List<Long> {
        val most = minOf(ids.size, now.size)
        var head = 0
        while (head < most && ids[head] == now[head]) head++
        var tail = 0
        while (tail < most - head && ids[ids.size - 1 - tail] == now[now.size - 1 - tail]) tail++
        val old = keys
        keys = List(now.size) { i ->
            when {
                i < head -> old[i]
                i >= now.size - tail -> old[old.size - (now.size - i)]
                else -> next++
            }
        }
        ids = now
        return keys
    }
}
