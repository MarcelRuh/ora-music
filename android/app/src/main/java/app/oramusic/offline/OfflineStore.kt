package app.oramusic.offline

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import app.oramusic.OraApp
import app.oramusic.data.Album
import app.oramusic.data.AlbumDetail
import app.oramusic.data.ApiException
import app.oramusic.data.Folder
import app.oramusic.data.FolderDetail
import app.oramusic.data.Playlist
import app.oramusic.data.PlaylistDetail
import app.oramusic.data.ServerUrl
import app.oramusic.data.Track
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Eine Merkliste, die offline verfuegbar sein soll (Favoriten, Playlist, Album oder Ordner). */
@Serializable
data class Pin(
    val title: String,
    val subtitle: String? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("track_ids") val trackIds: List<String> = emptyList(),
)

/** Gespeicherter Stand eines Ordners, damit gemerkte Ordner auch ohne Netz durchsucht werden koennen. */
@Serializable
data class FolderSnap(
    val path: String,
    val name: String = "",
    val parent: String? = null,
    val folders: List<Folder> = emptyList(),
    @SerialName("track_ids") val trackIds: List<String> = emptyList(),
)

@Serializable
data class OfflineIndex(
    @SerialName("server_url") val serverUrl: String? = null,
    val username: String? = null,
    val pins: Map<String, Pin> = emptyMap(),
    val tracks: Map<String, Track> = emptyMap(),
    val folders: Map<String, FolderSnap> = emptyMap(),
)

/** Gesamtstand fuer die Anzeige. waiting = nicht erfuellte Bedingungen (Requirements-Flags), 0 = laeuft. */
data class OfflineStatus(
    val total: Int = 0,
    val done: Int = 0,
    val failed: Int = 0,
    val waiting: Int = 0,
    val bytes: Long = 0,
    val syncing: Boolean = false,
) {
    val waitingText: String?
        get() = when {
            waiting and Requirements.NETWORK_UNMETERED != 0 -> "Wartet auf WLAN"
            waiting and Requirements.NETWORK != 0 -> "Wartet auf Netz"
            waiting and Requirements.DEVICE_STORAGE_NOT_LOW != 0 -> "Speicher fast voll"
            waiting != 0 -> "Wartet"
            else -> null
        }
}

data class PinProgress(val done: Int, val total: Int) {
    val complete: Boolean get() = total > 0 && done >= total
}

/**
 * Offline-Speicher: laedt die Titel gemerkter Listen in einen privaten Cache der App.
 * Der Player liest immer zuerst aus diesem Cache (siehe PlaybackService), dadurch spielen
 * App, Android Auto und Sperrbildschirm automatisch die lokale Kopie.
 *
 * Nur eine Instanz pro Prozess (SimpleCache sperrt sein Verzeichnis); alle Aufrufe vom Main-Thread.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class OfflineStore(private val app: OraApp) {
    private val ctx: Context = app.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = ctx.getSharedPreferences("offline", Context.MODE_PRIVATE)
    private val indexFile = File(ctx.filesDir, "offline_index.json")
    private val dbProvider = StandaloneDatabaseProvider(ctx)

    val cache = SimpleCache(File(ctx.filesDir, "offline"), NoOpCacheEvictor(), dbProvider)
    val manager = DownloadManager(
        ctx, dbProvider, cache, OkHttpDataSource.Factory(app.mediaHttp), Executors.newFixedThreadPool(2),
    )

    private val _wifiOnly = MutableStateFlow(prefs.getBoolean(KEY_WIFI_ONLY, true))
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    private val _index = MutableStateFlow(OfflineIndex())
    val index: StateFlow<OfflineIndex> = _index.asStateFlow()

    private val _downloaded = MutableStateFlow<Set<String>>(emptySet())
    /** IDs der vollstaendig heruntergeladenen Titel. */
    val downloaded: StateFlow<Set<String>> = _downloaded.asStateFlow()

    private val _status = MutableStateFlow(OfflineStatus())
    val status: StateFlow<OfflineStatus> = _status.asStateFlow()

    private val loaded = CompletableDeferred<Unit>()
    private val indexLock = Mutex()
    private val syncRequests = Channel<Unit>(Channel.CONFLATED)
    private var syncing = false

    // Zustand je Titel (Download.STATE_*), nur auf Main veraendert
    private val states = HashMap<String, Int>()
    private val touchedBeforeLoad = HashSet<String>()
    private var statesLoaded = false

    init {
        manager.maxParallelDownloads = 2
        manager.requirements = requirementsFor(_wifiOnly.value)
        manager.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(m: DownloadManager, download: Download, finalException: Exception?) {
                val id = download.request.id
                states[id] = download.state
                if (!statesLoaded) touchedBeforeLoad += id
                publish()
            }

            override fun onDownloadRemoved(m: DownloadManager, download: Download) {
                val id = download.request.id
                states.remove(id)
                if (!statesLoaded) touchedBeforeLoad += id
                publish()
            }

            override fun onWaitingForRequirementsChanged(m: DownloadManager, waiting: Boolean) = publish()

            override fun onRequirementsStateChanged(m: DownloadManager, r: Requirements, notMet: Int) = publish()
        })
        scope.launch {
            _index.value = withContext(Dispatchers.IO) { readIndex() }
            loaded.complete(Unit)
            val fromDb = withContext(Dispatchers.IO) { readDownloadStates() }
            for ((id, st) in fromDb) if (id !in touchedBeforeLoad) states[id] = st
            touchedBeforeLoad.clear()
            statesLoaded = true
            publish()
        }
        scope.launch { for (u in syncRequests) runSync() }
    }

    // ---------- Abfragen ----------

    suspend fun awaitLoaded() = loaded.await()

    fun isPinned(key: String): Boolean = key in _index.value.pins
    fun isDownloaded(id: String): Boolean = id in _downloaded.value
    fun track(id: String): Track? = _index.value.tracks[id]

    fun progress(key: String, done: Set<String> = _downloaded.value): PinProgress {
        val ids = _index.value.pins[key]?.trackIds.orEmpty()
        return PinProgress(ids.count { it in done }, ids.size)
    }

    /** Alle Titel einer Merkliste (bekannte Metadaten), in Listenreihenfolge. */
    fun tracksOf(key: String): List<Track> {
        val idx = _index.value
        return idx.pins[key]?.trackIds.orEmpty().mapNotNull { idx.tracks[it] }
    }

    /** Nur die bereits heruntergeladenen Titel – fuer die Wiedergabe ohne Netz. */
    fun playable(tracks: List<Track>): List<Track> {
        val done = _downloaded.value
        return tracks.filter { it.id in done }
    }

    fun favorites(): List<Track>? =
        if (isPinned(OfflineKeys.FAVORITES)) tracksOf(OfflineKeys.FAVORITES).map { it.copy(favorite = true) } else null

    fun playlist(id: String): PlaylistDetail? {
        val key = OfflineKeys.playlist(id)
        val pin = _index.value.pins[key] ?: return null
        val tracks = tracksOf(key).mapIndexed { i, t -> t.copy(position = i) }
        return PlaylistDetail(Playlist(id, pin.title, tracks.size, null, pin.coverUrl), tracks)
    }

    /** Album aus einer Merkliste – sonst aus gespeicherten Titeln dieses Albums (z. B. aus Favoriten). */
    fun album(id: String): AlbumDetail? {
        val idx = _index.value
        val pin = idx.pins[OfflineKeys.album(id)]
        if (pin != null) {
            val tracks = tracksOf(OfflineKeys.album(id))
            return AlbumDetail(Album(id, pin.title, pin.subtitle, null, tracks.size, null, pin.coverUrl), tracks)
        }
        val tracks = idx.tracks.values.filter { it.albumId == id }
            .sortedWith(compareBy({ it.discNo ?: 0 }, { it.trackNo ?: 0 }, { it.title }))
        if (tracks.isEmpty()) return null
        val first = tracks.first()
        return AlbumDetail(
            Album(id, first.album ?: "Album", first.albumArtist ?: first.artist, first.year, tracks.size, null, first.coverUrl),
            tracks,
        )
    }

    /** Gespeicherter Ordner (nur innerhalb gemerkter Ordner). */
    fun folder(path: String): FolderDetail? {
        val idx = _index.value
        val snap = idx.folders[path.trim('/')] ?: return null
        return FolderDetail(
            path = snap.path,
            name = snap.name,
            parent = snap.parent,
            folders = snap.folders.filter { it.path.trim('/') in idx.folders },
            tracks = snap.trackIds.mapNotNull { idx.tracks[it] },
        )
    }

    /** Musikordner ohne Netz: die gemerkten Ordner (null = keine). */
    fun rootFolder(): FolderDetail? {
        val idx = _index.value
        val roots = idx.pins.entries.mapNotNull { (key, pin) ->
            OfflineKeys.folderPath(key)?.let { p ->
                Folder(path = p, name = idx.folders[p]?.name?.ifBlank { null } ?: pin.title, trackCount = pin.trackIds.size)
            }
        }
        if (roots.isEmpty()) return null
        return FolderDetail(path = "", name = "", parent = null, folders = roots.sortedBy { it.name.lowercase() })
    }

    /** Gemerkte Playlists. */
    fun playlists(): List<Playlist> = _index.value.pins.mapNotNull { (key, pin) ->
        OfflineKeys.playlistId(key)?.let { Playlist(it, pin.title, pin.trackIds.size, null, pin.coverUrl) }
    }

    /** Alle heruntergeladenen Titel, nach Interpret, Album und Titelnummer. */
    fun downloadedTracks(): List<Track> {
        val done = _downloaded.value
        return _index.value.tracks.values.filter { it.id in done }.sortedWith(
            compareBy(
                { (it.albumArtist ?: it.artist ?: "").lowercase() }, { (it.album ?: "").lowercase() },
                { it.discNo ?: 0 }, { it.trackNo ?: 0 }, { it.title.lowercase() },
            ),
        )
    }

    /** Alben aller heruntergeladenen Titel. */
    fun albums(): List<Album> {
        val idx = _index.value
        val done = _downloaded.value
        return idx.tracks.values.filter { it.id in done && it.albumId != null }.groupBy { it.albumId!! }
            .map { (id, ts) ->
                val pin = idx.pins[OfflineKeys.album(id)]
                val f = ts.minWith(compareBy({ it.discNo ?: 0 }, { it.trackNo ?: 0 }))
                Album(
                    id, pin?.title ?: f.album ?: "Album", pin?.subtitle ?: f.albumArtist ?: f.artist,
                    f.year, ts.size, null, pin?.coverUrl ?: f.coverUrl,
                )
            }
            .sortedWith(compareBy({ it.artist?.lowercase() ?: "" }, { it.title.lowercase() }))
    }

    // ---------- Aendern ----------

    fun setWifiOnly(on: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY, on).apply()
        _wifiOnly.value = on
        manager.requirements = requirementsFor(on)
        publish()
    }

    /**
     * Merkt eine Liste fuer offline. [tracks] = gerade sichtbare Titel (Downloads starten sofort),
     * die vollstaendige Liste holt der anschliessende Abgleich.
     */
    fun pin(key: String, title: String, subtitle: String? = null, coverUrl: String? = null, tracks: List<Track> = emptyList()) {
        scope.launch {
            loaded.await()
            val valid = tracks.filter { OfflineKeys.isTrackId(it.id) }
            indexLock.withLock {
                val cur = _index.value
                val pins = LinkedHashMap(cur.pins)
                pins[key] = Pin(title, subtitle, coverUrl, valid.map { it.id }.distinct())
                val known = HashMap(cur.tracks)
                valid.forEach { known[it.id] = it.copy(position = null) }
                val s = app.sessions.session.value
                save(
                    cur.copy(
                        serverUrl = cur.serverUrl ?: s?.serverUrl,
                        username = cur.username ?: s?.username,
                        pins = pins,
                        tracks = known,
                    ),
                )
            }
            requestSync()
        }
    }

    fun unpin(key: String) {
        scope.launch {
            loaded.await()
            indexLock.withLock {
                val cur = _index.value
                if (key !in cur.pins) return@withLock
                save(prune(cur.copy(pins = LinkedHashMap(cur.pins).apply { remove(key) })))
            }
            requestSync()
        }
    }

    /** Neu anmelden: bei anderem Server oder Benutzer wird der Offline-Speicher geleert. */
    fun onLogin(serverUrl: String, username: String) {
        scope.launch {
            loaded.await()
            var wipe = false
            indexLock.withLock {
                val cur = _index.value
                val other = cur.serverUrl != null &&
                    (cur.serverUrl != serverUrl || !cur.username.equals(username, ignoreCase = true))
                if (other) {
                    wipe = true
                    save(OfflineIndex(serverUrl, username))
                } else if (cur.serverUrl == null) {
                    save(cur.copy(serverUrl = serverUrl, username = username))
                }
            }
            if (wipe) removeAll()
            requestSync()
        }
    }

    /** Abmelden: alle Downloads und gemerkten Listen loeschen. */
    fun clear() {
        scope.launch {
            loaded.await()
            indexLock.withLock { save(OfflineIndex()) }
            removeAll()
        }
    }

    /** Listen mit dem Server abgleichen und fehlende/fehlgeschlagene Titel (erneut) laden. */
    fun requestSync() {
        syncRequests.trySend(Unit)
    }

    // ---------- Abgleich ----------

    private class Resolved(val pin: Pin?, val tracks: List<Track> = emptyList(), val folders: List<FolderSnap> = emptyList())

    private suspend fun runSync() {
        loaded.await()
        if (app.sessions.session.value == null) return
        val snapshot = _index.value.pins
        if (snapshot.isNotEmpty()) {
            syncing = true
            publish()
            try {
                val fresh = HashMap<String, Resolved>()
                for ((key, old) in snapshot) {
                    try {
                        fresh[key] = resolve(key, old)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ApiException) {
                        when {
                            e.isUnauthorized -> return // Sitzung abgelaufen: nichts aendern
                            e.isNetwork -> break // kein Netz: alte Daten behalten
                            e.status == 404 || e.status == 422 -> fresh[key] = Resolved(null) // geloescht
                        }
                    } catch (e: Exception) {
                        // unerwartete Antwort: alte Daten dieser Liste behalten
                    }
                }
                if (fresh.isNotEmpty()) indexLock.withLock { save(merge(_index.value, fresh)) }
            } finally {
                syncing = false
                publish()
            }
        }
        reconcile()
    }

    private suspend fun resolve(key: String, old: Pin): Resolved {
        val api = app.api
        if (key == OfflineKeys.FAVORITES) {
            val t = api.favorites().filter { OfflineKeys.isTrackId(it.id) }
            return Resolved(Pin("Favoriten", null, null, t.map { it.id }.distinct()), t)
        }
        OfflineKeys.playlistId(key)?.let { id ->
            val d = api.playlist(id)
            val t = d.tracks.filter { OfflineKeys.isTrackId(it.id) }
            return Resolved(Pin(d.playlist.name, "Playlist", d.playlist.coverUrl, t.map { it.id }.distinct()), t)
        }
        OfflineKeys.albumId(key)?.let { id ->
            val d = api.album(id)
            val t = d.tracks.filter { OfflineKeys.isTrackId(it.id) }
            return Resolved(Pin(d.album.title, d.album.artist, d.album.coverUrl, t.map { it.id }.distinct()), t)
        }
        OfflineKeys.folderPath(key)?.let { root -> return walkFolder(root, old) }
        return Resolved(old)
    }

    /** Ordner mit allen Unterordnern einlesen (Reihenfolge wie in der Ordneransicht). */
    private suspend fun walkFolder(root: String, old: Pin): Resolved {
        val snaps = ArrayList<FolderSnap>()
        val tracks = ArrayList<Track>()
        val stack = ArrayDeque<String>().apply { add(root) }
        var first = true
        while (stack.isNotEmpty() && snaps.size < MAX_FOLDERS && tracks.size < MAX_TRACKS) {
            val path = stack.removeFirst()
            val d = try {
                app.api.folder(path)
            } catch (e: ApiException) {
                if (!first && (e.status == 404 || e.status == 422)) continue else throw e
            }
            first = false
            val t = d.tracks.filter { OfflineKeys.isTrackId(it.id) }
            val p = d.path.ifEmpty { path }.trim('/')
            snaps += FolderSnap(p, d.name, d.parent, d.folders, t.map { it.id })
            tracks += t
            d.folders.asReversed().forEach { stack.addFirst(it.path) }
        }
        val title = snaps.firstOrNull()?.name?.ifBlank { null } ?: old.title
        return Resolved(Pin(title, "Ordner", old.coverUrl, tracks.map { it.id }.distinct()), tracks, snaps)
    }

    /** Ergebnis des Abgleichs in den aktuellen Stand uebernehmen (inzwischen entfernte Listen bleiben weg). */
    private fun merge(cur: OfflineIndex, fresh: Map<String, Resolved>): OfflineIndex {
        val pins = LinkedHashMap<String, Pin>()
        val tracks = HashMap(cur.tracks)
        val folders = HashMap(cur.folders)
        for ((key, pin) in cur.pins) {
            val r = fresh[key]
            when {
                r == null -> pins[key] = pin
                r.pin == null -> Unit
                else -> {
                    pins[key] = r.pin
                    r.tracks.forEach { tracks[it.id] = it.copy(position = null) }
                    OfflineKeys.folderPath(key)?.let { root ->
                        folders.keys.removeAll { OfflineKeys.isInFolder(it, root) }
                        r.folders.forEach { folders[it.path] = it }
                    }
                }
            }
        }
        return prune(cur.copy(pins = pins, tracks = tracks, folders = folders))
    }

    /** Titel und Ordner entfernen, die keine Merkliste mehr braucht. */
    private fun prune(idx: OfflineIndex): OfflineIndex {
        val needed = OfflineKeys.needed(idx.pins.values.map { it.trackIds })
        val roots = idx.pins.keys.mapNotNull { OfflineKeys.folderPath(it) }
        return idx.copy(
            tracks = idx.tracks.filterKeys { it in needed },
            folders = idx.folders.filterKeys { p -> roots.any { OfflineKeys.isInFolder(p, it) } },
        )
    }

    /** Downloads an die Merklisten anpassen: fehlende hinzufuegen, ueberzaehlige entfernen. */
    private suspend fun reconcile() {
        val needed = OfflineKeys.needed(_index.value.pins.values.map { it.trackIds })
        val existing = HashMap(withContext(Dispatchers.IO) { readDownloadStates() })
        existing.putAll(states)
        val base = app.sessions.session.value?.serverUrl
        if (needed.isEmpty() && existing.isNotEmpty()) {
            removeAll()
            return
        }
        if (base != null) {
            for (id in needed) {
                val st = existing[id]
                if (st == null || st == Download.STATE_FAILED || st == Download.STATE_REMOVING) add(id, base)
            }
        }
        for (id in existing.keys) if (id !in needed) remove(id)
    }

    private fun add(id: String, base: String) {
        val url = ServerUrl.resolve(base, "/api/tracks/$id/stream") ?: return
        val req = DownloadRequest.Builder(id, Uri.parse(url)).setCustomCacheKey(OfflineKeys.cacheKey(id)).build()
        // Im Vordergrund starten (Fehler wird hier sofort gemeldet, z. B. wenn die App im Hintergrund ist);
        // dann laedt der DownloadManager eben ohne Dienst, solange die App laeuft.
        runCatching { DownloadService.sendAddDownload(ctx, OfflineDownloadService::class.java, req, true) }
            .onFailure { manager.addDownload(req) }
    }

    private fun remove(id: String) {
        runCatching { DownloadService.sendRemoveDownload(ctx, OfflineDownloadService::class.java, id, false) }
            .onFailure { manager.removeDownload(id) }
    }

    private fun removeAll() {
        runCatching { DownloadService.sendRemoveAllDownloads(ctx, OfflineDownloadService::class.java, false) }
            .onFailure { manager.removeAllDownloads() }
    }

    // ---------- Zustand ----------

    private fun publish() {
        val done = HashSet<String>()
        var failed = 0
        val needed = OfflineKeys.needed(_index.value.pins.values.map { it.trackIds })
        for ((id, st) in states) {
            if (st == Download.STATE_COMPLETED) done += id
            if (st == Download.STATE_FAILED && id in needed) failed++
        }
        if (done != _downloaded.value) _downloaded.value = done
        _status.value = OfflineStatus(
            total = needed.size,
            done = needed.count { it in done },
            failed = failed,
            waiting = if (manager.isWaitingForRequirements) manager.notMetRequirements else 0,
            bytes = runCatching { cache.cacheSpace }.getOrDefault(0L),
            syncing = syncing,
        )
    }

    private suspend fun save(idx: OfflineIndex) {
        _index.value = idx
        withContext(Dispatchers.IO) { writeIndex(idx) }
        publish()
    }

    private fun readIndex(): OfflineIndex = runCatching {
        if (indexFile.exists()) app.api.json.decodeFromString(OfflineIndex.serializer(), indexFile.readText()) else OfflineIndex()
    }.getOrDefault(OfflineIndex())

    private fun writeIndex(idx: OfflineIndex) {
        runCatching {
            val tmp = File(indexFile.parentFile, indexFile.name + ".tmp")
            tmp.writeText(app.api.json.encodeToString(OfflineIndex.serializer(), idx))
            if (!tmp.renameTo(indexFile)) {
                indexFile.delete()
                tmp.renameTo(indexFile)
            }
        }
    }

    private fun readDownloadStates(): Map<String, Int> {
        val out = HashMap<String, Int>()
        runCatching {
            manager.downloadIndex.getDownloads().use { c ->
                while (c.moveToNext()) out[c.download.request.id] = c.download.state
            }
        }
        return out
    }

    private fun requirementsFor(wifiOnly: Boolean) = Requirements(
        (if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK) or Requirements.DEVICE_STORAGE_NOT_LOW,
    )

    companion object {
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val MAX_FOLDERS = 2_000
        private const val MAX_TRACKS = 20_000
    }
}
