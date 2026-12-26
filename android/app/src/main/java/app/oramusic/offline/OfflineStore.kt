package app.oramusic.offline

import app.oramusic.bestEffort
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.AtomicFile
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.media3.common.C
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
import app.oramusic.data.Session
import app.oramusic.data.Track
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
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
    /** Der Server findet Album oder Ordner gerade nicht. Die Titel bleiben auf dem Geraet. */
    val missing: Boolean = false,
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
    // Downloads ohne Liste: Merkliste war unlesbar oder der Server kennt die Titel nicht mehr.
    // Sie bleiben, bis eine Liste sie wieder enthält oder der Nutzer sie löscht.
    val unassigned: Set<String> = emptySet(),
    // Bisheriges Bild pro neuer Cover-Adresse, bis der Ersatz auch offline verfügbar ist.
    @SerialName("previous_covers") val previousCovers: Map<String, String> = emptyMap(),
) {
    /** Cover einer Merkliste, sonst das ihres ersten Titels mit Cover. */
    fun coverOf(pin: Pin): String? = pin.coverUrl ?: pin.trackIds.firstNotNullOfOrNull { tracks[it]?.coverUrl }
}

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
        @androidx.annotation.OptIn(UnstableApi::class)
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
    private val indexFile = AtomicFile(File(ctx.filesDir, "offline_index.json"))
    private val dbProvider = StandaloneDatabaseProvider(ctx)

    val cache = SimpleCache(File(ctx.filesDir, "offline"), NoOpCacheEvictor(), dbProvider)
    val manager = DownloadManager(
        ctx, dbProvider, cache, OkHttpDataSource.Factory(app.mediaHttp), Executors.newFixedThreadPool(2),
    )

    /** Cover zu den gemerkten Titeln; der Client daraus zeigt sie auch ohne Netz. */
    val covers = CoverStore(File(ctx.filesDir, "offline_covers"), app.mediaHttp)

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
    private val coverRequests = Channel<Unit>(Channel.CONFLATED)
    private var syncing = false
    private var publishPending = false

    private val retries = RetryBudget()
    private var retryJob: Job? = null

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
                if (download.state == Download.STATE_COMPLETED) retries.forget(id)
                else if (download.state == Download.STATE_FAILED) scheduleRetry()
                publishSoon()
            }

            override fun onDownloadRemoved(m: DownloadManager, download: Download) {
                val id = download.request.id
                states.remove(id)
                retries.forget(id)
                if (!statesLoaded) touchedBeforeLoad += id
                publishSoon()
            }

            override fun onWaitingForRequirementsChanged(m: DownloadManager, waiting: Boolean) = publish()

            override fun onRequirementsStateChanged(m: DownloadManager, r: Requirements, notMet: Int) {
                publish()
                if (notMet == 0) {
                    requestCovers()
                    scheduleRetry(NETWORK_SETTLE_MS)
                }
            }
        })
        // Auch ein Wechsel zwischen zwei Netzen zählt (z. B. mobil → Heimnetz, in dem der Server steht)
        bestEffort {
            ctx.getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scope.launch { scheduleRetry(NETWORK_SETTLE_MS) }
                    }
                },
            )
        }
        scope.launch {
            val owner = app.sessions.session.value
            val stored = withContext(Dispatchers.IO) { readIndex() }
            val fromDb = withContext(Dispatchers.IO) { readDownloadStates() }
            for ((id, st) in fromDb) if (id !in touchedBeforeLoad) states[id] = st
            touchedBeforeLoad.clear()
            _index.value = OfflineSync.restore(stored, states.keys, owner?.serverUrl, owner?.username)
            statesLoaded = true
            publish()
            // Erst jetzt ist bekannt, welche Titel lokal vorliegen
            loaded.complete(Unit)
            requestCovers()
            // Ein neuer DownloadManager pausiert; ohne diesen Aufruf bliebe Unfertiges nach einem Neustart liegen.
            manager.resumeDownloads()
        }
        scope.launch { for (u in syncRequests) runSync() }
        // Neuer Stand (auch Abmelden): laufendes Laden abbrechen und erst danach neu abgleichen
        scope.launch { coverRequests.receiveAsFlow().collectLatest { syncCovers() } }
    }

    // ---------- Abfragen ----------

    suspend fun awaitLoaded() = loaded.await()

    fun isPinned(key: String): Boolean = key in _index.value.pins
    fun isDownloaded(id: String): Boolean = id in _downloaded.value

    /** Wie [isDownloaded], aber schon vor dem Laden des Stands verlaesslich (liest die Datenbank, nicht auf Main). */
    fun isStored(id: String): Boolean = isDownloaded(id) ||
        runCatching { manager.downloadIndex.getDownload(id)?.state == Download.STATE_COMPLETED }.getOrDefault(false)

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
        return PlaylistDetail(Playlist(id, pin.title, tracks.size, null, pin.coverUrl), tracks, offline = true)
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
                Folder(
                    path = p, name = idx.folders[p]?.name?.ifBlank { null } ?: pin.title, trackCount = pin.trackIds.size,
                    coverUrl = idx.coverOf(pin),
                )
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
        prefs.edit { putBoolean(KEY_WIFI_ONLY, on) }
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
                save(OfflineSync.prune(cur.copy(pins = LinkedHashMap(cur.pins).apply { remove(key) })))
            }
            requestSync()
        }
    }

    /** Titel ohne Liste löschen, nur auf ausdrücklichen Wunsch. Titel aus Listen werden dabei nie entfernt. */
    fun removeOrphans(ids: Set<String>) {
        scope.launch {
            loaded.await()
            indexLock.withLock {
                val cur = _index.value
                val gone = cur.unassigned.intersect(ids)
                if (gone.isEmpty()) return@withLock
                save(OfflineSync.discard(cur, gone))
                // Sofort löschen, auch ohne Verbindung zum Server
                gone.forEach { manager.removeDownload(it) }
            }
        }
    }

    /** Titel ohne Liste mit Angaben und belegtem Speicher. */
    suspend fun orphans(): List<OrphanTrack> {
        loaded.await()
        val idx = _index.value
        val done = _downloaded.value
        return withContext(Dispatchers.IO) {
            OfflineSync.orphans(idx, done) { id ->
                runCatching { cache.getCachedBytes(OfflineKeys.cacheKey(id), 0, C.LENGTH_UNSET.toLong()) }.getOrDefault(0L)
            }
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

    /**
     * Listen mit dem Server abgleichen und fehlende/fehlgeschlagene Titel (erneut) laden.
     * [manual] = ausdrücklicher Wunsch: auch Titel, deren automatische Versuche verbraucht sind.
     */
    fun requestSync(manual: Boolean = false) {
        if (manual) retries.reset()
        syncRequests.trySend(Unit)
    }

    // ---------- Automatisch erneut versuchen ----------

    private fun failedIds(): List<String> = states.filterValues { it == Download.STATE_FAILED }.keys.toList()

    /** Fehlgeschlagenes nach [waitMs] erneut laden. Ohne Angabe wächst die Pause mit jedem Versuch. */
    private fun scheduleRetry(waitMs: Long? = null) {
        val wait = retries.delayMs(failedIds())?.let { waitMs ?: it } ?: return
        if (waitMs == null && retryJob?.isActive == true) return
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(wait)
            retryJob = null // ab hier darf ein neuer Fehler wieder planen
            retryFailed()
        }
    }

    private suspend fun retryFailed() {
        loaded.await()
        // Kein Netz oder kein WLAN (je nach Einstellung): onRequirementsStateChanged meldet sich, sobald es passt
        if (manager.notMetRequirements != 0) return
        val base = app.sessions.session.value?.serverUrl ?: return
        val needed = OfflineKeys.needed(_index.value.pins.values.map { it.trackIds })
        val added = failedIds().count { it in needed && retries.take(it) && add(it, base) }
        if (added > 0) startService(foreground = false)
    }

    // ---------- Abgleich ----------

    private suspend fun runSync() {
        loaded.await()
        val session = app.sessions.session.value ?: return
        val snapshot = _index.value.pins
        if (snapshot.isNotEmpty()) {
            syncing = true
            publish()
            try {
                val fresh = OfflineSync.refresh(snapshot, ::resolve, { app.api.lookupTracks(it).tracks.keys }) {
                    app.api.libraryStatus().allowsOfflineRemoval
                }
                if (fresh.isNotEmpty()) indexLock.withLock {
                    if (!session.sameAccount(app.sessions.session.value)) return
                    val current = _index.value
                    val applicable = fresh.filterKeys { current.pins[it] === snapshot[it] }
                    if (applicable.isNotEmpty()) save(OfflineSync.merge(current, applicable, states.keys))
                }
            } catch (_: ApiException) {
                return // Sitzung abgelaufen, vorherige Zuordnungen behalten
            } finally {
                syncing = false
                publish()
            }
        }
        if (!session.sameAccount(app.sessions.session.value)) return
        reconcile()
        describeOrphans(session)
    }

    /** Auch für ältere Downloads ohne Liste fehlende Titelbilder ergänzen. */
    private suspend fun describeOrphans(session: Session) {
        val unknown = OfflineSync.missingDetails(_index.value)
        if (unknown.isEmpty()) return
        val found = try {
            app.api.lookupTracks(unknown).tracks
        } catch (_: ApiException) {
            return
        }
        if (found.isEmpty()) return
        indexLock.withLock {
            if (!session.sameAccount(app.sessions.session.value)) return
            val cur = _index.value
            val updated = OfflineSync.describeOrphans(cur, found)
            if (updated !== cur) save(updated)
        }
    }

    private fun requestCovers() {
        coverRequests.trySend(Unit)
    }

    /** Cover der gemerkten Titel nachladen (gleiche Bedingungen wie Downloads, z. B. WLAN) und nicht mehr gebrauchte loeschen. */
    private suspend fun syncCovers() {
        loaded.await()
        val idx = _index.value
        val base = idx.serverUrl ?: app.sessions.session.value?.serverUrl
        bestEffort {
            val needed = withContext(Dispatchers.Default) { CoverStore.needed(idx) }
            covers.sync(base, needed, idx.previousCovers) {
                manager.notMetRequirements == 0 && app.sessions.session.value?.serverUrl == base
            }
        }
        publish()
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
                if (!first && e.isGone) continue else throw e
            }
            first = false
            val t = d.tracks.filter { OfflineKeys.isTrackId(it.id) }
            val p = d.path.ifEmpty { path }.trim('/')
            snaps += FolderSnap(p, d.name, d.parent, d.folders, t.map { it.id })
            tracks += t
            d.folders.asReversed().forEach { stack.addFirst(it.path) }
        }
        val complete = stack.isEmpty()
        val ids = OfflineSync.folderIds(old.trackIds, tracks.map { it.id }, complete)
        val title = snaps.firstOrNull()?.name?.ifBlank { null } ?: old.title
        // Ein geaendertes Bild hat eine neue Adresse, die beim Merken bekannte kann veraltet sein
        val cover = tracks.firstNotNullOfOrNull { it.coverUrl } ?: old.coverUrl
        return Resolved(Pin(title, "Ordner", cover, ids), tracks, snaps, complete)
    }

    /** Downloads an die Merklisten anpassen: fehlende hinzufuegen, ueberzaehlige entfernen. */
    private suspend fun reconcile() {
        val existing = HashMap(withContext(Dispatchers.IO) { readDownloadStates() })
        val needed = OfflineKeys.needed(_index.value.pins.values.map { it.trackIds })
        existing.putAll(states)
        val plan = OfflineSync.plan(needed, existing, _index.value.unassigned)
        if (plan.removeAll) {
            removeAll()
            return
        }
        // Direkt an den DownloadManager und den Dienst nur einmal starten (nicht einmal je Titel)
        plan.remove.forEach { manager.removeDownload(it) }
        val added = app.sessions.session.value?.serverUrl?.let { base ->
            plan.add.count { (existing[it] != Download.STATE_FAILED || retries.take(it)) && add(it, base) }
        } ?: 0
        if (added > 0 || plan.resume) startService(foreground = added > 0)
    }

    private fun add(id: String, base: String): Boolean {
        val url = ServerUrl.resolve(base, "/api/tracks/$id/stream") ?: return false
        manager.addDownload(
            DownloadRequest.Builder(id, url.toUri()).setCustomCacheKey(OfflineKeys.cacheKey(id)).build(),
        )
        return true
    }

    /**
     * Dienst starten, damit Downloads auch bei geschlossener App weiterlaufen. Neue Downloads zeigen sofort
     * die Benachrichtigung, fortgesetzte erst, wenn wirklich geladen wird (z. B. nicht beim Warten auf WLAN).
     * Ist der Start gerade nicht erlaubt (App im Hintergrund), laden sie ohne Dienst, solange die App laeuft.
     */
    private fun startService(foreground: Boolean) {
        bestEffort {
            if (foreground) {
                DownloadService.startForeground(ctx, OfflineDownloadService::class.java)
            } else {
                DownloadService.start(ctx, OfflineDownloadService::class.java)
            }
        }
    }

    private fun removeAll() {
        runCatching { DownloadService.sendRemoveAllDownloads(ctx, OfflineDownloadService::class.java, false) }
            .onFailure { manager.removeAllDownloads() }
    }

    // ---------- Zustand ----------

    /** Viele Download-Meldungen kurz hintereinander zu einer Aktualisierung zusammenfassen. */
    private fun publishSoon() {
        if (publishPending) return
        publishPending = true
        scope.launch {
            delay(PUBLISH_DELAY_MS)
            publishPending = false
            publish()
        }
    }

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
            bytes = runCatching { cache.cacheSpace }.getOrDefault(0L) + covers.bytes,
            syncing = syncing,
        )
    }

    private suspend fun save(idx: OfflineIndex) {
        val previous = _index.value
        val updated = withContext(Dispatchers.IO) { covers.keepPrevious(previous, OfflineSync.assign(idx)) }
        _index.value = updated
        withContext(Dispatchers.IO) { writeIndex(updated) }
        publish()
        requestCovers()
    }

    /** AtomicFile zuerst selbst eine Sicherung wiederherstellen lassen. */
    private fun readIndex(): OfflineIndex? = runCatching {
        app.api.json.decodeFromString(OfflineIndex.serializer(), indexFile.readFully().decodeToString())
    }.getOrNull()

    /** Atomar schreiben (mit fsync): Ein Absturz mittendrin laesst den alten Stand stehen. */
    private fun writeIndex(idx: OfflineIndex) {
        val bytes = app.api.json.encodeToString(OfflineIndex.serializer(), idx).encodeToByteArray()
        try {
            val out = indexFile.startWrite()
            try {
                out.write(bytes)
                indexFile.finishWrite(out)
            } catch (e: IOException) {
                indexFile.failWrite(out)
            }
        } catch (e: IOException) {
            // Speicher voll o. ae.: der letzte gespeicherte Stand bleibt gueltig
        }
    }

    private fun readDownloadStates(): Map<String, Int> {
        val out = HashMap<String, Int>()
        bestEffort {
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
        /** Nach Netzrückkehr kurz warten, bis DNS und Route stehen. */
        private const val NETWORK_SETTLE_MS = 5_000L
        private const val KEY_WIFI_ONLY = "wifi_only"
        private const val PUBLISH_DELAY_MS = 100L
        private const val MAX_FOLDERS = 2_000
        private const val MAX_TRACKS = 20_000
    }
}
