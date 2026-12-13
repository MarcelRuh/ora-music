package app.oramusic.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.oramusic.data.Album
import app.oramusic.data.Folder
import app.oramusic.data.Playlist
import app.oramusic.data.ServerUrl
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
    const val LOGIN_HINT = "login_hint"
    const val EXTRA_ALBUM_ID = "ora.album_id"
    /** Lautstaerke-Ausgleich des Titels in dB (Double). */
    const val EXTRA_GAIN = "ora.gain"

    private val TRACK_ID = Regex("^t_[0-9a-f]{64}$")
    private val PLAYLIST_ID = Regex("^p_[0-9a-f]{16}$")

    fun isTrack(id: String) = id.startsWith("t_")
    /** Streng: nur echte Titel-IDs des Servers (t_ + SHA-256) werden abgespielt. */
    fun isValidTrackId(id: String) = TRACK_ID.matches(id)
    fun isAlbum(id: String) = id.startsWith("a_")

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
