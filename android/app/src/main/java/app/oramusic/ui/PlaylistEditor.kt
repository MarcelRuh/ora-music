package app.oramusic.ui

import app.oramusic.data.PlaylistDetail
import app.oramusic.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Entfernen und Verschieben in der offenen Playlist. Der Server nummeriert nach jeder Aenderung neu:
 * Deshalb zeigt die Liste sie sofort (mit neuen Positionen), und die Anfragen laufen nacheinander.
 * Sonst traefe ein zweites Tippen bei langsamem Netz den falschen Titel. Nur im Main-Thread benutzen.
 *
 * [call] meldet, ob die Anfrage geklappt hat; [reload] holt danach den Stand des Servers.
 */
class PlaylistEditor(
    private val detail: MutableStateFlow<PlaylistDetail?>,
    private val call: suspend (suspend () -> Unit) -> Boolean,
    private val reload: suspend (String) -> Unit,
) {
    private class Progress {
        val queue = Mutex()
        var pending = 0
        var edits = 0
        var failures = 0
        var version: String? = null
    }

    private val playlists = HashMap<String, Progress>()
    private fun progress(id: String) = playlists.getOrPut(id) { Progress() }

    suspend fun remove(id: String, position: Int, request: suspend (String?) -> String?) = edit(id, request) { tracks ->
        tracks.mapNotNull { t ->
            val p = t.position ?: return@mapNotNull t
            if (p == position) null else t.copy(position = if (p > position) p - 1 else p)
        }
    }

    suspend fun move(id: String, from: Int, to: Int, request: suspend (String?) -> String?) = edit(id, request) { tracks ->
        tracks.map { t ->
            when (val p = t.position) {
                null -> t
                from -> t.copy(position = to)
                in (from + 1)..to -> t.copy(position = p - 1)
                in to until from -> t.copy(position = p + 1)
                else -> t
            }
        }.sortedBy { it.position }
    }

    /** Ergebnis von [fetch] oder null, wenn die Playlist [id] waehrenddessen geaendert wurde (dann ist es veraltet). */
    suspend fun <T> unlessEdited(id: String, fetch: suspend () -> T): T? {
        val p = progress(id)
        if (p.pending > 0) return null
        val seen = p.edits
        val result = fetch()
        return result.takeIf { p.pending == 0 && seen == p.edits }
    }

    /** Umbenennen und Anhängen ändern ebenfalls die Version, auch bei geschlossener Playlist. */
    suspend fun update(id: String, request: suspend (String?) -> String?): Boolean = edit(id, request)

    private suspend fun edit(
        id: String,
        request: suspend (String?) -> String?,
        change: ((List<Track>) -> List<Track>)? = null,
    ): Boolean {
        val p = progress(id)
        // Lokale Downloads enthalten nur einen Ausschnitt mit eigenen Positionen.
        val before = detail.value?.takeIf { it.playlist.id == id && !it.offline }
        if (change != null) {
            if (before == null) return false
            val indexed = before.tracks.mapIndexed { i, t -> if (t.position != null) t else t.copy(position = i) }
            detail.value = before.copy(tracks = change(indexed))
        }
        val round = p.failures
        if (p.pending == 0) p.version = before?.playlist?.updatedAt
        var ok = false
        p.pending++
        p.edits++
        try {
            p.queue.withLock {
                // Eine Aenderung davor ist gescheitert: diese hier baute auf ihr auf und meint andere Positionen
                if (round != p.failures) return@withLock
                // Erst im Mutex den bestätigten Stand der vorigen Änderung übernehmen.
                ok = call { p.version = request(p.version) }
                if (!ok) p.failures++
                val current = detail.value?.takeIf { it.playlist.id == id && !it.offline } ?: return@withLock
                val next = if (ok || before == null) current else before
                detail.value = next.copy(playlist = next.playlist.copy(updatedAt = p.version))
            }
        } finally {
            p.pending--
        }
        if (p.pending == 0) reload(id)
        return ok
    }
}
