package app.oramusic.playback

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.oramusic.data.Album
import app.oramusic.data.ServerUrl
import app.oramusic.data.Track

/** IDs des Browse-Baums (Handy, Sperrbildschirm und Android Auto nutzen denselben Baum). */
object BrowseIds {
    const val ROOT = "root"
    const val ALBUMS = "albums"
    const val TRACKS = "tracks"
    const val LOGIN_HINT = "login_hint"
    const val EXTRA_ALBUM_ID = "ora.album_id"

    private val TRACK_ID = Regex("^t_[0-9a-f]{64}$")

    fun isTrack(id: String) = id.startsWith("t_")
    /** Streng: nur echte Titel-IDs des Servers (t_ + SHA-256) werden abgespielt. */
    fun isValidTrackId(id: String) = TRACK_ID.matches(id)
    fun isAlbum(id: String) = id.startsWith("a_")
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
        .setExtras(Bundle().apply { albumId?.let { putString(BrowseIds.EXTRA_ALBUM_ID, it) } })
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

fun folderItem(id: String, title: String, type: Int, playable: Boolean = false): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(!playable && id != BrowseIds.LOGIN_HINT)
            .setIsPlayable(playable)
            .setMediaType(type)
            .build()
    )
    .build()
