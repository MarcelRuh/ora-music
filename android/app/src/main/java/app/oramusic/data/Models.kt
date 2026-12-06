package app.oramusic.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Datenmodelle gemaess API.md (Server ora-music)

@Serializable
data class ServerInfo(
    val name: String = "ora-music",
    val version: String = "",
    @SerialName("server_speaker") val serverSpeaker: Availability = Availability(),
    val spotify: SpotifyConfigured = SpotifyConfigured(),
)

@Serializable
data class Availability(val available: Boolean = false, val reason: String? = null)

@Serializable
data class SpotifyConfigured(val configured: Boolean = false)

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    @SerialName("device_name") val deviceName: String? = null,
)

@Serializable
data class LoginResponse(val token: String, val username: String)

@Serializable
data class Track(
    val id: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    @SerialName("album_id") val albumId: String? = null,
    @SerialName("album_artist") val albumArtist: String? = null,
    @SerialName("track_no") val trackNo: Int? = null,
    @SerialName("disc_no") val discNo: Int? = null,
    val year: Int? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val format: String? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("stream_url") val streamUrl: String? = null,
)

@Serializable
data class Album(
    val id: String,
    val title: String,
    val artist: String? = null,
    val year: Int? = null,
    @SerialName("track_count") val trackCount: Int = 0,
    @SerialName("duration_ms") val durationMs: Long? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
)

@Serializable
data class Items<T>(val items: List<T> = emptyList(), val total: Int? = null)

@Serializable
data class AlbumDetail(val album: Album, val tracks: List<Track> = emptyList())

/** Ordner der lokalen Bibliothek (abgeleitet aus den Dateipfaden relativ zum Musikordner). */
@Serializable
data class Folder(
    val path: String,
    val name: String,
    @SerialName("track_count") val trackCount: Int = 0,
    @SerialName("cover_url") val coverUrl: String? = null,
)

@Serializable
data class FolderDetail(
    val path: String = "",
    val name: String = "",
    val parent: String? = null,
    val folders: List<Folder> = emptyList(),
    val tracks: List<Track> = emptyList(),
)

@Serializable
data class SearchResult(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
)

@Serializable
data class Artist(
    val name: String? = null,
    @SerialName("album_count") val albumCount: Int = 0,
    @SerialName("track_count") val trackCount: Int = 0,
)

@Serializable
data class PlayerState(
    val available: Boolean = false,
    val reason: String? = null,
    val state: String = "stopped",
    val track: Track? = null,
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val volume: Int? = null,
    val queue: List<String> = emptyList(),
    val index: Int? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
) {
    val isPlaying: Boolean get() = state == "playing"
}

@Serializable
data class PlayRequest(
    @SerialName("track_ids") val trackIds: List<String>,
    @SerialName("start_index") val startIndex: Int = 0,
    @SerialName("position_ms") val positionMs: Long = 0,
)

@Serializable
data class SeekRequest(@SerialName("position_ms") val positionMs: Long)

@Serializable
data class VolumeRequest(val volume: Int)

// --- Spotify (nur Fernsteuerung ueber die offizielle Web API) ---

@Serializable
data class SpotifyStatus(
    val configured: Boolean = false,
    val connected: Boolean = false,
    @SerialName("redirect_uri") val redirectUri: String? = null,
    val account: SpotifyAccount? = null,
    @SerialName("next_step") val nextStep: String? = null,
    /** Zugang erlaubt die Wiedergabe direkt in der App (Scope "streaming"). */
    val streaming: Boolean = false,
    @SerialName("needs_reconnect") val needsReconnect: Boolean = false,
)

@Serializable
data class SpotifyAccount(
    @SerialName("display_name") val displayName: String? = null,
    val product: String? = null,
)

@Serializable
data class SpotifyAuthorize(@SerialName("authorize_url") val authorizeUrl: String)

@Serializable
data class SpotifyDevice(
    val id: String? = null,
    val name: String,
    val type: String? = null,
    @SerialName("is_active") val isActive: Boolean = false,
    @SerialName("volume_percent") val volumePercent: Int? = null,
    @SerialName("is_restricted") val isRestricted: Boolean = false,
)

@Serializable
data class SpotifyDevices(
    val items: List<SpotifyDevice> = emptyList(),
    @SerialName("next_step") val nextStep: String? = null,
)

@Serializable
data class SpotifyTrack(
    val name: String? = null,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
)

@Serializable
data class SpotifyPlayback(
    val active: Boolean = false,
    val device: SpotifyDevice? = null,
    @SerialName("is_playing") val isPlaying: Boolean = false,
    val track: SpotifyTrack? = null,
    @SerialName("progress_ms") val progressMs: Long? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    @SerialName("next_step") val nextStep: String? = null,
)

@Serializable
data class SpotifyTransfer(@SerialName("device_id") val deviceId: String, val play: Boolean = true)

@Serializable
data class SpotifyToken(
    @SerialName("access_token") val accessToken: String,
    @SerialName("expires_in") val expiresIn: Int = 0,
)

/** Titel, Album, Kuenstler oder Playlist aus Suche/Bibliothek (vom Server vereinheitlicht). */
@Serializable
data class SpotifyItem(
    val uri: String,
    val id: String? = null,
    val name: String = "",
    val artists: List<String> = emptyList(),
    val album: String? = null,
    @SerialName("image_url") val imageUrl: String? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val explicit: Boolean = false,
    val year: String? = null,
    val total: Int? = null,
    val owner: String? = null,
    val genres: List<String> = emptyList(),
    @SerialName("album_type") val albumType: String? = null,
) {
    val kind: String get() = uri.split(":").getOrNull(1) ?: ""
}

@Serializable
data class SpotifySearchResult(
    val tracks: List<SpotifyItem> = emptyList(),
    val albums: List<SpotifyItem> = emptyList(),
    val artists: List<SpotifyItem> = emptyList(),
    val playlists: List<SpotifyItem> = emptyList(),
)

@Serializable
data class SpotifyPage(
    val items: List<SpotifyItem> = emptyList(),
    @SerialName("next_offset") val nextOffset: Int? = null,
)

@Serializable
data class SpotifyPlay(
    @SerialName("device_id") val deviceId: String? = null,
    @SerialName("context_uri") val contextUri: String? = null,
    val uris: List<String>? = null,
    val offset: Int? = null,
    @SerialName("offset_uri") val offsetUri: String? = null,
)

@Serializable
data class ApiErrorBody(val detail: String? = null, val code: String? = null)
