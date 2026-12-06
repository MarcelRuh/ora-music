package app.oramusic.ui

import android.app.Application
import android.content.ComponentName
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.oramusic.OraApp
import app.oramusic.data.Album
import app.oramusic.data.AlbumDetail
import app.oramusic.data.ApiException
import app.oramusic.data.FolderDetail
import app.oramusic.data.PlayerState
import app.oramusic.data.SearchResult
import app.oramusic.data.ServerInfo
import app.oramusic.data.ServerUrl
import app.oramusic.data.Session
import app.oramusic.data.SpotifyDevice
import app.oramusic.data.SpotifyItem
import app.oramusic.data.SpotifyPlay
import app.oramusic.data.SpotifySearchResult
import app.oramusic.data.SpotifyPlayback
import app.oramusic.data.SpotifyStatus
import app.oramusic.data.Target
import app.oramusic.data.Track
import app.oramusic.playback.PlaybackService
import app.oramusic.playback.toMediaItem
import app.oramusic.spotify.SpotifyEngineState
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
)

data class SpotifyUi(
    val status: SpotifyStatus? = null,
    val devices: List<SpotifyDevice> = emptyList(),
    val playback: SpotifyPlayback? = null,
    val message: String? = null,
    val loading: Boolean = false,
)

enum class SpotifyShelf(val label: String) { NEW("Neu"), PLAYLISTS("Playlists"), LIKED("Lieblingssongs") }

data class SpotifyBrowse(
    val shelf: SpotifyShelf = SpotifyShelf.NEW,
    val items: List<SpotifyItem> = emptyList(),
    val nextOffset: Int? = null,
    val loading: Boolean = false,
    val loaded: Boolean = false,
)

data class SpotifySearchUi(
    val query: String = "",
    val result: SpotifySearchResult? = null,
    val loading: Boolean = false,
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

    val local = MutableStateFlow(NowPlaying())
    val server = MutableStateFlow(NowPlaying(available = false))
    private var serverState: PlayerState? = null

    val spotify = MutableStateFlow(SpotifyUi())
    val spotifyBrowse = MutableStateFlow(SpotifyBrowse())
    val spotifySearch = MutableStateFlow(SpotifySearchUi())

    /** Eingebauter Spotify-Player: dieses Handy spielt selbst (ohne Spotify-App). */
    val spotifyEngine: StateFlow<SpotifyEngineState> = ora.spotifyPlayer.state
    private var searchJob: Job? = null

    private var controller: MediaController? = null
    private var foreground = false
    private var pollJob: Job? = null
    private var spotifyVisible = false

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
            albums.value = emptyList()
            albumDetail.value = null
            folderDetail.value = null
            search.value = null
            ora.spotifyPlayer.release()
            spotify.value = SpotifyUi()
            spotifyBrowse.value = SpotifyBrowse()
            spotifySearch.value = SpotifySearchUi()
        }
    }

    // ---------------- Bibliothek ----------------

    fun refreshAll() {
        viewModelScope.launch {
            guard {
                info.value = api.info()
                libraryLoading.value = true
                albums.value = api.albums()
                connectionError.value = null
            }
            libraryLoading.value = false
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
        viewModelScope.launch { guard { albumDetail.value = api.album(id) } }
    }

    /** Ordner der lokalen Bibliothek oeffnen ("" = Musikordner). */
    fun openFolder(path: String) {
        folderError.value = null
        viewModelScope.launch {
            guard {
                try {
                    folderDetail.value = api.folder(path)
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
        viewModelScope.launch { guard { search.value = api.search(q.trim()) } }
    }

    /** Fuehrt einen Serveraufruf aus und uebersetzt Fehler in Hinweise fuer die Oberflaeche. */
    private suspend fun guard(block: suspend () -> Unit): Boolean = try {
        block(); true
    } catch (e: ApiException) {
        when {
            e.isUnauthorized -> {
                loginError.value = "Sitzung abgelaufen – bitte neu anmelden."
                ora.sessions.clearToken()
            }
            e.isNetwork -> connectionError.value =
                "Keine Verbindung zum Server. Internet/WLAN pruefen und \"Erneut versuchen\" tippen."
            else -> connectionError.value = e.message
        }
        false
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
            ora.spotifyPlayer.pause() // nicht doppelt abspielen
            c.setMediaItems(tracks.map { it.toMediaItem(b) }, index, 0L)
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
            // Erst pruefen, ob Server erreichbar und Sitzung gueltig ist – sonst klarer Hinweis statt stummem Fehler
            if (!guard { api.player() }) return@launch
            local.value = local.value.copy(error = null)
            c.prepare()
            c.play()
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
                    if (spotifyVisible && tick % 8 == 0) refreshSpotify(quiet = true)
                }
                tick++
                delay(500)
            }
        }
    }

    fun setSpotifyVisible(v: Boolean) {
        spotifyVisible = v
        if (v) refreshSpotify()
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
            )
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

    // ---------------- Spotify (Web API + eingebauter Player in der App) ----------------

    fun refreshSpotify(quiet: Boolean = false) {
        if (session.value == null) return
        viewModelScope.launch {
            if (!quiet) spotify.value = spotify.value.copy(loading = true)
            try {
                val st = api.spotifyStatus()
                var ui = spotify.value.copy(status = st, loading = false, message = st.nextStep)
                // Eingebauten Player nur starten, wenn der Zugang die Wiedergabe erlaubt (Scope "streaming").
                if (st.connected && st.streaming) ora.spotifyPlayer.start()
                else if (!st.connected) ora.spotifyPlayer.release()
                if (st.connected) {
                    val d = api.spotifyDevices()
                    val p = api.spotifyPlayback()
                    ui = ui.copy(devices = d.items, playback = p, message = p.nextStep ?: d.nextStep ?: st.nextStep)
                }
                spotify.value = ui
            } catch (e: ApiException) {
                when {
                    e.isUnauthorized -> guard { throw e }
                    // Spotify-Token abgelaufen/widerrufen: NICHT von ora-music abmelden, nur Spotify neu verbinden
                    e.isSpotifyDisconnected -> spotify.value = spotify.value.also { ora.spotifyPlayer.release() }.copy(
                        loading = false,
                        status = (spotify.value.status ?: SpotifyStatus()).copy(connected = false),
                        devices = emptyList(), playback = null,
                        message = "Spotify-Verbindung abgelaufen – bitte neu verbinden.",
                    )
                    else -> spotify.value = spotify.value.copy(loading = false, message = e.message)
                }
            }
        }
    }

    fun spotifyAuthorize(open: (String) -> Unit) {
        viewModelScope.launch {
            try { open(api.spotifyLogin().authorizeUrl) } catch (e: ApiException) {
                spotify.value = spotify.value.copy(message = e.message)
            }
        }
    }

    fun spotifyDisconnect() = viewModelScope.launch {
        ora.spotifyPlayer.release()
        runCatching { api.spotifyLogout() }
        spotifyBrowse.value = SpotifyBrowse()
        spotifySearch.value = SpotifySearchUi()
        refreshSpotify()
    }

    // ---------------- Spotify direkt in der App ----------------

    fun restartSpotifyPlayer() = ora.spotifyPlayer.restart()

    /** Suche mit kurzer Verzoegerung beim Tippen (spart Anfragen). */
    fun searchSpotify(q: String, immediate: Boolean = false) {
        spotifySearch.value = spotifySearch.value.copy(query = q)
        searchJob?.cancel()
        val text = q.trim()
        if (text.isEmpty()) {
            spotifySearch.value = SpotifySearchUi()
            return
        }
        searchJob = viewModelScope.launch {
            if (!immediate) delay(450)
            spotifySearch.value = spotifySearch.value.copy(loading = true)
            try {
                val r = api.spotifySearch(text)
                spotifySearch.value = spotifySearch.value.copy(result = r, loading = false)
            } catch (e: ApiException) {
                spotifySearch.value = spotifySearch.value.copy(loading = false)
                spotifyError(e)
            }
        }
    }

    fun loadShelf(shelf: SpotifyShelf, more: Boolean = false) {
        val cur = spotifyBrowse.value
        if (cur.loading) return
        if (more && (cur.shelf != shelf || cur.nextOffset == null)) return
        if (!more && cur.shelf == shelf && cur.loaded) return
        val offset = if (more) cur.nextOffset ?: 0 else 0
        spotifyBrowse.value = if (more) cur.copy(loading = true) else SpotifyBrowse(shelf = shelf, loading = true)
        viewModelScope.launch {
            try {
                val page = when (shelf) {
                    SpotifyShelf.NEW -> api.spotifyNew(offset)
                    SpotifyShelf.PLAYLISTS -> api.spotifyPlaylists(offset)
                    SpotifyShelf.LIKED -> api.spotifyLiked(offset)
                }
                val before = if (more) spotifyBrowse.value.items else emptyList()
                spotifyBrowse.value = SpotifyBrowse(shelf, before + page.items, page.nextOffset, loading = false, loaded = true)
            } catch (e: ApiException) {
                spotifyBrowse.value = spotifyBrowse.value.copy(loading = false)
                spotifyError(e)
            }
        }
    }

    fun reloadShelf() {
        val shelf = spotifyBrowse.value.shelf
        spotifyBrowse.value = SpotifyBrowse(shelf = shelf)
        loadShelf(shelf)
    }

    /** Titelliste ab [index] auf diesem Handy abspielen (max. 100 Titel, Spotify-Grenze). */
    fun playSpotifyTracks(items: List<SpotifyItem>, index: Int) {
        val tracks = items.filter { it.kind == "track" || it.kind == "episode" }
        val chosen = items.getOrNull(index) ?: return
        val start = tracks.indexOf(chosen).coerceAtLeast(0)
        val from = (start - 50).coerceAtLeast(0)
        val window = tracks.subList(from, (from + 100).coerceAtMost(tracks.size))
        playSpotify(SpotifyPlay(uris = window.map { it.uri }, offset = start - from))
    }

    /** Album, Playlist oder Kuenstler (Top-Titel) auf diesem Handy abspielen. */
    fun playSpotifyContext(item: SpotifyItem) = playSpotify(SpotifyPlay(contextUri = item.uri))

    /** Laufende Spotify-Wiedergabe (z. B. vom PC) auf dieses Handy holen. */
    fun spotifyHere() {
        val id = ownSpotifyDevice() ?: return
        controller?.pause()
        ora.spotifyPlayer.activate()
        spotifyAction { api.spotifyTransfer(id) }
    }

    fun spotifyToggle() {
        if (spotifyOwnActive()) {
            if (!spotifyEngine.value.isPlaying) controller?.pause()
            ora.spotifyPlayer.activate()
            ora.spotifyPlayer.toggle()
        } else spotifyCommand("toggle")
    }

    fun spotifyNext() { if (spotifyOwnActive()) ora.spotifyPlayer.next() else spotifyCommand("next") }
    fun spotifyPrevious() { if (spotifyOwnActive()) ora.spotifyPlayer.previous() else spotifyCommand("previous") }
    fun spotifySeek(ms: Long) { if (spotifyOwnActive()) ora.spotifyPlayer.seek(ms) }

    private fun spotifyOwnActive(): Boolean = spotifyEngine.value.active && spotifyEngine.value.deviceId != null

    private fun ownSpotifyDevice(): String? {
        val e = spotifyEngine.value
        if (e.deviceId == null) {
            spotify.value = spotify.value.copy(
                message = when (e.status) {
                    SpotifyEngineState.Status.ERROR -> e.error ?: "Der Spotify-Player in der App läuft nicht."
                    SpotifyEngineState.Status.OFF -> "Spotify ist noch nicht für die Wiedergabe in der App verbunden."
                    else -> "Der Spotify-Player startet noch – gleich noch einmal tippen."
                }
            )
            if (e.status == SpotifyEngineState.Status.OFF && spotify.value.status?.streaming == true) ora.spotifyPlayer.start()
            return null
        }
        return e.deviceId
    }

    private fun playSpotify(req: SpotifyPlay) {
        val id = ownSpotifyDevice() ?: return
        controller?.pause() // eigene Musik anhalten – nicht doppelt abspielen
        ora.spotifyPlayer.activate()
        viewModelScope.launch {
            val body = req.copy(deviceId = id)
            try {
                try {
                    api.spotifyPlay(body)
                } catch (e: ApiException) {
                    // Direkt nach dem Start kennt Spotify das neue Geraet manchmal noch nicht.
                    if (e.status != 404 && e.status != 502) throw e
                    delay(1200)
                    api.spotifyPlay(body)
                }
                spotify.value = spotify.value.copy(message = null)
            } catch (e: ApiException) {
                spotifyError(e)
            }
        }
    }

    private fun spotifyError(e: ApiException) {
        when {
            e.isUnauthorized -> viewModelScope.launch { guard { throw e } }
            e.isSpotifyDisconnected -> refreshSpotify()
            else -> spotify.value = spotify.value.copy(message = e.message)
        }
    }

    fun spotifyTransfer(deviceId: String) = spotifyAction { api.spotifyTransfer(deviceId) }
    fun spotifyCommand(cmd: String) = spotifyAction { api.spotifyCommand(cmd) }

    private fun spotifyAction(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                spotify.value = spotify.value.copy(message = null)
                delay(700) // Spotify braucht kurz, bis der neue Zustand gemeldet wird
            } catch (e: ApiException) {
                spotify.value = spotify.value.copy(message = e.message)
            }
            refreshSpotify(quiet = true)
        }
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
