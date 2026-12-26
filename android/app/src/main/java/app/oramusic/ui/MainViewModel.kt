package app.oramusic.ui

import app.oramusic.bestEffort
import android.app.Application
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.oramusic.BuildConfig
import app.oramusic.OraApp
import app.oramusic.data.Album
import app.oramusic.data.AlbumDetail
import app.oramusic.data.ApiException
import app.oramusic.data.FolderDetail
import app.oramusic.data.ListenStats
import app.oramusic.data.MixMode
import app.oramusic.data.PlayerState
import app.oramusic.data.Playlist
import app.oramusic.data.PlaylistDetail
import app.oramusic.data.SearchResult
import app.oramusic.data.ServerInfo
import app.oramusic.update.AppUpdater
import app.oramusic.data.ServerUrl
import app.oramusic.data.Session
import app.oramusic.data.Target
import app.oramusic.data.Track
import app.oramusic.offline.OfflineIndex
import app.oramusic.offline.OfflineKeys
import app.oramusic.offline.OfflineStatus
import app.oramusic.offline.OrphanTrack
import app.oramusic.playback.DataSaver
import app.oramusic.playback.DeviceLabel
import app.oramusic.playback.HandoffPolicy
import app.oramusic.playback.PlaybackService
import app.oramusic.playback.QueueLogic
import app.oramusic.playback.Sleep
import app.oramusic.playback.toMediaItem
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.media3.common.util.Util

/** Anzeige fuer Downloads, deren Angaben verloren gingen. */
const val UNKNOWN_TITLE = "Unbekannter Titel"

/** Was der Player-Bildschirm anzeigt – egal ob Handy oder Server spielt. */
data class NowPlaying(
    val available: Boolean = true,
    val unavailableReason: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val coverUrl: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val error: String? = null,
    /** Zufallswiedergabe aktiv. */
    val shuffle: Boolean = false,
    /** Wiederholen: "off", "all" oder "one". */
    val repeat: String = "off",
    /** ID des aktuellen Titels (fuer das Herz im Player). */
    val trackId: String? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val ora = application as OraApp
    private val api = ora.api

    val session: StateFlow<Session?> = ora.sessions.session
    val target: StateFlow<Target> = ora.sessions.target
    val lastServerUrl get() = ora.sessions.lastServerUrl
    val lastUsername get() = ora.sessions.lastUsername

    /** Cover zu Downloads aus dem Offline-Speicher, sonst ueber denselben Client wie Streams (Token nur fuer den eigenen Server). */
    val imageLoader: ImageLoader = ImageLoader.Builder(application).okHttpClient(ora.offline.covers.client).crossfade(true).build()

    val info = MutableStateFlow<ServerInfo?>(null)
    val connectionError = MutableStateFlow<String?>(null)
    val loginError = MutableStateFlow<String?>(null)
    val loginBusy = MutableStateFlow(false)

    val albums = MutableStateFlow<List<Album>>(emptyList())
    val libraryLoading = MutableStateFlow(false)
    /** Die Bibliothek wird gerade neu eingelesen. */
    val rescanning = MutableStateFlow(false)
    val albumDetail = MutableStateFlow<AlbumDetail?>(null)
    val albumError = MutableStateFlow<String?>(null)
    val folderDetail = MutableStateFlow<FolderDetail?>(null)
    val folderError = MutableStateFlow<String?>(null)
    val search = MutableStateFlow<SearchResult?>(null)
    val searching = MutableStateFlow(false)
    val searchError = MutableStateFlow<String?>(null)

    /** IDs aller Favoriten (Herz) – Quelle fuer alle Listen. */
    val favoriteIds = MutableStateFlow<Set<String>>(emptySet())
    val favorites = MutableStateFlow<List<Track>>(emptyList())
    val playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlistDetail = MutableStateFlow<PlaylistDetail?>(null)
    val playlistError = MutableStateFlow<String?>(null)
    /** Kurze Rueckmeldung (z. B. "Zur Playlist hinzugefuegt"). */
    val message = MutableStateFlow<String?>(null)

    // ---------------- Offline ----------------
    /** Server gerade nicht erreichbar – Listen zeigen die heruntergeladene Musik. */
    val offlineMode = MutableStateFlow(false)
    val downloaded: StateFlow<Set<String>> = ora.offline.downloaded
    val offlineStatus: StateFlow<OfflineStatus> = ora.offline.status
    val offlineIndex: StateFlow<OfflineIndex> = ora.offline.index
    val wifiOnly: StateFlow<Boolean> = ora.offline.wifiOnly

    /** Heruntergeladene Titel ohne Liste (null = wird noch ermittelt). */
    @kotlin.OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val orphans: StateFlow<List<OrphanTrack>?> =
        combine(offlineIndex, downloaded) { index, done ->
            // Nur neu ermitteln, wenn sich an diesen Titeln etwas aendert, nicht bei jedem fertigen Download
            index.unassigned.associateWith { index.tracks[it] to (it in done) }
        }.distinctUntilChanged()
            .mapLatest { if (it.isEmpty()) emptyList() else ora.offline.orphans() }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    // ---------------- Wiedergabe (Lautstaerke angleichen, Datensparmodus) ----------------
    val home = MutableStateFlow<HomeView?>(null)
    val statsPeriod = MutableStateFlow(StatsPeriod.current(monthly = true))
    val stats = MutableStateFlow<ListenStats?>(null)
    val statsError = MutableStateFlow<String?>(null)
    val mixBusy = MutableStateFlow(false)
    /** Auf einem anderen Gerät zuletzt gehört; erst ein Tippen übernimmt es. */
    val handoffOffer = MutableStateFlow<HandoffOffer?>(null)
    val handoffBusy = MutableStateFlow(false)
    /** Warteschlange dieses Geräts, nur gefüllt, solange sie angezeigt wird. */
    val queue = MutableStateFlow<List<QueueEntry>>(emptyList())
    val queueIndex = MutableStateFlow(-1)

    val sleep: StateFlow<Sleep?> = ora.sleep.state
    val crossfade: StateFlow<Int> = ora.playbackPrefs.crossfade
    val normalize: StateFlow<Boolean> = ora.playbackPrefs.normalize
    val dataSaver: StateFlow<DataSaver> = ora.playbackPrefs.dataSaver
    val saverKbps: StateFlow<Int> = ora.playbackPrefs.kbps

    val local = MutableStateFlow(NowPlaying())
    val server = MutableStateFlow(NowPlaying(available = false))
    private var serverState: PlayerState? = null


    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null
    /** Verbindung zum Player steht (null = fehlgeschlagen) – direkt nach dem Start noch offen. */
    private val controllerReady = CompletableDeferred<MediaController?>()

    // Je Ansicht nur die neueste Anfrage: eine langsame aeltere Antwort darf sie nicht ueberschreiben
    private var albumJob: Job? = null
    private var folderJob: Job? = null
    private var playlistJob: Job? = null
    private var searchJob: Job? = null
    private var refreshJob: Job? = null
    private var homeJob: Job? = null
    private var statsJob: Job? = null
    private var handoffJob: Job? = null
    private var handoffDismissed: String? = null
    private var queueShown = false
    private val queueKeys = QueueKeys()
    /** Zuletzt geoeffnetes Album und zuletzt geoeffnete Playlist (auch waehrend sie noch laden). */
    private var albumId: String? = null
    private var playlistId: String? = null
    private val offlineViews = OfflineViews()
    private var lastQuery = ""
    /** Zuletzt geoeffneter Ordner (auch waehrend er noch laedt). */
    private var folderPath: String? = null
    /** Stand der Bibliothek auf dem Server beim letzten Laden; null = noch unbekannt. */
    private var libraryStamp: String? = null
    private val playlistEditor = PlaylistEditor(playlistDetail, { guard(block = it) }, ::reloadPlaylist)
    private val favoriteToggles = FavoriteToggles(
        favoriteIds, favorites,
        send = { id, on -> guard { api.setFavorite(id, on) } },
        fetch = {
            var fresh: List<Track>? = null
            bestEffort { fresh = api.favorites() }
            fresh
        },
    )
    private var foreground = false
    private var pollJob: Job? = null

    /** Netz wieder da, waehrend die App offen ist: von selbst neu verbinden. */
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            viewModelScope.launch {
                delay(1_000) // Direkt nach dem Wechsel klappt die Namensaufloesung oft noch nicht
                if (foreground && offlineMode.value && session.value != null) refreshAll()
            }
        }
    }

    init {
        bestEffort { connectivity()?.registerDefaultNetworkCallback(networkCallback) }
        connectController()
        if (session.value != null) refreshAll()
    }

    fun base(): String? = session.value?.serverUrl
    fun cover(path: String?): String? = base()?.let { ServerUrl.resolve(it, path) }

    // ---------------- Anmeldung ----------------

    fun login(urlInput: String, user: String, password: String) {
        val url = ServerUrl.normalize(urlInput)
        if (url == null) { loginError.value = "Bitte eine gültige Server-Adresse eingeben, z. B. https://musik.example.de"; return }
        if (ServerUrl.isInsecurePublic(url)) return // LoginScreen zeigt den Hinweis auch bei Tastatureingabe.
        loginBusy.value = true
        loginError.value = null
        viewModelScope.launch {
            try {
                val i = api.info(url)
                val res = api.login(url, user.trim(), password, "${Build.MANUFACTURER} ${Build.MODEL}")
                var listener = false
                bestEffort { listener = api.me(url, res.token)?.isListener == true }
                val next = Session(url, res.username, res.token, listener)
                // Anderes Konto: Warteschlange, Ansichten und Bilder des vorigen nicht weiterzeigen
                if (lastServerUrl.isNotBlank() && !next.sameAccount(Session(lastServerUrl, lastUsername, ""))) forgetAccount()
                ora.sessions.save(next)
                ora.offline.onLogin(url, res.username)
                info.value = i
                refreshAll()
            } catch (e: ApiException) {
                loginError.value = when {
                    e.code == ApiException.HTTPS_REQUIRED -> e.message
                    e.isNetwork -> "Server nicht erreichbar. Adresse und Internet/WLAN prüfen."
                    e.isUnauthorized -> "Benutzername oder Passwort falsch."
                    else -> e.message
                }
            } finally {
                loginBusy.value = false
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            bestEffort { api.logout() }
            ora.sessions.clearToken()
            forgetAccount()
            ora.offline.clear()
        }
    }

    /** Alles, was zum bisherigen Konto gehört, aus Player, Anzeige und Bild-Zwischenspeicher nehmen. */
    @kotlin.OptIn(ExperimentalCoilApi::class)
    private suspend fun forgetAccount() {
        listOf(refreshJob, homeJob, statsJob, handoffJob, albumJob, folderJob, playlistJob, searchJob).forEach { it?.cancel() }
        ora.forgetListening()
        controller?.stop()
        controller?.clearMediaItems()
        withContext(Dispatchers.IO) { bestEffort { imageLoader.diskCache?.clear() } }
        imageLoader.memoryCache?.clear()
        home.value = null
        stats.value = null
        statsError.value = null
        handoffOffer.value = null
        handoffDismissed = null
        info.value = null
        libraryLoading.value = false
        offlineMode.value = false
        albums.value = emptyList()
        albumDetail.value = null
        folderDetail.value = null
        folderPath = null
        albumId = null
        playlistId = null
        offlineViews.clear()
        libraryStamp = null
        serverState = null
        server.value = NowPlaying(available = false)
        connectionError.value = null
        search.value = null
        favoriteIds.value = emptySet()
        favorites.value = emptyList()
        playlists.value = emptyList()
        playlistDetail.value = null
    }

    // ---------------- Bibliothek ----------------

    fun refreshAll() {
        libraryLoading.value = true
        refreshJob = viewModelScope.launch {
            val online = guard(OfflineView.LIBRARY, offline = {
                val a = ora.offline.albums()
                if (a.isNotEmpty()) albums.value = a
            }) {
                refreshRole()
                info.value = api.info()
                albums.value = api.albums()
                connectionError.value = null
            }
            libraryLoading.value = false
            if (online) {
                // Offene Ansichten, die noch die Offline-Kopie zeigen, gleich mit auffrischen
                val stale = offlineViews.takeStale()
                if (OfflineView.FOLDER in stale) folderPath?.let { openFolder(it) }
                if (OfflineView.ALBUM in stale) albumId?.let { openAlbum(it) }
                if (OfflineView.PLAYLIST in stale) playlistId?.let { openPlaylist(it) }
                if (OfflineView.SEARCH in stale) search(lastQuery)
                ora.updater.check()
            }
            loadListsNow()
            loadHome()
            if (online) { checkHandoff(); ora.offline.requestSync() }
            pollServerOnce()
        }
    }

    /** Rolle des Kontos nachziehen: Der Server kann sie jederzeit ändern. Ältere Server kennen nur Verwalter. */
    private suspend fun refreshRole() {
        val asked = session.value ?: return
        ora.sessions.setListener(asked, api.me()?.isListener == true)
    }

    fun rescan() {
        if (rescanning.value || session.value?.listener != false) return
        rescanning.value = true
        viewModelScope.launch {
            try {
                guard {
                    val result = api.rescan()
                    reloadLibrary()
                    connectionError.value = null
                    message.value = result?.summary() ?: "Bibliothek neu geladen."
                }
            } finally {
                rescanning.value = false
            }
        }
    }

    /** Alben, offenen Ordner und Downloads auf den Stand des Servers bringen. */
    private suspend fun reloadLibrary() {
        albums.value = api.albums()
        folderPath?.let { openFolder(it) }
        ora.offline.requestSync()
    }

    /** Beim Zurueckkehren in die App: neue Musik auf dem Server zeigen, ohne dass jemand neu einlesen muss. */
    private suspend fun refreshIfChanged() {
        try {
            val now = api.libraryStatus().changedAt ?: ""
            val before = libraryStamp
            if (before != null && before != now) reloadLibrary()
            libraryStamp = now
        } catch (_: ApiException) {
            // Nur eine Auffrischung im Hintergrund: Fehler meldet die naechste sichtbare Aktion
        }
    }

    fun openAlbum(id: String) {
        albumError.value = null
        albumId = id
        if (albumDetail.value?.album?.id != id) albumDetail.value = null
        albumJob?.cancel()
        albumJob = viewModelScope.launch {
            guard(OfflineView.ALBUM, offline = {
                ora.offline.album(id)?.let { albumDetail.value = it.copy(tracks = ora.offline.playable(it.tracks)) }
            }) {
                try {
                    albumDetail.value = api.album(id).also { syncFavorites(it.tracks) }
                } catch (e: ApiException) {
                    if (!e.isGone) throw e
                    albumDetail.value = null
                    albumError.value = "Das Album gibt es auf dem Server nicht mehr."
                }
            }
        }
    }

    /** Ordner der lokalen Bibliothek oeffnen ("" = Musikordner). */
    fun openFolder(path: String) {
        folderError.value = null
        folderPath = path
        folderJob?.cancel()
        folderJob = viewModelScope.launch {
            guard(OfflineView.FOLDER, offline = {
                (if (path.isEmpty()) ora.offline.rootFolder() else ora.offline.folder(path))
                    ?.let { folderDetail.value = it.copy(tracks = ora.offline.playable(it.tracks)) }
            }) {
                try {
                    folderDetail.value = api.folder(path).also { syncFavorites(it.tracks) }
                } catch (e: ApiException) {
                    // Ordner verschwunden (z. B. nach Umbenennen): Hinweis statt endlosem Laden
                    if (!e.isGone) throw e
                    if (folderDetail.value?.path == path) folderDetail.value = null
                    folderError.value = "Den Ordner gibt es auf dem Server nicht mehr."
                }
            }
        }
    }

    fun search(q: String) {
        searchJob?.cancel()
        searchError.value = null
        val query = q.trim()
        lastQuery = query
        searching.value = query.isNotEmpty()
        if (query.isEmpty()) { search.value = null; return }
        searchJob = viewModelScope.launch {
            guard(OfflineView.SEARCH, offline = { search.value = searchDownloaded(query) }) {
                try {
                    search.value = api.search(query).also { syncFavorites(it.tracks) }
                } catch (e: ApiException) {
                    currentCoroutineContext().ensureActive()
                    if (e.isNetwork || e.isUnauthorized) throw e
                    search.value = null
                    searchError.value = "Die Suche hat nicht geklappt: ${e.message}"
                }
            }
            searching.value = false // Eine ueberholte Suche kommt hier nicht an (abgebrochen)
        }
    }

    /** Ohne Netz in der heruntergeladenen Musik suchen. */
    private fun searchDownloaded(query: String): SearchResult = SearchResult(
        tracks = ora.offline.downloadedTracks().filter { QueueLogic.matches(it, query) },
        albums = ora.offline.albums().filter { a ->
            a.title.contains(query, ignoreCase = true) || a.artist?.contains(query, ignoreCase = true) == true
        },
    )

    // ---------------- Favoriten & Playlists ----------------

    /** Herz-Status aus frisch geladenen Titeln uebernehmen (Server ist die Quelle). */
    private fun syncFavorites(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val on = tracks.filter { it.favorite }.map { it.id }.toSet()
        val off = tracks.filter { !it.favorite }.map { it.id }.toSet()
        favoriteIds.value = favoriteIds.value - off + on
    }

    fun isFavorite(id: String?): Boolean = id != null && id in favoriteIds.value

    /** Favoriten und Playlists neu laden (z. B. beim Oeffnen des Reiters "Listen"). */
    fun loadLists() = viewModelScope.launch { loadListsNow() }

    private suspend fun loadListsNow() {
        if (session.value == null) return
        guard(OfflineView.LISTS, offline = {
            val fav = ora.offline.favorites()
            val pls = ora.offline.playlists()
            if (fav != null || pls.isNotEmpty()) {
                favorites.value = fav?.let { ora.offline.playable(it) } ?: emptyList()
                if (fav != null) favoriteIds.value = fav.map { it.id }.toSet()
                playlists.value = pls
            }
        }) {
            val fav = api.favorites()
            favorites.value = fav
            favoriteIds.value = fav.map { it.id }.toSet()
            playlists.value = api.playlists()
        }
    }

    /** Herz umschalten – sofort anzeigen, bei Fehler zuruecknehmen. */
    fun toggleFavorite(id: String) {
        viewModelScope.launch {
            val ok = favoriteToggles.toggle(id)
            if (ok && ora.offline.isPinned(OfflineKeys.FAVORITES)) ora.offline.requestSync()
        }
    }

    fun openPlaylist(id: String) {
        playlistError.value = null
        playlistId = id
        if (playlistDetail.value?.playlist?.id != id) playlistDetail.value = null
        playlistJob?.cancel()
        playlistJob = viewModelScope.launch {
            guard(OfflineView.PLAYLIST, offline = {
                ora.offline.playlist(id)?.let { playlistDetail.value = it.copy(tracks = ora.offline.playable(it.tracks)) }
            }) {
                try {
                    playlistEditor.unlessEdited(id) { api.playlist(id) }
                        ?.let { playlistDetail.value = it; syncFavorites(it.tracks) }
                } catch (e: ApiException) {
                    if (e.isGone) playlistError.value = "Playlist nicht gefunden."
                    else throw e
                }
            }
        }
    }

    /** Neue Playlist anlegen, optional gleich mit Titeln. */
    fun createPlaylist(name: String, ids: List<String> = emptyList()) {
        if (name.isBlank()) return
        viewModelScope.launch {
            if (guard { api.createPlaylist(name.trim(), ids) }) {
                message.value = if (ids.isEmpty()) "Playlist \"${name.trim()}\" angelegt" else "Zu \"${name.trim()}\" hinzugefügt"
                bestEffort { playlists.value = api.playlists() }
            }
        }
    }

    fun renamePlaylist(id: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            playlistEditor.update(id) { api.renamePlaylist(id, name.trim(), it) }
        }
    }

    fun deletePlaylist(id: String) {
        viewModelScope.launch {
            if (guard { api.deletePlaylist(id) }) {
                if (playlistId == id) playlistId = null
                if (playlistDetail.value?.playlist?.id == id) playlistDetail.value = null
                ora.offline.unpin(OfflineKeys.playlist(id))
                bestEffort { playlists.value = api.playlists() }
            }
        }
    }

    fun addToPlaylist(id: String, ids: List<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            if (playlistEditor.update(id) { api.addToPlaylist(id, ids, it) }) {
                val name = playlists.value.firstOrNull { it.id == id }?.name ?: "Playlist"
                message.value = "Zu \"$name\" hinzugefügt"
            }
        }
    }

    fun removeFromPlaylist(id: String, position: Int) {
        viewModelScope.launch { playlistEditor.remove(id, position) { api.removeFromPlaylist(id, position, it) } }
    }

    fun movePlaylistTrack(id: String, from: Int, to: Int) {
        if (from == to || to < 0) return
        viewModelScope.launch { playlistEditor.move(id, from, to) { api.movePlaylistTrack(id, from, to, it) } }
    }

    private suspend fun reloadPlaylist(id: String) {
        bestEffort { playlists.value = api.playlists() }
        if (playlistId == id) bestEffort {
            val fresh = playlistEditor.unlessEdited(id) { api.playlist(id) }
            if (fresh != null && playlistId == id) playlistDetail.value = fresh
        }
        if (ora.offline.isPinned(OfflineKeys.playlist(id))) ora.offline.requestSync()
    }

    // ---------------- Herunterladen ----------------

    fun isPinned(key: String): Boolean = key in offlineIndex.value.pins

    fun pinFavorites() = ora.offline.pin(OfflineKeys.FAVORITES, "Favoriten", null, null, favorites.value)

    fun pinAlbum(d: AlbumDetail) =
        ora.offline.pin(OfflineKeys.album(d.album.id), d.album.title, d.album.artist, d.album.coverUrl, d.tracks)

    fun pinPlaylist(d: PlaylistDetail) =
        ora.offline.pin(OfflineKeys.playlist(d.playlist.id), d.playlist.name, "Playlist", d.playlist.coverUrl, d.tracks)

    /** Ordner samt Unterordnern merken (nicht den ganzen Musikordner). */
    fun pinFolder(d: FolderDetail) {
        if (d.path.isEmpty()) return
        ora.offline.pin(OfflineKeys.folder(d.path), d.name.ifBlank { d.path }, "Ordner", null, d.tracks)
    }

    fun unpin(key: String) = ora.offline.unpin(key)
    // ---------------- App-Updates ----------------

    val update get() = ora.updater.state
    val updateDismissed get() = ora.updater.dismissed
    val updatesEnabled get() = ora.updater.enabled

    fun checkForUpdate() = viewModelScope.launch {
        message.value = when (val s = ora.updater.checkNow()) {
            is AppUpdater.State.UpToDate -> "ORA Music ist aktuell (${BuildConfig.VERSION_NAME})."
            is AppUpdater.State.Failed -> s.message
            else -> null // bei "Available" erscheint der Hinweis oben
        }
    }

    fun installUpdate() {
        ora.updater.install()?.let { message.value = it }
    }

    fun dismissUpdate() = ora.updater.dismiss()

    fun playPin(key: String) {
        val t = ora.offline.playable(ora.offline.tracksOf(key))
        if (t.isNotEmpty()) playTracks(t, 0)
    }
    fun setWifiOnly(on: Boolean) = ora.offline.setWifiOnly(on)
    fun setNormalize(on: Boolean) = ora.playbackPrefs.setNormalize(on)
    fun setDataSaver(mode: DataSaver) = ora.playbackPrefs.setDataSaver(mode)
    fun setSaverKbps(kbps: Int) = ora.playbackPrefs.setKbps(kbps)
    fun setCrossfade(seconds: Int) = ora.playbackPrefs.setCrossfade(seconds)
    fun retryDownloads() = ora.offline.requestSync(manual = true)

    /** Downloads ohne Liste noch einmal mit dem Server vergleichen; wieder gefundene ordnet der Abgleich zu. */
    fun recheckOrphans() {
        ora.offline.requestSync()
        message.value = if (offlineMode.value || networkDown()) "Kein Netz. Geprüft wird, sobald der Server erreichbar ist."
        else "Downloads werden mit dem Server verglichen."
    }

    /** Titel ohne Liste abspielen, ab [from] (null = von vorn). */
    fun playOrphans(from: String? = null) {
        val list = orphans.value.orEmpty().filter { it.playable }
        if (list.isEmpty()) return
        if (target.value == Target.SERVER) {
            message.value = "Diese Titel liegen auf dem Handy. Wähle oben \"Dieses Gerät\" zum Abspielen."
            return
        }
        playTracks(list.map { it.track ?: Track(it.id, UNKNOWN_TITLE) }, list.indexOfFirst { it.id == from }.coerceAtLeast(0))
    }

    /** Nur nach ausdruecklicher Bestaetigung aufrufen: der Server hat diese Titel vielleicht nicht mehr. */
    fun removeOrphans(ids: Set<String>) = ora.offline.removeOrphans(ids)

    fun clearMessage() { message.value = null }

    /**
     * Fuehrt einen Serveraufruf aus und uebersetzt Fehler in Hinweise fuer die Oberflaeche.
     * [offline] zeigt ohne Netz stattdessen die heruntergeladene Kopie in der Ansicht [view].
     * Antwortet der Server nach einem Ausfall wieder, wird alles aufgefrischt, was noch die Kopie zeigt.
     */
    private suspend fun guard(
        view: OfflineView? = null, offline: (suspend () -> Unit)? = null, block: suspend () -> Unit,
    ): Boolean = try {
        block()
        offlineMode.value = false
        if (offlineViews.succeeded(view) && session.value != null && refreshJob?.isActive != true) refreshAll()
        true
    } catch (e: ApiException) {
        // Durch eine neuere Anfrage ersetzt: deren Ergebnis nicht mit der alten Antwort ueberschreiben
        currentCoroutineContext().ensureActive()
        when {
            e.isUnauthorized -> {
                loginError.value = "Sitzung abgelaufen – bitte neu anmelden."
                ora.sessions.clearToken()
            }
            e.isNetwork -> {
                offlineMode.value = true
                offlineViews.failed(view)
                ora.offline.awaitLoaded()
                offline?.invoke()
                connectionError.value = if (e.code == ApiException.HTTPS_REQUIRED)
                    "Für diese Verbindung ist HTTPS erforderlich. Abmelden löscht deine Downloads."
                else if (ora.offline.downloaded.value.isNotEmpty())
                    "Kein Netz – du siehst deine heruntergeladene Musik. \"Erneut versuchen\", sobald Netz da ist."
                else "Keine Verbindung zum Server. Internet/WLAN prüfen und \"Erneut versuchen\" tippen."
            }
            e.status == 409 -> message.value = e.message
            e.code == ADMIN_ONLY -> {
                message.value = "Das darf nur ein Verwalter."
                bestEffort { refreshRole() }
            }
            else -> connectionError.value = e.message
        }
        false
    }

    private fun connectivity(): ConnectivityManager? =
        getApplication<Application>().getSystemService(ConnectivityManager::class.java)

    /** Hat das Handy gerade gar kein Internet? */
    private fun networkDown(): Boolean {
        val cm = connectivity() ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /** Naechster heruntergeladener Titel in der Warteschlange (nach dem aktuellen, dann von vorn). */
    private fun nextDownloaded(c: Player): Int? {
        val n = c.mediaItemCount
        if (n == 0) return null
        val cur = c.currentMediaItemIndex.coerceAtLeast(0)
        for (k in 1..n) {
            val i = (cur + k) % n
            if (ora.offline.isDownloaded(c.getMediaItemAt(i).mediaId)) return i
        }
        return null
    }

    // ---------------- Wiedergabeziel ----------------

    fun setTarget(t: Target) {
        if (t == Target.SERVER && (session.value?.listener != false || info.value?.serverSpeaker?.available != true)) return
        if (t == Target.SERVER) controller?.pause() // nicht doppelt abspielen
        ora.sessions.setTarget(t)
        if (t == Target.SERVER) viewModelScope.launch { pollServerOnce() }
    }

    val nowPlaying: StateFlow<NowPlaying> get() = if (target.value == Target.SERVER) server else local

    fun playTracks(tracks: List<Track>, index: Int, positionMs: Long = 0L) {
        if (tracks.isEmpty()) return
        val b = base() ?: return
        if (target.value == Target.SERVER) {
            serverAction { api.serverPlay(tracks.map { it.id }, index) }
        } else {
            // Direkt nach dem App-Start steht die Verbindung zum Player evtl. noch nicht: kurz warten
            val c = controller ?: run {
                viewModelScope.launch {
                    if (controllerReady.await() != null) playTracks(tracks, index, positionMs)
                    else message.value = "Player konnte nicht gestartet werden. Bitte die App neu öffnen."
                }
                return
            }
            var list = tracks
            var start = index
            if (offlineMode.value || networkDown()) {
                // Ohne Netz nur heruntergeladene Titel einreihen
                val done = ora.offline.downloaded.value
                val first = tracks.drop(index.coerceAtLeast(0)).firstOrNull { it.id in done }
                    ?: tracks.firstOrNull { it.id in done }
                if (first == null) {
                    message.value = "Ohne Netz spielbar sind nur heruntergeladene Titel."
                    return
                }
                list = tracks.filter { it.id in done }
                start = list.indexOfFirst { it === first }.coerceAtLeast(0)
            }
            val position = if (list.getOrNull(start) === tracks.getOrNull(index)) positionMs else 0L
            c.setMediaItems(list.map { it.toMediaItem(b) }, start, position)
            c.prepare()
            c.play()
        }
    }

    // ---------------- Warteschlange dieses Geräts ----------------

    fun showQueue(on: Boolean) {
        queueShown = on
        if (on) publishQueue() else queue.value = emptyList()
    }

    private fun publishQueue() {
        val c = controller ?: return
        if (!queueShown) return
        val items = List(c.mediaItemCount) { c.getMediaItemAt(it) }
        val keys = queueKeys.update(items.map { it.mediaId })
        queue.value = items.mapIndexed { i, item ->
            val md = item.mediaMetadata
            QueueEntry(keys[i], item.mediaId, md.title?.toString().orEmpty(), md.artist?.toString(), md.artworkUri?.toString())
        }
        queueIndex.value = c.currentMediaItemIndex
    }

    /** Titel hinten anstellen; ist nichts eingereiht, spielt er sofort. */
    fun addToQueue(t: Track) {
        val b = base() ?: return
        val c = controller
        if (target.value == Target.SERVER || c == null) return
        if (c.mediaItemCount == 0) { playTracks(listOf(t), 0); return }
        message.value = when {
            c.mediaItemCount >= HandoffPolicy.MAX_TRACKS -> "Die Warteschlange ist voll."
            (offlineMode.value || networkDown()) && !ora.offline.isDownloaded(t.id) -> "Ohne Netz spielbar sind nur heruntergeladene Titel."
            else -> { c.addMediaItem(t.toMediaItem(b)); "\"${t.title}\" ist in der Warteschlange." }
        }
    }

    private fun queuePosition(entry: QueueEntry): Int? = queue.value.indexOfFirst { it.key == entry.key }
        .takeIf { it >= 0 && it < (controller?.mediaItemCount ?: 0) && controller?.getMediaItemAt(it)?.mediaId == entry.id }

    fun removeFromQueue(entry: QueueEntry) {
        val i = queuePosition(entry) ?: return
        queueKeys.removeAt(i)
        queue.value = queue.value.filter { it.key != entry.key }
        controller?.removeMediaItem(i)
    }

    fun playFromQueue(entry: QueueEntry) {
        val i = queuePosition(entry) ?: return
        val c = controller ?: return
        c.seekTo(i, 0L)
        c.prepare()
        c.play()
    }

    // ---------------- Sleep-Timer ----------------

    fun sleepIn(minutes: Int) = ora.sleep.startMinutes(minutes)
    fun sleepAtTrackEnd() = ora.sleep.startEndOfTrack()
    fun cancelSleep() = ora.sleep.cancel()
    /** Restzeit des Sleep-Timers, 0 ohne Zeitvorgabe. */
    fun sleepRemaining(): Long = (sleep.value as? Sleep.At)?.let { (it.endsAt - ora.sleep.now()).coerceAtLeast(0) } ?: 0L

    // ---------------- Start, Statistik, Mixe ----------------

    fun loadHome() {
        val asked = session.value ?: return
        homeJob?.cancel()
        homeJob = viewModelScope.launch {
            var shown = home.value?.takeIf { it.full && !offlineMode.value }
            if (!offlineMode.value) bestEffort { shown = HomeView.of(api.home(), albums.value) }
            if (session.value?.sameAccount(asked) == true) home.value = shown ?: HomeView.of(null, albums.value)
        }
    }

    fun loadStats(period: String = statsPeriod.value) {
        if (period != statsPeriod.value) stats.value = null
        statsPeriod.value = period
        statsError.value = null
        statsJob?.cancel()
        statsJob = viewModelScope.launch {
            try {
                stats.value = api.stats(period)
            } catch (e: ApiException) {
                if (e.isUnauthorized) guard { throw e }
                statsError.value = if (e.isNetwork) "Keine Verbindung zum Server." else e.message
            }
        }
    }

    fun playMix(mode: MixMode, year: Int?, genre: String?) {
        if (mixBusy.value) return
        mixBusy.value = true
        viewModelScope.launch {
            try {
                guard {
                    val tracks = api.mix(mode, year, genre?.trim()?.ifEmpty { null })
                    when {
                        tracks == null -> message.value = "Dein Server kennt noch keine Mixe."
                        tracks.isEmpty() -> message.value = "Dafür gibt es noch keine Titel."
                        else -> playTracks(tracks, 0)
                    }
                }
            } finally {
                mixBusy.value = false
            }
        }
    }

    // ---------------- Auf diesem Gerät weiterhören ----------------

    private fun checkHandoff() {
        val asked = session.value ?: return
        handoffJob?.cancel()
        handoffJob = viewModelScope.launch {
            var offer: HandoffOffer? = null
            if (!offlineMode.value) bestEffort {
                val state = DeviceLabel.offer(api.handoff(), ora.playbackPrefs.device)?.takeIf { it.updatedAt != handoffDismissed }
                if (state != null) {
                    val id = state.trackIds[state.index]
                    offer = HandoffOffer(state, DeviceLabel.display(state.device), api.lookupTracks(listOf(id)).tracks[id]?.title)
                }
            }
            if (session.value?.sameAccount(asked) == true) handoffOffer.value = offer?.takeIf { !local.value.isPlaying }
        }
    }

    /** Warteschlange des anderen Geräts übernehmen. Dort läuft sie weiter, bis jemand sie anhält. */
    fun acceptHandoff() {
        val state = handoffOffer.value?.state ?: return
        if (handoffBusy.value) return
        handoffBusy.value = true
        viewModelScope.launch {
            try {
                guard {
                    val point = resumePoint(state, api.lookupTracks(state.trackIds).tracks)
                    dismissHandoff()
                    if (point == null) message.value = "Diese Titel gibt es auf dem Server nicht mehr."
                    else {
                        setTarget(Target.DEVICE)
                        playTracks(point.tracks, point.index, point.positionMs)
                    }
                }
            } finally {
                handoffBusy.value = false
            }
        }
    }

    fun dismissHandoff() {
        handoffDismissed = handoffOffer.value?.state?.updatedAt
        handoffOffer.value = null
    }

    /** Gilt die Anmeldung noch? Der Serverplayer antwortet nur Verwaltern, deshalb zuerst das eigene Konto fragen. */
    private suspend fun checkSession() {
        if (api.me() == null) api.player()
    }

    /**
     * Sprachbefehl "Spiel ... auf ORA Music": sucht wie das Suchfeld und spielt die Treffer.
     * Ohne Suchbegriff ("Spiel Musik") geht es mit der letzten Wiedergabe weiter.
     */
    fun playFromSearch(query: String, title: String? = null, album: String? = null, artist: String? = null) {
        if (session.value == null) return
        viewModelScope.launch {
            val terms = QueueLogic.searchTerms(query, title, album, artist)
            if (terms.isEmpty()) {
                if (target.value == Target.SERVER) {
                    pollServerOnce()
                    if (serverState?.isPlaying != true) togglePlay()
                } else if (controllerReady.await()?.isPlaying == false) togglePlay()
                return@launch
            }
            for (term in terms) {
                var found = emptyList<Track>()
                val online = guard(offline = { found = searchDownloaded(term).tracks }) { found = api.search(term).tracks }
                if (found.isNotEmpty()) {
                    playTracks(QueueLogic.preferArtist(found, artist), 0)
                    return@launch
                }
                if (!online && !offlineMode.value) return@launch // Hinweis steht schon oben
            }
            message.value = "Nichts gefunden zu \"${terms.first()}\"."
        }
    }

    fun togglePlay() {
        if (target.value == Target.SERVER) {
            // Server entscheidet anhand seines echten Zustands (kein Wettlauf mit veraltetem Poll)
            serverCommand("toggle")
        } else {
            val c = controller ?: return
            // Auch waehrend des Ladens anhalten koennen; am Ende der Liste beginnt der Titel von vorn
            if (Util.shouldShowPlayButton(c)) Util.handlePlayButtonAction(c) else Util.handlePauseButtonAction(c)
        }
    }

    fun next() {
        if (target.value == Target.SERVER) serverCommand("next") else controller?.seekToNextMediaItem()
    }

    fun previous() {
        if (target.value == Target.SERVER) serverCommand("previous") else controller?.seekToPrevious()
    }

    fun seekTo(ms: Long) {
        if (target.value == Target.SERVER) {
            serverAction { api.serverSeek(ms) }
        } else controller?.seekTo(ms)
        // Sofort anzeigen, sonst springt der Regler bis zur naechsten Abfrage zurueck
        val shown = if (target.value == Target.SERVER) server else local
        shown.value = shown.value.copy(positionMs = ms)
    }

    /** Nach Verbindungsabbruch: lokale Wiedergabe an derselben Stelle fortsetzen. */
    fun resumeAfterError() {
        val c = controller ?: return
        viewModelScope.launch {
            val id = c.currentMediaItem?.mediaId
            // Heruntergeladener Titel braucht keinen Server. Sonst erst pruefen, ob Server erreichbar
            // und Sitzung gueltig ist – sonst klarer Hinweis statt stummem Fehler.
            if (id == null || !ora.offline.isDownloaded(id)) {
                if (!guard { checkSession() }) {
                    // Ohne Netz: mit dem naechsten heruntergeladenen Titel weitermachen
                    val i = nextDownloaded(c) ?: return@launch
                    local.value = local.value.copy(error = null)
                    c.seekTo(i, 0L)
                    c.prepare()
                    c.play()
                    return@launch
                }
            }
            local.value = local.value.copy(error = null)
            c.prepare()
            c.play()
        }
    }

    /** Zufallswiedergabe an/aus. */
    fun toggleShuffle() {
        if (target.value == Target.SERVER) {
            val on = !(serverState?.shuffle ?: false)
            serverAction { api.serverMode(shuffle = on) }
        } else {
            val c = controller ?: return
            c.shuffleModeEnabled = !c.shuffleModeEnabled
            updateLocal()
        }
    }

    /** Wiederholen durchschalten: aus -> alle -> Titel -> aus. */
    fun cycleRepeat() {
        if (target.value == Target.SERVER) {
            val next = when (serverState?.repeat) { "all" -> "one"; "one" -> "off"; else -> "all" }
            serverAction { api.serverMode(repeat = next) }
        } else {
            val c = controller ?: return
            c.repeatMode = when (c.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            updateLocal()
        }
    }

    private fun serverCommand(cmd: String) = serverAction { api.serverCommand(cmd) }

    /** Serveraktion ausfuehren und den zurueckgelieferten echten Zustand sofort anzeigen. */
    private fun serverAction(block: suspend () -> PlayerState) {
        viewModelScope.launch {
            var st: PlayerState? = null
            if (guard { st = block() }) st?.let { applyServer(it) } else pollServerOnce()
        }
    }

    // ---------------- Lebenszyklus / Abfrage ----------------

    fun setForeground(fg: Boolean) {
        foreground = fg
        pollJob?.cancel()
        if (!fg) return
        ora.updater.onForeground()
        // Zuletzt ohne Server (z. B. unterwegs): beim Zurueckkehren von selbst wieder verbinden
        if (session.value != null && offlineMode.value) refreshAll()
        else if (session.value != null) viewModelScope.launch {
            bestEffort { info.value = api.info() }
            bestEffort { refreshRole() }
            refreshIfChanged()
            checkHandoff()
        }
        pollJob = viewModelScope.launch {
            var tick = 0
            while (isActive) {
                updateLocal()
                if (session.value != null) {
                    if (target.value == Target.SERVER && tick % 2 == 0) pollServerOnce()
                }
                tick++
                delay(500)
            }
        }
    }

    private suspend fun pollServerOnce() {
        val current = session.value?.takeIf { !it.listener } ?: return // Serverplayer nur für Verwalter
        val before = serverState
        try {
            val state = api.player(before)
            if (session.value == current && serverState === before) applyServer(state)
        } catch (e: ApiException) {
            if (session.value != current || serverState !== before) return
            if (e.isUnauthorized) guard { throw e }
            else server.value = server.value.copy(error = if (e.isNetwork) "Server nicht erreichbar" else e.message)
        }
    }

    private fun applyServer(s: PlayerState) {
            serverState = s
            server.value = NowPlaying(
                available = s.available,
                unavailableReason = s.reason,
                title = s.track?.title,
                artist = s.track?.artist,
                album = s.track?.album,
                coverUrl = cover(s.track?.coverUrl),
                isPlaying = s.isPlaying,
                positionMs = s.positionMs,
                durationMs = s.durationMs ?: s.track?.durationMs ?: 0,
                hasNext = s.track != null,
                hasPrevious = s.track != null,
                shuffle = s.shuffle,
                repeat = s.repeat,
                trackId = s.track?.id,
            )
            s.track?.let { syncFavorites(listOf(it)) }
            // Listen zeigen noch die Offline-Kopie: "Erneut versuchen" stehen lassen
            if (!offlineMode.value) connectionError.value = null
    }

    private fun updateLocal() {
        val c = controller ?: return
        if (queueShown) queueIndex.value = c.currentMediaItemIndex
        val md = c.mediaMetadata
        local.value = local.value.copy(
            available = true,
            title = md.title?.toString(),
            artist = md.artist?.toString(),
            album = md.albumTitle?.toString(),
            coverUrl = md.artworkUri?.toString(),
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING && c.playWhenReady,
            positionMs = c.currentPosition.coerceAtLeast(0),
            durationMs = c.duration.takeIf { it > 0 } ?: 0,
            hasNext = c.hasNextMediaItem(),
            hasPrevious = c.mediaItemCount > 0,
            shuffle = c.shuffleModeEnabled,
            repeat = when (c.repeatMode) {
                Player.REPEAT_MODE_ALL -> "all"
                Player.REPEAT_MODE_ONE -> "one"
                else -> "off"
            },
            trackId = c.currentMediaItem?.mediaId,
        )
    }

    @OptIn(UnstableApi::class)
    private fun connectController() {
        val app = getApplication<Application>()
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) { controllerReady.complete(null); return@addListener }
            controller = c
            c.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    local.value = local.value.copy(
                        error = if (error.errorCode in NETWORK_ERRORS)
                            "Verbindung unterbrochen. Sobald Netz da ist: \"Fortsetzen\" tippen – es geht an derselben Stelle weiter."
                        else if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
                            "Server hat den Stream abgelehnt. Sitzung wird geprüft – ggf. neu anmelden, danach \"Fortsetzen\"."
                        else "Wiedergabefehler: ${error.errorCodeName}"
                    )
                }

                override fun onPlayerErrorChanged(error: PlaybackException?) {
                    // Laeuft wieder (z. B. Original statt umgewandelt): Fehlerhinweis entfernen
                    if (error == null) local.value = local.value.copy(error = null)
                    // Abgelehnter Stream: pruefen, ob die Anmeldung abgelaufen ist (guard meldet dann "neu anmelden")
                    if (error?.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                        viewModelScope.launch { guard { checkSession() } }
                    }
                }

                override fun onTimelineChanged(timeline: Timeline, reason: Int) = publishQueue()

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) handoffOffer.value = null // Hier läuft schon etwas: kein Angebot mehr
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    local.value = local.value.copy(error = null)
                }
            })
            updateLocal()
            controllerReady.complete(c)
        }, MoreExecutors.directExecutor())
    }

    override fun onCleared() {
        pollJob?.cancel()
        bestEffort { connectivity()?.unregisterNetworkCallback(networkCallback) }
        // auch eine noch laufende Verbindung beenden
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        controller = null
    }

    private companion object {
        const val ADMIN_ONLY = "ADMIN_ONLY"
        val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
    }
}
