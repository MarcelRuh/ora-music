package app.oramusic.playback

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.audiofx.LoudnessEnhancer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import app.oramusic.MainActivity
import app.oramusic.OraApp
import app.oramusic.data.ApiClient
import app.oramusic.data.ApiException
import app.oramusic.data.ServerUrl
import app.oramusic.data.Track
import app.oramusic.offline.OfflineKeys
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Ein Dienst fuer alles: Handy-App, Sperrbildschirm/Benachrichtigung und Android Auto
 * verbinden sich mit derselben MediaLibrarySession und steuern denselben ExoPlayer.
 */
@UnstableApi
class PlaybackService : MediaLibraryService() {

    private lateinit var player: ExoPlayer
    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val app get() = application as OraApp
    private val api: ApiClient get() = app.api
    private val base: String? get() = app.sessions.session.value?.serverUrl

    /** Warteschlange fuer "Wiedergabe fortsetzen" (nur Titel-IDs, keine Zugangsdaten). */
    private val resumePrefs by lazy { getSharedPreferences("ora_resume", Context.MODE_PRIVATE) }

    /**
     * Datensparmodus: pro Titel einmal entschieden (0 = Original, sonst kbit/s), damit ein
     * laufender Stream nie mitten im Titel das Format wechselt (z. B. beim Wechsel WLAN -> Mobil).
     */
    private val streamChoice = ConcurrentHashMap<String, Int>()

    /** Merkt waehrend der Wiedergabe regelmaessig die Position. */
    private var positionJob: Job? = null

    /** Bis dahin gilt der Server als nicht erreichbar (elapsedRealtime). */
    private var serverDownUntil = 0L

    /** Hebt leise Titel an (Lautstaerke angleichen); leiser geht ueber player.volume. */
    private var enhancer: LoudnessEnhancer? = null

    override fun onCreate() {
        super.onCreate()
        val httpFactory = OkHttpDataSource.Factory(app.mediaHttp)
        // Heruntergeladene Titel kommen aus dem Offline-Speicher, alles andere wie bisher vom Server.
        // Der Player schreibt selbst nichts in den Cache (das machen nur die Offline-Downloads).
        val cached = CacheDataSource.Factory()
            .setCache(app.offline.cache)
            .setUpstreamDataSourceFactory(DefaultDataSource.Factory(this, httpFactory))
            .setCacheWriteDataSinkFactory(null)
            .setCacheKeyFactory { spec ->
                // Umgewandelte Streams (?bitrate=) nie mit der heruntergeladenen Original-Datei mischen
                if (PlaybackTuning.hasBitrate(spec.uri.query)) spec.uri.toString()
                else OfflineKeys.trackIdFromPath(spec.uri.path)?.let { OfflineKeys.cacheKey(it) }
                    ?: spec.key ?: spec.uri.toString()
            }
        // Datensparmodus: auf mobilen Daten den Server um eine kleinere MP3 bitten
        val dataSource = ResolvingDataSource.Factory(cached) { spec -> withDataSaver(spec) }
        // Umgewandelte MP3s haben keinen Xing-Header: Spulen ueber die konstante Bitrate
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource, extractors))
            // Audiofokus: bei Anrufen/Navigationsansagen pausieren bzw. leiser, danach fortsetzen
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // Kopfhoerer/Bluetooth getrennt -> pausieren
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                saveResume()
                applyGain()
                pruneStreamChoices()
            }
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                releaseEnhancer()
                applyGain()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                positionJob?.cancel()
                if (isPlaying) positionJob = scope.launch { keepPosition() } else saveResume()
            }
            // Zufall/Wiederholen geaendert (App, Auto oder Benachrichtigung): Knoepfe aktualisieren
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = refreshModeButtons()
            override fun onRepeatModeChanged(repeatMode: Int) = refreshModeButtons()
            override fun onPlayerError(error: PlaybackException) {
                // Umgewandelter Stream abgelehnt: einmal mit dem Original weiter.
                // Ohne Netz: nicht heruntergeladene Titel ueberspringen.
                if (!retryWithOriginal(error)) skipToDownloaded(error)
            }
        })

        player.addListener(RetryAfterSkip(player))

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(open)
            .setBitmapLoader(coverLoader())
            .build()
        // Schalter "Lautstaerke angleichen" wirkt sofort auf den laufenden Titel
        scope.launch { app.playbackPrefs.normalize.collect { applyGain() } }
    }

    /** Cover fuer Benachrichtigung und Sperrbildschirm, zu Downloads auch ohne Netz. */
    private fun coverLoader() = DataSourceBitmapLoader.Builder(this)
        .setDataSourceFactory(DefaultDataSource.Factory(this, OkHttpDataSource.Factory(app.offline.covers.client)))
        // Wie die Voreinstellung von Media3: grob vorverkleinern, genau verkleinert die Sitzung selbst
        .setMaximumOutputDimension(MediaSession.getBitmapDimensionLimit(this) * 2 - 1)
        .build()

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveResume()
        // App weggewischt: laufende Wiedergabe behalten, sonst Dienst beenden
        // (auch am Ende der Warteschlange und nach einem Fehler laeuft nichts mehr)
        val running = player.playWhenReady && player.mediaItemCount > 0 &&
            player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE
        if (!running) stopSelf()
    }

    override fun onDestroy() {
        saveResume()
        scope.cancel()
        releaseEnhancer()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    private val shuffleCommand = SessionCommand(CMD_SHUFFLE, Bundle.EMPTY)
    private val repeatCommand = SessionCommand(CMD_REPEAT, Bundle.EMPTY)

    /** Zusatzknoepfe fuer Android Auto und Benachrichtigung: Zufall und Wiederholen. */
    private fun modeButtons(): List<CommandButton> {
        val shuffle = player.shuffleModeEnabled
        val (repeatIcon, repeatName) = when (player.repeatMode) {
            Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL to "Alle wiederholen"
            Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE to "Titel wiederholen"
            else -> CommandButton.ICON_REPEAT_OFF to "Wiederholen aus"
        }
        return listOf(
            CommandButton.Builder(if (shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
                .setDisplayName(if (shuffle) "Zufall an" else "Zufall aus")
                .setSessionCommand(shuffleCommand)
                .build(),
            CommandButton.Builder(repeatIcon)
                .setDisplayName(repeatName)
                .setSessionCommand(repeatCommand)
                .build(),
        )
    }

    private fun refreshModeButtons() {
        session?.setMediaButtonPreferences(modeButtons())
    }

    private fun saveResume() {
        if (!::player.isInitialized) return
        // Fenster von hoechstens MAX_RESUME Titeln um den aktuellen Titel
        val cur = player.currentMediaItemIndex
        val window = QueueLogic.resumeWindow(player.mediaItemCount, cur, MAX_RESUME)
        val ids = window.map { player.getMediaItemAt(it).mediaId }
        if (ids.isEmpty() || ids.any { !BrowseIds.isValidTrackId(it) }) return
        val owner = app.sessions.session.value // null beim Abmelden: die Angabe von vorher stehen lassen
        resumePrefs.edit {
            if (owner != null) { putString("server", owner.serverUrl); putString("user", owner.username) }
            putString("ids", ids.joinToString(","))
            putInt("index", (cur - window.first).coerceIn(0, ids.size - 1))
            putLong("position", player.currentPosition.coerceAtLeast(0))
        }
    }

    /**
     * Waehrend der Wiedergabe die Position regelmaessig merken: Beendet Android den Prozess,
     * geht ein langer Titel (Mix, Hoerbuch) sonst wieder von vorn los.
     */
    private suspend fun keepPosition() {
        while (true) {
            delay(POSITION_SAVE_MS)
            resumePrefs.edit { putLong("position", player.currentPosition.coerceAtLeast(0)) }
        }
    }

    /**
     * Datensparmodus: Kann der Server gerade nicht umwandeln (503, ausgelastet oder ffmpeg fehlt),
     * denselben Titel an derselben Stelle als Original spielen statt stehenzubleiben.
     */
    private fun retryWithOriginal(error: PlaybackException): Boolean {
        val id = player.currentMediaItem?.mediaId ?: return false
        val status = generateSequence<Throwable>(error) { it.cause }.take(8)
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        if (!PlaybackTuning.retryOriginal(streamChoice[id], status)) return false
        streamChoice[id] = 0
        player.prepare()
        return true
    }

    /**
     * Bricht ein nicht heruntergeladener Titel wegen fehlendem Netz ab, mit dem naechsten
     * heruntergeladenen Titel der Warteschlange weitermachen (beachtet Zufall).
     */
    private fun skipToDownloaded(error: PlaybackException) {
        if (error.errorCode !in NETWORK_ERRORS) return
        val offline = app.offline
        val cur = player.currentMediaItem?.mediaId ?: return
        if (offline.isDownloaded(cur)) return
        val tl = player.currentTimeline
        var i = player.currentMediaItemIndex
        repeat(player.mediaItemCount - 1) {
            i = tl.getNextWindowIndex(i, Player.REPEAT_MODE_ALL, player.shuffleModeEnabled)
            if (i == C.INDEX_UNSET) return
            if (offline.isDownloaded(player.getMediaItemAt(i).mediaId)) {
                player.seekTo(i, 0L)
                player.prepare()
                return
            }
        }
    }

    /** Stream-Adresse je nach Datensparmodus um ?bitrate= ergaenzen (laeuft im Lade-Thread). */
    private fun withDataSaver(spec: DataSpec): DataSpec {
        val id = OfflineKeys.trackIdFromPath(spec.uri.path) ?: return spec
        if (PlaybackTuning.hasBitrate(spec.uri.query)) return spec
        val kbps = streamChoice.computeIfAbsent(id) { chooseKbps(it) }
        if (kbps <= 0) return spec
        return spec.withUri(PlaybackTuning.withBitrate(spec.uri.toString(), kbps).toUri())
    }

    private fun chooseKbps(id: String): Int {
        val prefs = app.playbackPrefs
        val metered = getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false
        return PlaybackTuning.streamKbps(prefs.dataSaver.value, metered, app.offline.isStored(id), prefs.kbps.value) ?: 0
    }

    /** Nur die Entscheidungen fuer den laufenden und den naechsten Titel behalten. */
    private fun pruneStreamChoices() {
        val keep = HashSet<String>()
        player.currentMediaItem?.mediaId?.let(keep::add)
        val next = player.nextMediaItemIndex
        if (next != C.INDEX_UNSET) keep += player.getMediaItemAt(next).mediaId
        streamChoice.keys.retainAll(keep)
    }

    /** Lautstaerke angleichen: leise Titel anheben, laute absenken (Messwert vom Server). */
    private fun applyGain() {
        if (!::player.isInitialized) return
        val extras = player.currentMediaItem?.mediaMetadata?.extras
        val db = if (extras != null && extras.containsKey(BrowseIds.EXTRA_GAIN)) extras.getDouble(BrowseIds.EXTRA_GAIN) else null
        val plan = PlaybackTuning.gain(db, app.playbackPrefs.normalize.value)
        player.volume = plan.volume
        setBoost(plan.boostMb)
    }

    private fun setBoost(mb: Int) {
        try {
            if (mb <= 0) {
                enhancer?.enabled = false
                return
            }
            val sessionId = player.audioSessionId
            if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
            val e = enhancer ?: LoudnessEnhancer(sessionId).also { enhancer = it }
            e.setTargetGain(mb)
            e.enabled = true
        } catch (e: RuntimeException) {
            // Effekt auf diesem Geraet nicht verfuegbar: dann nur absenken, nie anheben
            releaseEnhancer()
        }
    }

    private fun releaseEnhancer() {
        try { enhancer?.release() } catch (_: RuntimeException) { }
        enhancer = null
    }

    /** Hat das Handy gerade gar kein Internet? */
    private fun networkDown(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Serveraufruf; ohne Netz stattdessen die heruntergeladene Kopie.
     * Gibt es keine (null), bleibt es beim Fehler wie bisher.
     */
    private suspend fun <T : Any> orOffline(fallback: () -> T?, block: suspend () -> T): T {
        // Server eben erst nicht erreicht (z. B. unterwegs ohne VPN): nicht bei jeder Ebene in Auto
        // wieder auf die Zeitueberschreitung warten.
        if (networkDown() || SystemClock.elapsedRealtime() < serverDownUntil) {
            app.offline.awaitLoaded()
            fallback()?.let { return it }
        }
        return try {
            block().also { serverDownUntil = 0L }
        } catch (e: ApiException) {
            if (!e.isNetwork) throw e
            serverDownUntil = SystemClock.elapsedRealtime() + SERVER_DOWN_MS
            app.offline.awaitLoaded()
            fallback() ?: throw e
        }
    }

    /** Titelsuche auf dem Server, ohne Netz in der heruntergeladenen Musik. */
    private suspend fun searchTracks(query: String): List<Track> = orOffline({
        app.offline.downloadedTracks().takeIf { it.isNotEmpty() }?.filter { QueueLogic.matches(it, query) }
    }) { api.search(query).tracks }

    /** Warteschlange fuer eine Sprachsuche ("Spiel ..."); leer, wenn nichts passt. */
    private suspend fun searchQueue(query: String, extras: Bundle?): List<Track> {
        val artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST)
        val terms = QueueLogic.searchTerms(
            query, extras?.getString(MediaStore.EXTRA_MEDIA_TITLE), extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM), artist,
        )
        for (term in terms) {
            val found = offlineQueue(searchTracks(term))
            if (found.isNotEmpty()) return QueueLogic.preferArtist(found, artist)
        }
        return emptyList()
    }

    /** Ohne Netz nur heruntergeladene Titel einreihen (leer = alle behalten, Fehler kommt vom Player). */
    private fun offlineQueue(tracks: List<Track>): List<Track> {
        if (!networkDown()) return tracks
        return app.offline.playable(tracks).ifEmpty { tracks }
    }

    /** Stream-URL immer selbst bauen – nie eine von aussen gelieferte URI uebernehmen. */
    private fun Track.toSafeMediaItem(b: String): MediaItem =
        toMediaItem(b).buildUpon().setUri(ServerUrl.resolve(b, "/api/tracks/$id/stream")).build()

    private fun errorCode(e: ApiException): Int =
        if (e.isUnauthorized) SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED else SessionError.ERROR_IO

    private val controllerPolicy by lazy {
        ControllerPolicy(
            ownUid = Process.myUid(),
            ownPackage = packageName,
            packagesOf = { uid -> runCatching { packageManager.getPackagesForUid(uid) }.getOrNull()?.toSet().orEmpty() },
            controlsMedia = { uid ->
                // Prozess-ID unbekannt (-1): die Berechtigung haengt allein an der UID
                checkPermission(Manifest.permission.MEDIA_CONTENT_CONTROL, -1, uid) == PackageManager.PERMISSION_GRANTED
            },
            isGenuineCarApp = ::isGenuineCarApp,
        )
    }

    /** Vorinstalliert (Android Auto ab Android 10, Automotive) oder von Google signiert (Android Auto aus dem Play Store). */
    private fun isGenuineCarApp(name: String, uid: Int): Boolean {
        val info = runCatching { packageManager.getApplicationInfo(name, 0) }.getOrNull() ?: return false
        if (uid >= 0 && info.uid != uid) return false
        if (info.flags and ApplicationInfo.FLAG_SYSTEM != 0) return true
        if (name != ControllerPolicy.ANDROID_AUTO) return false
        // AndroidX prüft auch unter Android 8 die Signatur anhand des Paketnamens.
        return runCatching {
            val trusted = ControllerPolicy.androidAutoCertificates()
            val sha256 = java.security.MessageDigest.getInstance("SHA-256")
            PackageInfoCompat.getSignatures(packageManager, name).any { signature ->
                val digest = sha256.digest(signature.toByteArray())
                trusted.any { it.contentEquals(digest) }
            }
        }.getOrDefault(false)
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        /**
         * Zuletzt angezeigte Titellisten (Ordner, Album, Playlist, Suche ...). Waehlt Android Auto
         * daraus einen Titel, kommt genau diese Liste in die Warteschlange – so laeuft ein Ordner
         * wie "Remix1" komplett. Mehrere, weil Auto beim Zurueckgehen nicht erneut nachfragt.
         */
        private val browsed = BrowsedLists()
        private val lastSearch = LastSearch(now = SystemClock::elapsedRealtime)

        /** Nur die eigene App, System-UI/Benachrichtigung und Android Auto duerfen verbinden. */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val allowed = controllerPolicy.allows(
                packageName = controller.packageName,
                uid = controller.uid,
                trusted = controller.isTrusted,
                car = session.isAutoCompanionController(controller) || session.isAutomotiveController(controller),
            )
            if (!allowed) return MediaSession.ConnectionResult.reject()
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(shuffleCommand)
                .add(repeatCommand)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(commands)
                .setMediaButtonPreferences(modeButtons())
                .build()
        }

        /** Zufall an/aus und Wiederholen (aus -> alle -> Titel -> aus) aus Auto/Benachrichtigung. */
        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CMD_SHUFFLE -> player.shuffleModeEnabled = !player.shuffleModeEnabled
                CMD_REPEAT -> player.repeatMode = when (player.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = Bundle().apply {
                // Android Auto: Alben als Raster, Titel als Liste
                putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", 2)
                putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
                putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
            }
            val root = folderItem(BrowseIds.ROOT, "ORA Music", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            return Futures.immediateFuture(
                LibraryResult.ofItem(root, LibraryParams.Builder().setExtras(extras).build())
            )
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val b = base
            if (b == null) {
                // Anmeldung erfolgt vor der Fahrt auf dem Handy
                return@future LibraryResult.ofItemList(
                    listOf(folderItem(BrowseIds.LOGIN_HINT, "Bitte zuerst ORA Music auf dem Handy anmelden", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)),
                    params,
                )
            }
            try {
                if (parentId == BrowseIds.TRACKS) {
                    // Ohne Netz: die heruntergeladenen Titel
                    val local: () -> List<MediaItem>? = {
                        app.offline.downloadedTracks().takeIf { it.isNotEmpty() }?.let { t ->
                            browsed.remember(parentId, t)
                            pageOf(t.map { it.toSafeMediaItem(b) }, page, pageSize)
                        }
                    }
                    return@future LibraryResult.ofItemList(orOffline(local) { allTracksPage(b, page, pageSize) }, params)
                }
                val items: List<MediaItem> = when {
                    parentId == BrowseIds.ROOT -> listOf(
                        folderItem(BrowseIds.FOLDERS, "Ordner", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, listStyle = true),
                        folderItem(BrowseIds.ALBUMS, "Alben", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                        // Auto zeigt hoechstens 4 Reiter: Favoriten liegen deshalb unter "Playlists"
                        folderItem(BrowseIds.PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, listStyle = true),
                        folderItem(BrowseIds.TRACKS, "Alle Titel", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    )
                    parentId == BrowseIds.ALBUMS -> orOffline({ app.offline.albums().takeIf { it.isNotEmpty() } }) { api.albums() }
                        .map { it.toMediaItem(b) }
                    parentId == BrowseIds.PLAYLISTS -> {
                        val offline = app.offline
                        // Ohne Netz: nur Favoriten, wenn sie heruntergeladen werden
                        val lists = orOffline({ offline.playlists().takeIf { it.isNotEmpty() || offline.isPinned(OfflineKeys.FAVORITES) } }) {
                            api.playlists()
                        }
                        val downloads = if (offline.downloaded.value.isNotEmpty())
                            listOf(folderItem(BrowseIds.DOWNLOADS, "Heruntergeladen", MediaMetadata.MEDIA_TYPE_PLAYLIST, listStyle = true))
                        else emptyList()
                        listOf(folderItem(BrowseIds.FAVORITES, "Favoriten", MediaMetadata.MEDIA_TYPE_PLAYLIST, listStyle = true)) +
                            downloads + lists.map { it.toMediaItem(b) }
                    }
                    parentId == BrowseIds.DOWNLOADS -> app.offline.also { it.awaitLoaded() }.downloadedTracks()
                        .also { browsed.remember(parentId, it) }.map { it.toSafeMediaItem(b) }
                    parentId == BrowseIds.FAVORITES -> orOffline({ app.offline.favorites()?.let { app.offline.playable(it) } }) { api.favorites() }
                        .also { browsed.remember(parentId, it) }.map { it.toSafeMediaItem(b) }
                    BrowseIds.isPlaylist(parentId) -> {
                        val id = BrowseIds.playlistId(parentId)
                            ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                        orOffline({ app.offline.playlist(id)?.let { app.offline.playable(it.tracks) } }) { api.playlist(id).tracks }
                            .also { browsed.remember(parentId, it) }.map { it.toSafeMediaItem(b) }
                    }
                    BrowseIds.isAlbum(parentId) -> orOffline({ app.offline.album(parentId)?.let { app.offline.playable(it.tracks) } }) {
                        api.album(parentId).tracks
                    }.also { browsed.remember(parentId, it) }.map { it.toSafeMediaItem(b) }
                    BrowseIds.isFolder(parentId) -> {
                        val path = BrowseIds.folderPath(parentId)
                            ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                        val f = orOffline({
                            (if (path.isEmpty()) app.offline.rootFolder() else app.offline.folder(path))
                                ?.let { it.copy(tracks = app.offline.playable(it.tracks)) }
                        }) { api.folder(path) }
                        browsed.remember(parentId, f.tracks)
                        f.folders.map { it.toMediaItem(b) } + f.tracks.map { it.toSafeMediaItem(b) }
                    }
                    else -> emptyList()
                }
                LibraryResult.ofItemList(pageOf(items, page, pageSize), params)
            } catch (e: ApiException) {
                LibraryResult.ofError(errorCode(e))
            }
        }

        /** "Alle Titel" seitenweise vom Server holen (Auto fragt oft mit sehr grosser pageSize). */
        private suspend fun allTracksPage(b: String, page: Int, pageSize: Int): List<MediaItem> {
            val size = pageSize.coerceIn(1, MAX_ALL)
            var offset = page.toLong() * pageSize.toLong()
            val out = ArrayList<Track>()
            while (out.size < size) {
                val chunk = api.tracks(limit = minOf(500, size - out.size), offset = offset).items
                if (chunk.isEmpty()) break
                out += chunk
                offset += chunk.size
            }
            browsed.remember(BrowseIds.TRACKS, out, append = page > 0)
            return out.map { it.toSafeMediaItem(b) }
        }

        private fun pageOf(items: List<MediaItem>, page: Int, pageSize: Int): List<MediaItem> {
            val from = page.toLong() * pageSize.toLong()
            if (from >= items.size) return emptyList()
            return items.drop(from.toInt()).take(pageSize)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            val b = base ?: return@future LibraryResult.ofError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED)
            try {
                when {
                    BrowseIds.isValidTrackId(mediaId) ->
                        LibraryResult.ofItem(orOffline({ app.offline.track(mediaId) }) { api.track(mediaId) }.toSafeMediaItem(b), null)
                    BrowseIds.isAlbum(mediaId) ->
                        LibraryResult.ofItem(orOffline({ app.offline.album(mediaId)?.album }) { api.album(mediaId).album }.toMediaItem(b), null)
                    mediaId == BrowseIds.DOWNLOADS -> LibraryResult.ofItem(
                        folderItem(mediaId, "Heruntergeladen", MediaMetadata.MEDIA_TYPE_PLAYLIST, listStyle = true), null,
                    )
                    mediaId == BrowseIds.PLAYLISTS -> LibraryResult.ofItem(
                        folderItem(mediaId, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, listStyle = true), null,
                    )
                    mediaId == BrowseIds.FAVORITES -> LibraryResult.ofItem(
                        folderItem(mediaId, "Favoriten", MediaMetadata.MEDIA_TYPE_PLAYLIST, listStyle = true), null,
                    )
                    BrowseIds.isPlaylist(mediaId) -> {
                        val id = BrowseIds.playlistId(mediaId)
                            ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                        LibraryResult.ofItem(orOffline({ app.offline.playlist(id)?.playlist }) { api.playlist(id).playlist }.toMediaItem(b), null)
                    }
                    BrowseIds.isFolder(mediaId) -> {
                        val path = BrowseIds.folderPath(mediaId)
                            ?: return@future LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                        val f = orOffline({ if (path.isEmpty()) app.offline.rootFolder() else app.offline.folder(path) }) { api.folder(path) }
                        val title = if (path.isEmpty()) "Ordner" else f.name
                        LibraryResult.ofItem(folderItem(mediaId, title, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, listStyle = true), null)
                    }
                    else -> LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                }
            } catch (e: ApiException) {
                LibraryResult.ofError(errorCode(e))
            }
        }

        // Suche aus Android Auto (lokale Bibliothek)
        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = scope.future {
            val b = base ?: return@future LibraryResult.ofError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED)
            try {
                val found = searchTracks(query).also { lastSearch.put(b, query, it) }
                session.notifySearchResultChanged(browser, query, found.size, params)
                LibraryResult.ofVoid()
            } catch (e: ApiException) {
                LibraryResult.ofError(errorCode(e))
            }
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val b = base ?: return@future LibraryResult.ofError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED)
            try {
                val found = lastSearch.get(b, query) ?: searchTracks(query).also { lastSearch.put(b, query, it) }
                browsed.remember("search", found)
                val items = found.map { it.toSafeMediaItem(b) }
                LibraryResult.ofItemList(pageOf(items, page, pageSize), params)
            } catch (e: ApiException) {
                LibraryResult.ofError(errorCode(e))
            }
        }

        /** Von Controllern (z. B. Android Auto) kommen oft nur IDs: Stream-URLs selbst ergaenzen. */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            resolve(mediaItems).toMutableList()
        }

        /**
         * Wird in Android Auto ein einzelner Titel gewaehlt, das ganze Album in die Warteschlange legen,
         * damit "Naechster Titel" am Lenkrad funktioniert.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val b = base
            val single = mediaItems.singleOrNull()
            // Einzelner Titel ohne URI (Auto/Sperrbildschirm): ganzes Album einreihen
            if (b != null && single != null && single.localConfiguration == null && BrowseIds.isValidTrackId(single.mediaId)) {
                // Titel aus einer zuletzt geoeffneten Liste: diese Liste einreihen
                val list = offlineQueue(browsed.find(single.mediaId).orEmpty())
                val pos = list.indexOfFirst { it.id == single.mediaId }
                if (pos >= 0) {
                    return@future MediaSession.MediaItemsWithStartPosition(
                        list.map { it.toSafeMediaItem(b) }, pos, startPositionMs,
                    )
                }
                try {
                    val t = orOffline({ app.offline.track(single.mediaId) }) { api.track(single.mediaId) }
                    val albumId = t.albumId
                    if (albumId != null) {
                        val tracks = offlineQueue(orOffline({ app.offline.album(albumId)?.tracks }) { api.album(albumId).tracks })
                        val idx = QueueLogic.startIndex(tracks.map { it.id }, t.id)
                        return@future MediaSession.MediaItemsWithStartPosition(
                            tracks.map { it.toSafeMediaItem(b) }, idx, startPositionMs,
                        )
                    }
                } catch (_: ApiException) { /* unten einzeln aufloesen */ }
            }
            if (b != null && single != null && BrowseIds.isAlbum(single.mediaId)) {
                val tracks = try {
                    offlineQueue(orOffline({ app.offline.album(single.mediaId)?.tracks }) { api.album(single.mediaId).tracks })
                } catch (_: ApiException) { emptyList() }
                if (tracks.isEmpty()) throw UnsupportedOperationException("Album nicht verfügbar")
                return@future MediaSession.MediaItemsWithStartPosition(tracks.map { it.toSafeMediaItem(b) }, 0, C.TIME_UNSET)
            }
            // "Spiel Musik" ohne Suchbegriff: da weitermachen, wo zuletzt gehoert wurde
            if (b != null && single != null && isVoiceSearch(single) && single.requestMetadata.searchQuery.isNullOrBlank()) {
                return@future restoreQueue(b) ?: anyQueue(b)
            }
            val resolved = resolve(mediaItems)
            // Nichts gefunden: Fehler melden – die laufende Warteschlange bleibt dann erhalten
            if (resolved.isEmpty() && mediaItems.isNotEmpty()) {
                throw UnsupportedOperationException("Kein abspielbarer Titel gefunden")
            }
            val idx = if (resolved.isEmpty()) C.INDEX_UNSET else startIndex.coerceIn(0, resolved.size - 1)
            MediaSession.MediaItemsWithStartPosition(resolved, idx, startPositionMs)
        }

        /**
         * Nur gueltige Titel-IDs annehmen und die Stream-URI immer selbst bauen.
         * Fehlen Metadaten (nur ID geliefert), werden sie vom Server nachgeladen.
         * Sprachsuche (Google Assistant/Android Auto) liefert statt einer ID einen Suchbegriff.
         */
        private suspend fun resolve(items: List<MediaItem>): List<MediaItem> {
            val b = base ?: return emptyList()
            // Mehrere Titel nur mit ID: Angaben gesammelt holen statt für jeden einzeln
            val bare = items.filter { it.mediaMetadata.title.isNullOrBlank() && BrowseIds.isValidTrackId(it.mediaId) }
                .map { it.mediaId }.distinct()
            val details = if (bare.size > 1) tracksById(bare).tracks else emptyMap()
            return items.flatMap { item ->
                val query = item.requestMetadata.searchQuery
                if (isVoiceSearch(item) && !query.isNullOrBlank()) {
                    try {
                        searchQueue(query, item.requestMetadata.extras).map { it.toSafeMediaItem(b) }
                    } catch (_: ApiException) { emptyList() }
                } else listOfNotNull(details[item.mediaId]?.toSafeMediaItem(b) ?: resolveOne(b, item, retry = bare.size <= 1))
            }
        }

        /** Angaben zu Titeln: heruntergeladene vom Handy, die übrigen gesammelt vom Server. */
        private suspend fun tracksById(ids: List<String>): FoundTracks {
            app.offline.awaitLoaded()
            val local = ids.mapNotNull { app.offline.track(it) }.associateBy { it.id }
            val rest = ids.filter { it !in local }
            if (rest.isEmpty() || networkDown()) return FoundTracks(local, networkDown())
            return try {
                FoundTracks(local + api.lookupTracks(rest).tracks, false)
            } catch (e: ApiException) {
                FoundTracks(local, e.isNetwork)
            }
        }

        private fun isVoiceSearch(item: MediaItem): Boolean =
            item.localConfiguration == null && item.requestMetadata.searchQuery != null && !BrowseIds.isValidTrackId(item.mediaId)

        private suspend fun resolveOne(b: String, item: MediaItem, retry: Boolean): MediaItem? {
            val id = item.mediaId
            if (!BrowseIds.isValidTrackId(id)) return null
            val uri = ServerUrl.resolve(b, "/api/tracks/$id/stream")
            return if (item.mediaMetadata.title.isNullOrBlank()) {
                if (!retry) null else try { orOffline({ app.offline.track(id) }) { api.track(id) }.toSafeMediaItem(b) } catch (_: ApiException) { null }
            } else {
                item.buildUpon().setUri(uri).build()
            }
        }

        /** Medientaste/Bluetooth/Auto nach Neustart: letzte Warteschlange wiederherstellen. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val b = base ?: throw UnsupportedOperationException("Nicht angemeldet")
            restoreQueue(b) ?: throw UnsupportedOperationException("Keine letzte Wiedergabe")
        }

        /** Letzte Warteschlange samt Position; null, wenn es keine gibt oder nichts davon mehr da ist. */
        private suspend fun restoreQueue(b: String): MediaSession.MediaItemsWithStartPosition? {
            val owner = app.sessions.session.value
            if (!QueueLogic.mayResume(
                    resumePrefs.getString("server", null), resumePrefs.getString("user", null),
                    owner?.serverUrl, owner?.username,
                )
            ) return null
            val ids = resumePrefs.getString("ids", null)?.split(',')?.filter { BrowseIds.isValidTrackId(it) }.orEmpty()
            if (ids.isEmpty()) return null
            val savedIndex = resumePrefs.getInt("index", 0).coerceIn(0, ids.size - 1)
            val position = resumePrefs.getLong("position", 0)
            val found = tracksById(ids)
            val loaded = ids.map { found.tracks[it] }
            // Ohne Server nur einreihen, was wirklich auf dem Handy liegt
            val usable = if (found.unreachable && loaded.any { it != null && app.offline.isDownloaded(it.id) }) {
                loaded.map { t -> t?.takeIf { app.offline.isDownloaded(it.id) } }
            } else loaded
            val items = ArrayList<MediaItem>()
            var index = 0
            usable.forEachIndexed { i, t ->
                // Fehlt der gespeicherte Titel inzwischen, mit dem naechsten vorhandenen weitermachen
                if (i == savedIndex) index = items.size
                if (t != null) items += t.toSafeMediaItem(b)
            }
            if (items.isEmpty()) return null
            index = index.coerceIn(0, items.size - 1)
            return MediaSession.MediaItemsWithStartPosition(items, index, if (usable[savedIndex] != null) position else 0L)
        }

        /** Noch nie etwas gehoert: einfach vorn in der Bibliothek anfangen. */
        private suspend fun anyQueue(b: String): MediaSession.MediaItemsWithStartPosition {
            val tracks = try {
                orOffline({ app.offline.downloadedTracks().takeIf { it.isNotEmpty() } }) { api.tracks(limit = MAX_RESUME, offset = 0).items }
            } catch (_: ApiException) { emptyList() }
            if (tracks.isEmpty()) throw UnsupportedOperationException("Keine Musik gefunden")
            return MediaSession.MediaItemsWithStartPosition(tracks.map { it.toSafeMediaItem(b) }, 0, 0L)
        }
    }

    private companion object {
        const val MAX_ALL = 2000
        const val MAX_RESUME = 300
        const val POSITION_SAVE_MS = 30_000L
        const val SERVER_DOWN_MS = 30_000L
        const val CMD_SHUFFLE = "app.oramusic.SHUFFLE"
        const val CMD_REPEAT = "app.oramusic.REPEAT"
        val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
    }
}

/** Angaben zu Titeln und ob der Server dabei nicht erreichbar war. */
private class FoundTracks(val tracks: Map<String, Track>, val unreachable: Boolean)

/**
 * Wer darf die Wiedergabe steuern? Der Dienst muss exportiert sein (Android Auto, System), also
 * kann ihn jede App ansprechen. Den Paketnamen nennt ein Media3-Controller selbst, er ist
 * faelschbar; verlaesslich ist nur die UID. Reine Logik ohne Android-Abhaengigkeit (Unit-Tests).
 */
internal class ControllerPolicy(
    private val ownUid: Int,
    private val ownPackage: String,
    /** Pakete einer UID; leer, wenn unbekannt oder nicht sichtbar. */
    private val packagesOf: (uid: Int) -> Set<String>,
    /** Haelt die UID MEDIA_CONTENT_CONTROL (nur System-Apps, z. B. System-UI und Bluetooth)? */
    private val controlsMedia: (uid: Int) -> Boolean,
    private val isGenuineCarApp: (packageName: String, uid: Int) -> Boolean,
) {
    /**
     * @param trusted Media3 haelt den Controller fuer vertrauenswuerdig (auch: Benachrichtigungszugriff).
     * @param car Controller nennt sich Android Auto oder Android Automotive.
     */
    fun allows(packageName: String, uid: Int, trusted: Boolean, car: Boolean): Boolean {
        if (uid == ownUid) return true
        if (uid >= 0) {
            if (controlsMedia(uid)) return true
            if (packageName !in packagesOf(uid)) return false
        } else if (packageName == ownPackage) {
            // Android 8 meldet fuer System-Controller keine UID, der Name kommt dort vom System
            return true
        }
        return trusted || (car && isGenuineCarApp(packageName, uid))
    }

    companion object {
        const val ANDROID_AUTO = "com.google.android.projection.gearhead"

        /** SHA-256 der Google-Signaturen von Android Auto (Quelle: UAMP, allowed_media_browser_callers.xml). */
        private val ANDROID_AUTO_SHA256 = listOf(
            "fdb00c43dbde8b51cb312aa81d3b5fa17713adb94b28f598d77f8eb89daceedf",
            "1ca8dcc0bed3cbd872d2cb791200c0292ca9975768a82d676b8b424fb65b5295",
        )

        fun androidAutoCertificates(): List<ByteArray> =
            ANDROID_AUTO_SHA256.map { hex -> hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
    }
}
