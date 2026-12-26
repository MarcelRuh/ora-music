package app.oramusic.data

import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Datenmodelle gemaess API.md (Server ora-music)

@Serializable
data class ServerInfo(
    val name: String = "ORA Music",
    val version: String = "",
    @SerialName("server_speaker") val serverSpeaker: Availability = Availability(),
)

@Serializable
data class Availability(val available: Boolean = false, val reason: String? = null)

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
    /** Als Favorit markiert (Herz). */
    val favorite: Boolean = false,
    /** Nur in Playlists: Position des Eintrags (0-basiert, fuer Entfernen/Verschieben). */
    val position: Int? = null,
    /** Lautstaerke-Ausgleich in dB (vom Server gemessen, Ziel -14 LUFS); null = noch nicht gemessen. */
    @SerialName("gain_db") val gainDb: Double? = null,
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
data class LibraryStatus(
    @SerialName("total_tracks") val totalTracks: Int,
    @SerialName("music_dir_readable") val readable: Boolean,
    val scanning: Boolean,
    /** Letzte Änderung der Bibliothek; fehlt bei älteren Servern. */
    @SerialName("changed_at") val changedAt: String? = null,
) {
    // Ein leeres Verzeichnis kann auch ein vorübergehend fehlendes Netzlaufwerk sein.
    val allowsOfflineRemoval: Boolean get() = readable && !scanning && totalTracks > 0
}

/** Ergebnis von "Bibliothek neu einlesen". */
@Serializable
data class RescanResult(val added: Int = 0, val updated: Int = 0, val removed: Int = 0) {
    fun summary(): String {
        val parts = listOfNotNull(
            "$added neu".takeIf { added > 0 },
            "$updated geändert".takeIf { updated > 0 },
            "$removed entfernt".takeIf { removed > 0 },
        )
        return if (parts.isEmpty()) "Keine Änderungen in der Bibliothek." else "Bibliothek aktualisiert: ${parts.joinToString(", ")}."
    }
}

// Fehlende Felder dürfen beim Offline-Abgleich nicht als leere Listen gelten.
@Serializable
data class Items<T>(@Required val items: List<T> = emptyList(), val total: Int? = null)

@Serializable
data class AlbumDetail(val album: Album, @Required val tracks: List<Track> = emptyList())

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
    @Required val folders: List<Folder> = emptyList(),
    @Required val tracks: List<Track> = emptyList(),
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
    @SerialName("queue_version") val queueVersion: String? = null,
    val index: Int? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val shuffle: Boolean = false,
    /** off, all oder one */
    val repeat: String = "off",
) {
    val isPlaying: Boolean get() = state == "playing"
}

@Serializable
data class PlayRequest(
    @SerialName("track_ids") val trackIds: List<String>,
    @SerialName("start_index") val startIndex: Int = 0,
    @SerialName("position_ms") val positionMs: Long = 0,
    /** true = Reihenfolge exakt uebernehmen, auch wenn Zufall aktiv ist. */
    @SerialName("keep_order") val keepOrder: Boolean = false,
    @SerialName("allow_missing") val allowMissing: Boolean = true,
)

/** Zufall/Wiederholen des Server-Players; null-Felder werden nicht gesendet. */
@Serializable
data class ModeRequest(val shuffle: Boolean? = null, val repeat: String? = null)

@Serializable
data class Playlist(
    val id: String,
    val name: String,
    @SerialName("track_count") val trackCount: Int = 0,
    @SerialName("duration_ms") val durationMs: Long? = null,
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
internal data class PlaylistRevision(@SerialName("updated_at") val updatedAt: String? = null)

@Serializable
data class PlaylistDetail(
    val playlist: Playlist,
    @Required val tracks: List<Track> = emptyList(),
    @kotlinx.serialization.Transient val offline: Boolean = false,
) {
    fun positionAt(index: Int): Int = tracks[index].position ?: index
}

@Serializable
data class PlaylistCreate(val name: String, @SerialName("track_ids") val trackIds: List<String> = emptyList())

@Serializable
data class PlaylistRename(val name: String)

@Serializable
data class TrackIdsRequest(@SerialName("track_ids") val trackIds: List<String>)

@Serializable
data class MoveRequest(
    @SerialName("from_position") val fromPosition: Int,
    @SerialName("to_position") val toPosition: Int,
)

@Serializable
data class SeekRequest(@SerialName("position_ms") val positionMs: Long)

@Serializable
data class VolumeRequest(val volume: Int)

@Serializable
data class ApiErrorBody(val detail: String? = null, val code: String? = null)

/** Auf dem Server bereitgestellte App-Version (GET /api/app/latest). */
@Serializable
data class AppRelease(
    @SerialName("version_code") val versionCode: Int,
    @SerialName("version_name") val versionName: String,
    val size: Long,
    val sha256: String,
)

/** Eigenes Konto (GET /api/auth/me). Server ohne Rollen liefern keine: dann volles Konto. */
@Serializable
data class Me(@Required val username: String = "", val role: String? = null) {
    val isListener: Boolean get() = role == LISTENER

    companion object { const val LISTENER = "listener" }
}

/** Persönliche Startseite (GET /api/home). */
@Serializable
data class HomeFeed(
    @Required val recent: List<Track> = emptyList(),
    val newest: List<Track> = emptyList(),
    val favorites: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
)

/** Hörstatistik eines Jahres (JJJJ) oder Monats (JJJJ-MM). */
@Serializable
data class ListenStats(
    @Required val period: String = "",
    val plays: Int = 0,
    val tracks: Int = 0,
    val minutes: Int = 0,
    val top: List<Track> = emptyList(),
)

@Serializable
data class HistoryRequest(@SerialName("track_id") val trackId: String)

/** Automatische Mischungen des Servers. */
enum class MixMode(val key: String, val label: String) {
    FREQUENT("frequent", "Oft gehört"),
    RECENT("recent", "Zuletzt gehört"),
    UNPLAYED("unplayed", "Noch nie gehört"),
    RANDOM("random", "Zufallsmix"),
}

/** Zuletzt gehörte Warteschlange des Kontos, damit ein anderes Gerät sie fortsetzen kann. */
@Serializable
data class HandoffState(
    @SerialName("track_ids") @Required val trackIds: List<String> = emptyList(),
    val index: Int = 0,
    @SerialName("position_ms") val positionMs: Long = 0,
    val device: String = "",
    @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class HandoffResponse(val state: HandoffState? = null)
