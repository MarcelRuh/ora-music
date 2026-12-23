package app.oramusic.ui

import app.oramusic.data.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Herz umschalten: sofort anzeigen, die Anfragen nacheinander schicken (das letzte Tippen gilt) und bei
 * einem Fehler zeigen, was der Server zuletzt bestaetigt hat. Nur im Main-Thread benutzen.
 *
 * [send] meldet, ob es geklappt hat; [fetch] liefert die Favoriten vom Server oder null.
 */
class FavoriteToggles(
    private val ids: MutableStateFlow<Set<String>>,
    private val list: MutableStateFlow<List<Track>>,
    private val send: suspend (id: String, on: Boolean) -> Boolean,
    private val fetch: suspend () -> List<Track>?,
) {
    /** Titel mit laufenden Anfragen; [track] und [index]: wo er vor dem Entfernen in der Liste stand. */
    private class Open(var onServer: Boolean, var waiting: Int = 0, var track: Track? = null, var index: Int = 0)

    private val pending = HashMap<String, Open>()
    private var revision = 0L
    private val queue = Mutex()

    /** @return true, wenn der Server diese Aenderung uebernommen hat */
    suspend fun toggle(id: String): Boolean {
        val on = id !in ids.value
        revision++
        val o = pending.getOrPut(id) { Open(onServer = !on) }
        o.waiting++
        show(id, on)
        if (!on) {
            val i = list.value.indexOfFirst { it.id == id }
            if (i >= 0) {
                o.track = list.value[i]
                o.index = i
                list.value = list.value.filter { it.id != id }
            }
        }
        val ok = queue.withLock { send(id, on) }
        if (ok) o.onServer = on
        if (--o.waiting > 0) return ok
        pending.remove(id)
        show(id, o.onServer)
        val back = o.track
        if (o.onServer && back != null && list.value.none { it.id == id }) {
            list.value = list.value.toMutableList().apply { add(o.index.coerceAtMost(size), back) }
        }
        if (pending.isEmpty()) {
            val atStart = revision
            val fresh = fetch()
            if (atStart == revision && fresh != null) {
                list.value = fresh
                ids.value = fresh.map { it.id }.toSet()
            }
        }
        return ok
    }

    private fun show(id: String, on: Boolean) {
        ids.value = if (on) ids.value + id else ids.value - id
    }
}
