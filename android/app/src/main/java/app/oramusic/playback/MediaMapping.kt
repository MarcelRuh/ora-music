package app.oramusic.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.oramusic.data.Album
import app.oramusic.data.Folder
import app.oramusic.data.Playlist
import app.oramusic.data.ServerUrl
import app.oramusic.data.MixMode
import app.oramusic.data.Track

/** IDs des Browse-Baums (Handy, Sperrbildschirm und Android Auto nutzen denselben Baum). */
object BrowseIds {
    const val ROOT = "root"
    const val ALBUMS = "albums"
    const val TRACKS = "tracks"
    const val FOLDERS = "folders"
    const val FOLDER_PREFIX = "folder:"
    const val FAVORITES = "favorites"
    const val PLAYLISTS = "playlists"
    const val PLAYLIST_PREFIX = "playlist:"
    /** Alle heruntergeladenen Titel (liegt unter "Playlists", Auto zeigt hoechstens 4 Reiter). */
    const val DOWNLOADS = "downloads"
    /** "mix:<art>" ist ein laufend neu zusammengestellter Mix des Servers. */
    const val MIX_PREFIX = "mix:"
    const val LOGIN_HINT = "login_hint"
    const val EXTRA_ALBUM_ID = "ora.album_id"
    /** Lautstaerke-Ausgleich des Titels in dB (Double). */
    const val EXTRA_GAIN = "ora.gain"

    private val TRACK_ID = Regex("^t_[0-9a-f]{64}$")
    private val ALBUM_ID = Regex("^a_[0-9A-Za-z_-]{1,128}$")
    private val PLAYLIST_ID = Regex("^p_[0-9a-f]{16}$")

    fun isTrack(id: String) = id.startsWith("t_")
    /** Streng: nur echte Titel-IDs des Servers (t_ + SHA-256) werden abgespielt. */
    fun isValidTrackId(id: String) = TRACK_ID.matches(id)
    /** IDs kommen auch von anderen Apps: nur einfache Zeichen, nie Pfade oder Abfragen. */
    fun isAlbum(id: String) = ALBUM_ID.matches(id)

    /** "folders" ist der Musikordner selbst, "folder:<pfad>" ein Unterordner. */
    fun isFolder(id: String) = id == FOLDERS || id.startsWith(FOLDER_PREFIX)
    fun folderId(path: String) = if (path.isEmpty()) FOLDERS else FOLDER_PREFIX + path
    fun folderPath(id: String): String? = when {
        id == FOLDERS -> ""
        id.startsWith(FOLDER_PREFIX) -> id.removePrefix(FOLDER_PREFIX).takeIf { it.isNotEmpty() }
        else -> null
    }

    /** "playlist:<id>" ist eine Playlist; liefert die Playlist-ID oder null. */
    fun isPlaylist(id: String) = playlistId(id) != null
    fun playlistNodeId(id: String) = PLAYLIST_PREFIX + id
    fun playlistId(id: String): String? =
        id.takeIf { it.startsWith(PLAYLIST_PREFIX) }?.removePrefix(PLAYLIST_PREFIX)?.takeIf { PLAYLIST_ID.matches(it) }

    fun mixId(mode: MixMode) = MIX_PREFIX + mode.key
    fun mixMode(id: String): MixMode? =
        id.takeIf { it.startsWith(MIX_PREFIX) }?.removePrefix(MIX_PREFIX)?.let { key -> MixMode.entries.firstOrNull { it.key == key } }

    /** Uebergeordneter Ordner ("" = Musikordner). */
    fun parentPath(path: String) = path.trim('/').substringBeforeLast('/', "")
}

/** Reine Logik, ohne Android-Abhaengigkeit (Unit-Tests). */
object QueueLogic {
    /** Index des Titels in der Albumliste; 0, wenn nicht gefunden. */
    fun startIndex(trackIds: List<String>, selected: String): Int =
        trackIds.indexOf(selected).coerceAtLeast(0)

    /** Streaming-Pfad eines Titels (Fallback, falls stream_url fehlt). */
    fun streamPath(t: Track): String = t.streamUrl ?: "/api/tracks/${t.id}/stream"

    /** Ausschnitt der Warteschlange fuer "Wiedergabe fortsetzen": bis zu 50 Titel davor, zusammen hoechstens [max]. */
    fun resumeWindow(count: Int, current: Int, max: Int): IntRange {
        if (count <= 0 || max <= 0) return IntRange.EMPTY
        val from = (current.coerceIn(0, count - 1) - 50).coerceAtLeast(0)
        return from until minOf(count, from + max)
    }

    /** Die letzte Warteschlange gehoert dem Konto, das sie gehoert hat (ohne Angabe: aeltere App-Version). */
    fun mayResume(savedServer: String?, savedUser: String?, server: String?, user: String?): Boolean =
        savedServer == null || (savedServer == server && savedUser == user)

    /** Suche in heruntergeladenen Titeln – findet dasselbe wie der Server (Titel, Interpret, Album). */
    fun matches(t: Track, query: String): Boolean {
        val q = query.trim()
        return q.isNotEmpty() && listOf(t.title, t.artist, t.album).any { it?.contains(q, ignoreCase = true) == true }
    }

    /**
     * Suchbegriffe einer Sprachsuche, der Reihe nach zu versuchen: erst der ganze Satz, dann die
     * von Google erkannten Teile (der Server sucht "Titel von Interpret" nicht zerlegt).
     */
    fun searchTerms(query: String, title: String?, album: String?, artist: String?): List<String> =
        listOf(query, title, album, artist)
            .mapNotNull { it?.trim()?.take(MAX_QUERY)?.takeIf(String::isNotEmpty) }
            .distinctBy { it.lowercase() }

    /** Treffer des genannten Interpreten zuerst; ohne Interpret bleibt die Reihenfolge. */
    fun preferArtist(tracks: List<Track>, artist: String?): List<Track> {
        val a = artist?.trim()?.take(MAX_QUERY).orEmpty()
        if (a.isEmpty()) return tracks
        return tracks.sortedByDescending { it.artist?.contains(a, ignoreCase = true) == true }
    }

    /** Eine Seite der Liste; unsinnige Angaben (negativ, hinter dem Ende) ergeben eine leere Seite. */
    fun <T> pageOf(items: List<T>, page: Int, pageSize: Int): List<T> {
        val from = page.toLong() * pageSize
        if (page < 0 || pageSize <= 0 || from >= items.size) return emptyList()
        return items.drop(from.toInt()).take(pageSize)
    }

    private const val MAX_QUERY = 200
}

/**
 * Die zuletzt gezeigten Titellisten. Android Auto meldet beim Antippen nur die Titel-ID; hier
 * findet sich die Liste dazu (neueste zuerst), auch wenn dazwischen andere geoeffnet wurden.
 */
class BrowsedLists(private val max: Int = 8) {
    private val lists = LinkedHashMap<String, List<Track>>()

    /** [append]: weitere Seite derselben Liste. Leere Listen verdraengen nichts. */
    @Synchronized
    fun remember(key: String, tracks: List<Track>, append: Boolean = false) {
        if (tracks.isEmpty()) return
        val old = lists.remove(key)
        lists[key] = if (append && old != null) (old + tracks).distinctBy { it.id } else tracks
        while (lists.size > max) lists.remove(lists.keys.first())
    }

    @Synchronized
    operator fun get(key: String): List<Track>? = lists[key]

    @Synchronized
    fun clear() = lists.clear()

    @Synchronized
    fun find(trackId: String): List<Track>? = lists.values.lastOrNull { l -> l.any { it.id == trackId } }
}

/**
 * Das letzte Suchergebnis. Android Auto meldet erst die Suche an und holt die Treffer danach seitenweise ab,
 * ohne Zwischenspeicher liefe dieselbe Suche jedes Mal neu über den Server.
 */
class LastSearch(private val maxAgeMs: Long = 60_000L, private val now: () -> Long) {
    private var key: Pair<String, String>? = null
    private var at = 0L
    private var tracks: List<Track> = emptyList()

    @Synchronized
    fun clear() { key = null; tracks = emptyList() }

    @Synchronized
    fun put(base: String, query: String, result: List<Track>) {
        key = base to query
        at = now()
        tracks = result
    }

    /** null: nichts Passendes oder zu alt. */
    @Synchronized
    fun get(base: String, query: String): List<Track>? =
        tracks.takeIf { key == base to query && now() - at in 0..maxAgeMs }
}

fun Track.toMediaItem(base: String): MediaItem {
    val md = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(artist)
        .setAlbumTitle(album)
        .setAlbumArtist(albumArtist)
        .setTrackNumber(trackNo)
        .setDiscNumber(discNo)
        .setReleaseYear(year)
        .setDurationMs(durationMs)
        .setArtworkUri(ServerUrl.resolve(base, coverUrl)?.let(Uri::parse))
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setExtras(Bundle().apply {
            albumId?.let { putString(BrowseIds.EXTRA_ALBUM_ID, it) }
            gainDb?.let { putDouble(BrowseIds.EXTRA_GAIN, it) }
        })
        .build()
    return MediaItem.Builder()
        .setMediaId(id)
        .setUri(ServerUrl.resolve(base, QueueLogic.streamPath(this)))
        .setMediaMetadata(md)
        .build()
}

fun Album.toMediaItem(base: String): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setAlbumTitle(title)
            .setAlbumArtist(artist)
            .setReleaseYear(year)
            .setArtworkUri(ServerUrl.resolve(base, coverUrl)?.let(Uri::parse))
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_ALBUM)
            .build()
    )
    .build()

fun Folder.toMediaItem(base: String): MediaItem = MediaItem.Builder()
    .setMediaId(BrowseIds.folderId(path))
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(name)
            .setSubtitle(if (trackCount == 1) "1 Titel" else "$trackCount Titel")
            .setArtworkUri(ServerUrl.resolve(base, coverUrl)?.let(Uri::parse))
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .setExtras(listStyleExtras())
            .build()
    )
    .build()

fun Playlist.toMediaItem(base: String): MediaItem = MediaItem.Builder()
    .setMediaId(BrowseIds.playlistNodeId(id))
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(name)
            .setSubtitle(if (trackCount == 1) "1 Titel" else "$trackCount Titel")
            .setArtworkUri(ServerUrl.resolve(base, coverUrl)?.let(Uri::parse))
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
            .setExtras(listStyleExtras())
            .build()
    )
    .build()

/** Android Auto: Inhalt dieses Eintrags als Liste statt Raster zeigen (Ordnernamen sind oft lang). */
private const val BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
private fun listStyleExtras() = Bundle().apply { putInt(BROWSABLE_HINT, 1) }

fun folderItem(id: String, title: String, type: Int, playable: Boolean = false, listStyle: Boolean = false): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .apply { if (listStyle) setExtras(listStyleExtras()) }
            .setIsBrowsable(!playable && id != BrowseIds.LOGIN_HINT)
            .setIsPlayable(playable)
            .setMediaType(type)
            .build()
    )
    .build()
