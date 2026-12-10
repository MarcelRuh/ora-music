package app.oramusic.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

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

    override fun onCreate() {
        super.onCreate()
        val httpFactory = OkHttpDataSource.Factory(app.mediaHttp)
        val dataSource = DefaultDataSource.Factory(this, httpFactory)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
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
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = saveResume()
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) saveResume()
            }
            // Zufall/Wiederholen geaendert (App, Auto oder Benachrichtigung): Knoepfe aktualisieren
            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) = refreshModeButtons()
            override fun onRepeatModeChanged(repeatMode: Int) = refreshModeButtons()
        })

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setSessionActivity(open)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        saveResume()
        // App weggewischt: laufende Wiedergabe behalten, sonst Dienst beenden
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        saveResume()
        scope.cancel()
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
        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        if (ids.isEmpty() || ids.any { !BrowseIds.isValidTrackId(it) }) return
        val cur = player.currentMediaItemIndex.coerceIn(0, ids.size - 1)
        // Fenster von hoechstens MAX_RESUME Titeln um den aktuellen Titel
        val from = (cur - 50).coerceAtLeast(0)
        val window = ids.subList(from, minOf(ids.size, from + MAX_RESUME))
        resumePrefs.edit()
            .putString("ids", window.joinToString(","))
            .putInt("index", cur - from)
            .putLong("position", player.currentPosition.coerceAtLeast(0))
            .apply()
    }

    /** Stream-URL immer selbst bauen – nie eine von aussen gelieferte URI uebernehmen. */
    private fun Track.toSafeMediaItem(b: String): MediaItem =
        toMediaItem(b).buildUpon().setUri(ServerUrl.resolve(b, "/api/tracks/$id/stream")).build()

    private fun errorCode(e: ApiException): Int =
        if (e.isUnauthorized) LibraryResult.RESULT_ERROR_SESSION_AUTHENTICATION_EXPIRED else LibraryResult.RESULT_ERROR_IO

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        /**
         * Zuletzt angezeigte Titelliste (Album oder Ordner). Waehlt Android Auto daraus einen Titel,
         * kommt genau diese Liste in die Warteschlange – so laeuft ein Ordner wie "Remix1" komplett.
         */
        @Volatile private var lastBrowsed: List<Track> = emptyList()

        /** Nur die eigene App, System-UI/Benachrichtigung und Android Auto duerfen verbinden. */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val allowed = controller.packageName == packageName ||
                controller.isTrusted ||
                session.isMediaNotificationController(controller) ||
                session.isAutoCompanionController(controller) ||
                session.isAutomotiveController(controller)
            if (!allowed) return MediaSession.ConnectionResult.reject()
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(shuffleCommand)
                .add(repeatCommand)
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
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
                    return@future LibraryResult.ofItemList(allTracksPage(b, page, pageSize), params)
                }
                val items: List<MediaItem> = when {
                    parentId == BrowseIds.ROOT -> listOf(
                        folderItem(BrowseIds.FOLDERS, "Ordner", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, listStyle = true),
                        folderItem(BrowseIds.ALBUMS, "Alben", MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                        // Auto zeigt hoechstens 4 Reiter: Favoriten liegen deshalb unter "Playlists"
                        folderItem(BrowseIds.PLAYLISTS, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, listStyle = true),
                        folderItem(BrowseIds.TRACKS, "Alle Titel", MediaMetadata.MEDIA_TYPE_FOLDER_MIXED),
                    )
                    parentId == BrowseIds.ALBUMS -> api.albums().map { it.toMediaItem(b) }
                    parentId == BrowseIds.PLAYLISTS ->
                        listOf(folderItem(BrowseIds.FAVORITES, "Favoriten", MediaMetadata.MEDIA_TYPE_PLAYLIST, listStyle = true)) +
                            api.playlists().map { it.toMediaItem(b) }
                    parentId == BrowseIds.FAVORITES -> api.favorites()
                        .also { if (it.isNotEmpty()) lastBrowsed = it }.map { it.toSafeMediaItem(b) }
                    BrowseIds.isPlaylist(parentId) -> {
                        val id = BrowseIds.playlistId(parentId)
                            ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                        api.playlist(id).tracks
                            .also { if (it.isNotEmpty()) lastBrowsed = it }.map { it.toSafeMediaItem(b) }
                    }
                    BrowseIds.isAlbum(parentId) -> api.album(parentId).tracks
                        .also { lastBrowsed = it }.map { it.toSafeMediaItem(b) }
                    BrowseIds.isFolder(parentId) -> {
                        val path = BrowseIds.folderPath(parentId)
                            ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                        val f = api.folder(path)
                        if (f.tracks.isNotEmpty()) lastBrowsed = f.tracks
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
            val out = ArrayList<MediaItem>()
            while (out.size < size) {
                val chunk = api.tracks(limit = minOf(500, size - out.size), offset = offset).items
                if (chunk.isEmpty()) break
                chunk.mapTo(out) { it.toSafeMediaItem(b) }
                offset += chunk.size
            }
            return out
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
            val b = base ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_SESSION_AUTHENTICATION_EXPIRED)
            try {
                when {
                    BrowseIds.isValidTrackId(mediaId) -> LibraryResult.ofItem(api.track(mediaId).toSafeMediaItem(b), null)
                    BrowseIds.isAlbum(mediaId) -> LibraryResult.ofItem(api.album(mediaId).album.toMediaItem(b), null)
                    mediaId == BrowseIds.PLAYLISTS -> LibraryResult.ofItem(
                        folderItem(mediaId, "Playlists", MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, listStyle = true), null,
                    )
                    mediaId == BrowseIds.FAVORITES -> LibraryResult.ofItem(
                        folderItem(mediaId, "Favoriten", MediaMetadata.MEDIA_TYPE_PLAYLIST, listStyle = true), null,
                    )
                    BrowseIds.isPlaylist(mediaId) -> {
                        val id = BrowseIds.playlistId(mediaId)
                            ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                        LibraryResult.ofItem(api.playlist(id).playlist.toMediaItem(b), null)
                    }
                    BrowseIds.isFolder(mediaId) -> {
                        val path = BrowseIds.folderPath(mediaId)
                            ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                        val f = api.folder(path)
                        val title = if (path.isEmpty()) "Ordner" else f.name
                        LibraryResult.ofItem(folderItem(mediaId, title, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, listStyle = true), null)
                    }
                    else -> LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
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
            if (base == null) return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_SESSION_AUTHENTICATION_EXPIRED)
            try {
                val count = api.search(query).tracks.size
                session.notifySearchResultChanged(browser, query, count, params)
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
            val b = base ?: return@future LibraryResult.ofError(LibraryResult.RESULT_ERROR_SESSION_AUTHENTICATION_EXPIRED)
            try {
                val items = api.search(query).tracks.map { it.toSafeMediaItem(b) }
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
                // Titel aus dem zuletzt geoeffneten Ordner/Album: diese Liste einreihen
                val list = lastBrowsed
                val pos = list.indexOfFirst { it.id == single.mediaId }
                if (pos >= 0) {
                    return@future MediaSession.MediaItemsWithStartPosition(
                        list.map { it.toSafeMediaItem(b) }, pos, startPositionMs,
                    )
                }
                try {
                    val t = api.track(single.mediaId)
                    val albumId = t.albumId
                    if (albumId != null) {
                        val tracks = api.album(albumId).tracks
                        val idx = QueueLogic.startIndex(tracks.map { it.id }, t.id)
                        return@future MediaSession.MediaItemsWithStartPosition(
                            tracks.map { it.toSafeMediaItem(b) }, idx, startPositionMs,
                        )
                    }
                } catch (_: ApiException) { /* unten einzeln aufloesen */ }
            }
            if (b != null && single != null && BrowseIds.isAlbum(single.mediaId)) {
                val tracks = try { api.album(single.mediaId).tracks } catch (_: ApiException) { emptyList() }
                return@future MediaSession.MediaItemsWithStartPosition(tracks.map { it.toSafeMediaItem(b) }, 0, C.TIME_UNSET)
            }
            val resolved = resolve(mediaItems)
            val idx = if (resolved.isEmpty()) C.INDEX_UNSET else startIndex.coerceIn(0, resolved.size - 1)
            MediaSession.MediaItemsWithStartPosition(resolved, idx, startPositionMs)
        }

        /**
         * Nur gueltige Titel-IDs annehmen und die Stream-URI immer selbst bauen.
         * Fehlen Metadaten (nur ID geliefert), werden sie vom Server nachgeladen.
         */
        private suspend fun resolve(items: List<MediaItem>): List<MediaItem> {
            val b = base ?: return emptyList()
            return items.mapNotNull { item ->
                val id = item.mediaId
                if (!BrowseIds.isValidTrackId(id)) return@mapNotNull null
                val uri = ServerUrl.resolve(b, "/api/tracks/$id/stream")
                if (item.mediaMetadata.title.isNullOrBlank()) {
                    try { api.track(id).toSafeMediaItem(b) } catch (_: ApiException) { null }
                } else {
                    item.buildUpon().setUri(uri).build()
                }
            }
        }

        /** Medientaste/Bluetooth/Auto nach Neustart: letzte Warteschlange wiederherstellen. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val b = base ?: throw UnsupportedOperationException("Nicht angemeldet")
            val ids = resumePrefs.getString("ids", null)?.split(',')?.filter { BrowseIds.isValidTrackId(it) }.orEmpty()
            if (ids.isEmpty()) throw UnsupportedOperationException("Keine letzte Wiedergabe")
            val savedIndex = resumePrefs.getInt("index", 0).coerceIn(0, ids.size - 1)
            val loaded: List<Track?> = coroutineScope {
                ids.chunked(8).flatMap { chunk ->
                    chunk.map { id -> async { try { api.track(id) } catch (_: ApiException) { null } } }.awaitAll()
                }
            }
            val items = ArrayList<MediaItem>()
            var index = 0
            loaded.forEachIndexed { i, t ->
                // Fehlt der gespeicherte Titel inzwischen, mit dem naechsten vorhandenen weitermachen
                if (i == savedIndex) index = items.size
                if (t != null) items += t.toSafeMediaItem(b)
            }
            if (items.isEmpty()) throw UnsupportedOperationException("Titel nicht mehr verfuegbar")
            index = index.coerceIn(0, items.size - 1)
            val startPos = if (loaded.getOrNull(savedIndex) != null) resumePrefs.getLong("position", 0) else 0L
            MediaSession.MediaItemsWithStartPosition(items, index, startPos)
        }
    }

    private companion object {
        const val MAX_ALL = 2000
        const val MAX_RESUME = 300
        const val CMD_SHUFFLE = "app.oramusic.SHUFFLE"
        const val CMD_REPEAT = "app.oramusic.REPEAT"
    }
}
