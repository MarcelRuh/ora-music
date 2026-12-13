package app.oramusic.ui

import android.app.Application
import android.content.ComponentName
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.oramusic.BuildConfig
import app.oramusic.OraApp
import app.oramusic.data.Album
import app.oramusic.data.AlbumDetail
import app.oramusic.data.ApiException
import app.oramusic.data.FolderDetail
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
import app.oramusic.playback.DataSaver
import app.oramusic.playback.PlaybackService
import app.oramusic.playback.toMediaItem
import coil.ImageLoader
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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

    /** Cover laden ueber denselben Client wie Streams (Token nur fuer den eigenen Server). */
    val imageLoader: ImageLoader = ImageLoader.Builder(application).okHttpClient(ora.mediaHttp).crossfade(true).build()

    val info = MutableStateFlow<ServerInfo?>(null)
    val connectionError = MutableStateFlow<String?>(null)
    val loginError = MutableStateFlow<String?>(null)
    val loginBusy = MutableStateFlow(false)

    val albums = MutableStateFlow<List<Album>>(emptyList())
    val libraryLoading = MutableStateFlow(false)
    val albumDetail = MutableStateFlow<AlbumDetail?>(null)
    val folderDetail = MutableStateFlow<FolderDetail?>(null)
    val folderError = MutableStateFlow<String?>(null)
    val search = MutableStateFlow<SearchResult?>(null)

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

    // ---------------- Wiedergabe (Lautstaerke angleichen, Datensparmodus) ----------------
    val normalize: StateFlow<Boolean> = ora.playbackPrefs.normalize
    val dataSaver: StateFlow<DataSaver> = ora.playbackPrefs.dataSaver
    val saverKbps: StateFlow<Int> = ora.playbackPrefs.kbps

    val local = MutableStateFlow(NowPlaying())
    val server = MutableStateFlow(NowPlaying(available = false))
    private var serverState: PlayerState? = null


    private var controller: MediaController? = null
    private var foreground = false
    private var pollJob: Job? = null

    init {
        connectController()
        if (session.value != null) refreshAll()
    }

    fun base(): String? = session.value?.serverUrl
    fun cover(path: String?): String? = base()?.let { ServerUrl.resolve(it, path) }

    // ---------------- Anmeldung ----------------

    fun login(urlInput: String, user: String, password: String) {
        val url = ServerUrl.normalize(urlInput)
        if (url == null) { loginError.value = "Bitte eine gueltige Server-Adresse eingeben, z. B. https://musik.example.de"; return }
        loginBusy.value = true
        loginError.value = null
        viewModelScope.launch {
            try {
                val i = api.info(url)
                val res = api.login(url, user.trim(), password, "${Build.MANUFACTURER} ${Build.MODEL}")
                ora.sessions.save(Session(url, res.username, res.token))
                ora.offline.onLogin(url, res.username)
                info.value = i
                refreshAll()
            } catch (e: ApiException) {
                loginError.value = when {
                    e.isNetwork -> "Server nicht erreichbar. Adresse und Internet/WLAN pruefen."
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
            runCatching { api.logout() }
            controller?.stop()
            controller?.clearMediaItems()
            ora.sessions.clearToken()
            ora.offline.clear()
            offlineMode.value = false
            albums.value = emptyList()
            albumDetail.value = null
            folderDetail.value = null
            search.value = null
            favoriteIds.value = emptySet()
            favorites.value = emptyList()
            playlists.value = emptyList()
            playlistDetail.value = null
        }
    }

    // ---------------- Bibliothek ----------------

    fun refreshAll() {
        viewModelScope.launch {
            val online = guard(offline = {
                val a = ora.offline.albums()
                if (a.isNotEmpty()) albums.value = a
                a.isNotEmpty()
            }) {
                info.value = api.info()
                libraryLoading.value = true
                albums.value = api.albums()
                connectionError.value = null
            }
            if (online) ora.updater.check()
            libraryLoading.value = false
            loadListsNow()
            if (online) ora.offline.requestSync()
            pollServerOnce()
        }
    }

    fun rescan() = viewModelScope.launch {
        guard {
            api.rescan(); delay(1500); albums.value = api.albums()
            folderDetail.value?.let { folderDetail.value = api.folder(it.path) }
        }
    }

    fun openAlbum(id: String) {
        albumDetail.value = null
        viewModelScope.launch {
            guard(offline = {
                ora.offline.album(id)?.let { albumDetail.value = it.copy(tracks = ora.offline.playable(it.tracks)) } != null
            }) { albumDetail.value = api.album(id).also { syncFavorites(it.tracks) } }
        }
    }

    /** Ordner der lokalen Bibliothek oeffnen ("" = Musikordner). */
    fun openFolder(path: String) {
        folderError.value = null
        viewModelScope.launch {
            guard(offline = {
                (if (path.isEmpty()) ora.offline.rootFolder() else ora.offline.folder(path))
                    ?.let { folderDetail.value = it.copy(tracks = ora.offline.playable(it.tracks)) } != null
            }) {
                try {
                    folderDetail.value = api.folder(path).also { syncFavorites(it.tracks) }
                } catch (e: ApiException) {
                    // Ordner verschwunden (z. B. nach Umbenennen): Hinweis statt endlosem Laden
                    if (e.status == 404 || e.status == 422) folderError.value = "Ordner nicht gefunden."
                    else throw e
                }
            }
        }
    }

    fun search(q: String) {
        if (q.isBlank()) { search.value = null; return }
        viewModelScope.launch { guard { search.value = api.search(q.trim()).also { syncFavorites(it.tracks) } } }
    }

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
        guard(offline = {
            val fav = ora.offline.favorites()
            val pls = ora.offline.playlists()
            if (fav != null || pls.isNotEmpty()) {
                favorites.value = fav?.let { ora.offline.playable(it) } ?: emptyList()
                if (fav != null) favoriteIds.value = fav.map { it.id }.toSet()
                playlists.value = pls
            }
            fav != null || pls.isNotEmpty()
        }) {
            val fav = api.favorites()
            favorites.value = fav
            favoriteIds.value = fav.map { it.id }.toSet()
            playlists.value = api.playlists()
        }
    }

    /** Herz umschalten – sofort anzeigen, bei Fehler zuruecknehmen. */
    fun toggleFavorite(id: String) {
        val on = id !in favoriteIds.value
        favoriteIds.value = if (on) favoriteIds.value + id else favoriteIds.value - id
        if (!on) favorites.value = favorites.value.filter { it.id != id }
        viewModelScope.launch {
            val ok = guard { api.setFavorite(id, on) }
            if (!ok) favoriteIds.value = if (on) favoriteIds.value - id else favoriteIds.value + id
            runCatching { favorites.value = api.favorites() }
            if (ok && ora.offline.isPinned(OfflineKeys.FAVORITES)) ora.offline.requestSync()
        }
    }

    fun openPlaylist(id: String) {
        playlistError.value = null
        if (playlistDetail.value?.playlist?.id != id) playlistDetail.value = null
        viewModelScope.launch {
            guard(offline = {
                ora.offline.playlist(id)?.let { playlistDetail.value = it.copy(tracks = ora.offline.playable(it.tracks)) } != null
            }) {
                try {
                    playlistDetail.value = api.playlist(id).also { syncFavorites(it.tracks) }
                } catch (e: ApiException) {
                    if (e.status == 404 || e.status == 422) playlistError.value = "Playlist nicht gefunden."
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
                message.value = if (ids.isEmpty()) "Playlist \"${name.trim()}\" angelegt" else "Zu \"${name.trim()}\" hinzugefuegt"
                runCatching { playlists.value = api.playlists() }
            }
        }
    }

    fun renamePlaylist(id: String, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            if (guard { api.renamePlaylist(id, name.trim()) }) reloadPlaylist(id)
        }
    }

    fun deletePlaylist(id: String) {
        viewModelScope.launch {
            if (guard { api.deletePlaylist(id) }) {
                if (playlistDetail.value?.playlist?.id == id) playlistDetail.value = null
                ora.offline.unpin(OfflineKeys.playlist(id))
                runCatching { playlists.value = api.playlists() }
            }
        }
    }

    fun addToPlaylist(id: String, ids: List<String>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            if (guard { api.addToPlaylist(id, ids) }) {
                val name = playlists.value.firstOrNull { it.id == id }?.name ?: "Playlist"
                message.value = "Zu \"$name\" hinzugefuegt"
                reloadPlaylist(id)
            }
        }
    }

    fun removeFromPlaylist(id: String, position: Int) {
        viewModelScope.launch { if (guard { api.removeFromPlaylist(id, position) }) reloadPlaylist(id) }
    }

    fun movePlaylistTrack(id: String, from: Int, to: Int) {
        if (from == to || to < 0) return
        viewModelScope.launch { if (guard { api.movePlaylistTrack(id, from, to) }) reloadPlaylist(id) }
    }

    private suspend fun reloadPlaylist(id: String) {
        runCatching { playlists.value = api.playlists() }
        if (playlistDetail.value?.playlist?.id == id) runCatching { playlistDetail.value = api.playlist(id) }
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
    fun retryDownloads() = ora.offline.requestSync()

    fun clearMessage() { message.value = null }

    /**
     * Fuehrt einen Serveraufruf aus und uebersetzt Fehler in Hinweise fuer die Oberflaeche.
     * [offline] zeigt ohne Netz stattdessen die heruntergeladene Kopie (true = etwas gefunden).
     */
    private suspend fun guard(offline: (suspend () -> Boolean)? = null, block: suspend () -> Unit): Boolean = try {
        block()
        offlineMode.value = false
        true
    } catch (e: ApiException) {
        when {
            e.isUnauthorized -> {
                loginError.value = "Sitzung abgelaufen – bitte neu anmelden."
                ora.sessions.clearToken()
            }
            e.isNetwork -> {
                offlineMode.value = true
                ora.offline.awaitLoaded()
                offline?.invoke()
                connectionError.value = if (ora.offline.downloaded.value.isNotEmpty())
                    "Kein Netz – du siehst deine heruntergeladene Musik. \"Erneut versuchen\", sobald Netz da ist."
                else "Keine Verbindung zum Server. Internet/WLAN pruefen und \"Erneut versuchen\" tippen."
            }
            else -> connectionError.value = e.message
        }
        false
    }

    /** Hat das Handy gerade gar kein Internet? */
    private fun networkDown(): Boolean {
        val cm = getApplication<Application>().getSystemService(ConnectivityManager::class.java) ?: return false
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
        if (t == Target.SERVER && info.value?.serverSpeaker?.available != true) return
        if (t == Target.SERVER) controller?.pause() // nicht doppelt abspielen
        ora.sessions.setTarget(t)
        if (t == Target.SERVER) viewModelScope.launch { pollServerOnce() }
    }

    val nowPlaying: StateFlow<NowPlaying> get() = if (target.value == Target.SERVER) server else local

    fun playTracks(tracks: List<Track>, index: Int) {
        if (tracks.isEmpty()) return
        val b = base() ?: return
        if (target.value == Target.SERVER) {
            serverAction { api.serverPlay(tracks.map { it.id }, index) }
        } else {
            val c = controller ?: return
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
            c.setMediaItems(list.map { it.toMediaItem(b) }, start, 0L)
            c.prepare()
            c.play()
        }
    }

    fun togglePlay() {
        if (target.value == Target.SERVER) {
            // Server entscheidet anhand seines echten Zustands (kein Wettlauf mit veraltetem Poll)
            serverCommand("toggle")
        } else {
            val c = controller ?: return
            if (c.isPlaying) c.pause() else {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                c.play()
            }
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
    }

    /** Nach Verbindungsabbruch: lokale Wiedergabe an derselben Stelle fortsetzen. */
    fun resumeAfterError() {
        val c = controller ?: return
        viewModelScope.launch {
            val id = c.currentMediaItem?.mediaId
            // Heruntergeladener Titel braucht keinen Server. Sonst erst pruefen, ob Server erreichbar
            // und Sitzung gueltig ist – sonst klarer Hinweis statt stummem Fehler.
            if (id == null || !ora.offline.isDownloaded(id)) {
                if (!guard { api.player() }) {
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
        if (session.value != null) viewModelScope.launch { runCatching { info.value = api.info() } }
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
        if (session.value == null) return
        try {
            applyServer(api.player())
        } catch (e: ApiException) {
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
            connectionError.value = null
    }

    private fun updateLocal() {
        val c = controller ?: return
        val md = c.mediaMetadata
        local.value = local.value.copy(
            available = true,
            title = md.title?.toString(),
            artist = md.artist?.toString(),
            album = md.albumTitle?.toString(),
            coverUrl = md.artworkUri?.toString(),
            isPlaying = c.isPlaying,
            isBuffering = c.playbackState == Player.STATE_BUFFERING,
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

    private fun connectController() {
        val app = getApplication<Application>()
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    local.value = local.value.copy(
                        error = if (error.errorCode in NETWORK_ERRORS)
                            "Verbindung unterbrochen. Sobald Netz da ist: \"Fortsetzen\" tippen – es geht an derselben Stelle weiter."
                        else if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
                            "Server hat den Stream abgelehnt. Sitzung wird geprueft – ggf. neu anmelden, danach \"Fortsetzen\"."
                        else "Wiedergabefehler: ${error.errorCodeName}"
                    )
                }

                override fun onPlayerErrorChanged(error: PlaybackException?) {
                    // Abgelehnter Stream: pruefen, ob die Anmeldung abgelaufen ist (guard meldet dann "neu anmelden")
                    if (error?.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) {
                        viewModelScope.launch { guard { api.player() } }
                    }
                }

                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    local.value = local.value.copy(error = null)
                }
            })
            updateLocal()
        }, MoreExecutors.directExecutor())
    }

    override fun onCleared() {
        pollJob?.cancel()
        controller?.release()
        controller = null
    }

    private companion object {
        val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
    }
}
