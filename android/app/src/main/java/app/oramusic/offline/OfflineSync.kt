package app.oramusic.offline

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import app.oramusic.data.ApiException
import app.oramusic.data.Track
import kotlinx.coroutines.CancellationException

internal data class Resolved(
    val pin: Pin?,
    val tracks: List<Track> = emptyList(),
    val folders: List<FolderSnap> = emptyList(),
    val complete: Boolean = true,
    /** Aus der Liste verschwunden, aber der Katalog kennt sie nicht (mehr): nicht von selbst löschen. */
    val unconfirmed: Set<String> = emptySet(),
    /** Der Server findet die Liste nicht, [pin] ist deshalb der bisherige Stand. */
    val missing: Boolean = false,
)

/** Heruntergeladener Titel, den keine Liste mehr enthält. */
data class OrphanTrack(val id: String, val track: Track?, val bytes: Long, val playable: Boolean)

/** Was ein Abgleich an den Downloads aendern muss. */
data class OfflinePlan(
    val add: List<String> = emptyList(),
    val remove: List<String> = emptyList(),
    /** Keine Merkliste mehr vorhanden: alles auf einmal loeschen. */
    val removeAll: Boolean = false,
    /** Unfertige Downloads aus einer frueheren Sitzung weiterlaufen lassen. */
    val resume: Boolean = false,
)

/** Reine Entscheidungslogik fuer den Offline-Abgleich (Unit-Tests). */
@OptIn(UnstableApi::class)
object OfflineSync {
    fun losesTracks(old: List<String>, fresh: List<String>?): Boolean {
        if (fresh == null) return true
        if (old.isEmpty() || old == fresh) return false
        return !fresh.toHashSet().containsAll(old)
    }

    /** Fehlt der Index, die vorhandenen Downloads auch nach einem Neustart schützen. */
    fun restore(stored: OfflineIndex?, existing: Set<String>, serverUrl: String? = null, username: String? = null): OfflineIndex =
        stored ?: OfflineIndex(serverUrl, username, unassigned = existing.toSet())

    /** Bei Erreichen der Obergrenze nur ergänzen. Unbesuchte Unterordner bleiben erhalten. */
    fun folderIds(old: List<String>, scanned: List<String>, complete: Boolean): List<String> =
        if (complete) scanned.distinct() else (old + scanned).distinct()

    /** Bei drohendem Verlust den Serverstatus prüfen und nur übereinstimmende Ergebnisse übernehmen. */
    internal suspend fun refresh(
        snapshot: Map<String, Pin>,
        resolve: suspend (String, Pin) -> Resolved,
        /** Teilmenge der Titel, die der Katalog sicher noch kennt. Ohne Prüfung gilt keiner als bekannt. */
        known: suspend (Set<String>) -> Set<String> = { emptySet() },
        mayRemove: suspend () -> Boolean,
    ): Map<String, Resolved> {
        val fresh = HashMap<String, Resolved>()
        val pending = HashMap<String, Resolved>()
        suspend fun read(key: String, pin: Pin): Resolved? = try {
            resolve(key, pin)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            when {
                e.isGone -> Resolved(null)
                e.isUnauthorized || e.isNetwork -> throw e
                else -> null
            }
        } catch (_: Exception) {
            null
        }
        try {
            for ((key, old) in snapshot) {
                val result = read(key, old) ?: continue
                if (losesTracks(old.trackIds, result.pin?.trackIds)) pending[key] = result
                else fresh[key] = result
            }
            if (pending.isNotEmpty() && mayRemove()) {
                // Fehlt nur ein Teilordner, ist die Bibliothek nicht leer. Deshalb jeden Titel im Katalog prüfen,
                // und zwar vor dem zweiten Lesen: Ein zwischenzeitlich wieder eingehängtes Laufwerk
                // darf keine Löschung auslösen.
                val lost = pending.mapValues { (key, r) -> snapshot.getValue(key).trackIds.toSet() - r.pin?.trackIds.orEmpty().toSet() }
                val inCatalog = known(lost.values.flatten().toSet())
                for ((key, first) in pending) {
                    val old = snapshot.getValue(key)
                    val second = read(key, old) ?: continue
                    if (first.pin?.trackIds == second.pin?.trackIds) {
                        fresh[key] = accept(key, old, second, lost.getValue(key) - inCatalog)
                    }
                }
            }
        } catch (e: ApiException) {
            if (e.isUnauthorized) throw e
            // Bei einem Verbindungsfehler keine weiteren Anfragen. Unbestätigtes bleibt unverändert.
        }
        return fresh
    }

    /**
     * Album oder Ordner verschwunden und Titel unbekannt: Meist fehlt ein Laufwerk, daher bleibt die Liste.
     * Playlists liegen in der Datenbank, eine fehlende wurde gelöscht.
     */
    private fun accept(key: String, old: Pin, now: Resolved, unconfirmed: Set<String>): Resolved = when {
        now.pin == null && unconfirmed.isNotEmpty() && OfflineKeys.playlistId(key) == null ->
            Resolved(old, complete = false, missing = true)
        else -> now.copy(unconfirmed = unconfirmed)
    }

    /**
     * Ergebnis des Abgleichs in den aktuellen Stand übernehmen (inzwischen entfernte Listen bleiben weg).
     * [stored] = Titel mit Download. Unbestätigte davon bleiben als „ohne Liste“ auf dem Gerät.
     */
    internal fun merge(cur: OfflineIndex, fresh: Map<String, Resolved>, stored: Set<String>): OfflineIndex {
        val pins = LinkedHashMap<String, Pin>()
        val tracks = HashMap(cur.tracks)
        val folders = HashMap(cur.folders)
        val unassigned = HashSet(cur.unassigned)
        for ((key, pin) in cur.pins) {
            val r = fresh[key]
            if (r == null) {
                pins[key] = pin
                continue
            }
            unassigned += r.unconfirmed.filter { it in stored }
            if (r.pin == null) continue
            pins[key] = if (r.pin.missing == r.missing) r.pin else r.pin.copy(missing = r.missing)
            r.tracks.forEach { tracks[it.id] = it.copy(position = null) }
            OfflineKeys.folderPath(key)?.let { root ->
                if (r.complete) folders.keys.removeAll { OfflineKeys.isInFolder(it, root) }
                r.folders.forEach { folders[it.path] = it }
            }
        }
        return prune(assign(cur.copy(pins = pins, tracks = tracks, folders = folders, unassigned = unassigned)))
    }

    /** Titel und Ordner entfernen, die keine Merkliste mehr braucht. Angaben zu Titeln ohne Liste bleiben. */
    fun prune(idx: OfflineIndex): OfflineIndex {
        val needed = OfflineKeys.needed(idx.pins.values.map { it.trackIds })
        val roots = idx.pins.keys.mapNotNull { OfflineKeys.folderPath(it) }
        return idx.copy(
            tracks = idx.tracks.filterKeys { it in needed || it in idx.unassigned },
            folders = idx.folders.filterKeys { p -> roots.any { OfflineKeys.isInFolder(p, it) } },
        )
    }

    /** Alte Downloads haben teils nur den Link zum gemeinsamen Albumcover. */
    fun missingDetails(idx: OfflineIndex): List<String> = idx.unassigned.filter {
        val url = idx.tracks[it]?.coverUrl
        url == null || url.startsWith("/api/covers/a_")
    }

    /** Während der Anfrage können Titel gelöscht oder erneut einer Liste zugeordnet worden sein. */
    fun describeOrphans(idx: OfflineIndex, found: Map<String, Track>): OfflineIndex {
        val updates = mutableMapOf<String, Track>()
        for ((id, song) in found) {
            if (id !in idx.unassigned) continue
            val old = idx.tracks[id]
            if (old == null) updates[id] = song.copy(position = null)
            else if (song.coverUrl != null && song.coverUrl != old.coverUrl) {
                updates[id] = old.copy(coverUrl = song.coverUrl)
            }
        }
        return if (updates.isEmpty()) idx else idx.copy(tracks = idx.tracks + updates)
    }

    /** Titel ohne Liste auf ausdrücklichen Wunsch aufgeben. Was eine Liste braucht, bleibt unberührt. */
    fun discard(idx: OfflineIndex, ids: Set<String>): OfflineIndex =
        prune(idx.copy(unassigned = idx.unassigned - ids))

    /** Übersicht der Titel ohne Liste, nach Interpret, Album und Titelnummer. Ohne Angaben ans Ende. */
    fun orphans(idx: OfflineIndex, playable: Set<String>, bytes: (String) -> Long): List<OrphanTrack> =
        idx.unassigned.map { OrphanTrack(it, idx.tracks[it], bytes(it), it in playable) }.sortedWith(
            compareBy(
                { it.track == null },
                { (it.track?.albumArtist ?: it.track?.artist ?: "").lowercase() }, { (it.track?.album ?: "").lowercase() },
                { it.track?.discNo ?: 0 }, { it.track?.trackNo ?: 0 }, { it.track?.title?.lowercase() ?: it.id },
            ),
        )

    fun assign(index: OfflineIndex): OfflineIndex {
        if (index.unassigned.isEmpty()) return index
        val needed = OfflineKeys.needed(index.pins.values.map { it.trackIds })
        return index.copy(unassigned = index.unassigned - needed)
    }

    /** Nur Titel entfernen, deren Zuordnung geklärt ist. */
    fun plan(needed: Set<String>, existing: Map<String, Int>, unassigned: Set<String> = emptySet()): OfflinePlan {
        if (needed.isEmpty() && existing.isNotEmpty() && unassigned.isEmpty()) return OfflinePlan(removeAll = true)
        return OfflinePlan(
            add = needed.filter {
                val st = existing[it]
                st == null || st == Download.STATE_FAILED || st == Download.STATE_REMOVING
            },
            remove = existing.keys.filter { it !in needed && it !in unassigned },
            resume = needed.any { existing[it] in UNFINISHED },
        )
    }

    private val UNFINISHED = setOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)
}
