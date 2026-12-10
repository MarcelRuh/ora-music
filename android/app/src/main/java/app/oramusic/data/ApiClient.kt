package app.oramusic.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Fehler eines API-Aufrufs. code = Fehlercode des Servers oder NETWORK. */
class ApiException(val status: Int, val code: String, message: String) : Exception(message) {
    val isNetwork: Boolean get() = code == NETWORK
    /** Nur die eigene Sitzung ist ungueltig. */
    val isUnauthorized: Boolean get() = status == 401 && code in SESSION_CODES

    companion object {
        const val NETWORK = "NETWORK"
        private val SESSION_CODES = setOf("UNAUTHORIZED", "BAD_CREDENTIALS", "HTTP_401")
    }
}

object ServerUrl {
    /**
     * Normalisiert eine eingegebene Server-Adresse: Schema ergaenzen, Pfad-Schraegstrich entfernen.
     * Gibt null zurueck, wenn die Adresse ungueltig ist.
     */
    fun normalize(input: String): String? {
        var s = input.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "https://$s"
        val url = s.toHttpUrlOrNull() ?: return null
        return url.toString().trimEnd('/')
    }

    /** true, wenn unverschluesseltes HTTP an eine Adresse ausserhalb des Heimnetzes ginge. */
    fun isInsecurePublic(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        if (u.isHttps) return false
        val h = u.host.lowercase()
        if (h.contains(':')) {
            // IPv6: nur Loopback, ULA (fc00::/7) und Link-Local (fe80::/10) gelten als Heimnetz
            return !(h == "::1" || h.startsWith("fc") || h.startsWith("fd") ||
                Regex("^fe[89ab]").containsMatchIn(h))
        }
        val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(h)
        val local = h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") ||
            (ipv4 && (h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("127.") ||
                h.startsWith("169.254.") || Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(h))) ||
            (!ipv4 && !h.contains('.'))
        return !local
    }

    /** Relative URL des Servers (z. B. /api/covers/..) absolut machen. */
    fun resolve(base: String, path: String?): String? {
        if (path.isNullOrBlank()) return null
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        return base.trimEnd('/') + (if (path.startsWith("/")) path else "/$path")
    }
}

/**
 * Schlanker Client fuer die ora-music-API (siehe API.md).
 * Das Token wird als Bearer-Header gesendet und nie geloggt.
 */
class ApiClient(
    private val baseUrlProvider: () -> String?,
    private val tokenProvider: () -> String?,
    val http: OkHttpClient = defaultHttp(),
) {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }
    private val jsonType = "application/json".toMediaType()

    // ---------- Auth / Info ----------
    suspend fun info(base: String? = null): ServerInfo = get("/api/info", base = base, auth = false)

    /** Neueste App-Version auf dem Server; 404 NO_APP_RELEASE, wenn keine bereitliegt. */
    suspend fun appLatest(): AppRelease = get("/api/app/latest")

    suspend fun login(base: String, user: String, password: String, device: String): LoginResponse =
        post("/api/auth/login", LoginRequest(user, password, device), base = base, auth = false)

    suspend fun logout() { postEmpty("/api/auth/logout") }

    // ---------- Bibliothek ----------
    suspend fun albums(): List<Album> = get<Items<Album>>("/api/albums").items
    suspend fun album(id: String): AlbumDetail = get("/api/albums/$id")
    suspend fun track(id: String): Track = get("/api/tracks/$id")
    /** Inhalt eines Ordners ("" = Musikordner selbst): Unterordner und direkt enthaltene Titel. */
    suspend fun folder(path: String = ""): FolderDetail =
        get("/api/folders?path=" + java.net.URLEncoder.encode(path, "UTF-8"))
    suspend fun tracks(limit: Int = 500, offset: Long = 0): Items<Track> =
        get("/api/tracks?limit=$limit&offset=$offset")
    suspend fun search(q: String): SearchResult =
        get("/api/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"))
    suspend fun rescan() { postEmpty("/api/library/rescan") }

    // ---------- Server-Lautsprecher ----------
    suspend fun player(): PlayerState = get("/api/player")
    suspend fun serverPlay(ids: List<String>, start: Int, posMs: Long = 0, keepOrder: Boolean = false): PlayerState =
        post("/api/player/play", PlayRequest(ids, start, posMs, keepOrder))
    /** Zufall und/oder Wiederholen (off, all, one) setzen. */
    suspend fun serverMode(shuffle: Boolean? = null, repeat: String? = null): PlayerState =
        post("/api/player/mode", ModeRequest(shuffle, repeat))
    /** pause, resume, toggle, next, previous, stop – liefert den tatsaechlichen Zustand. */
    suspend fun serverCommand(cmd: String): PlayerState = postNoBody("/api/player/$cmd")
    suspend fun serverSeek(posMs: Long): PlayerState = post("/api/player/seek", SeekRequest(posMs))
    suspend fun serverVolume(v: Int): PlayerState = post("/api/player/volume", VolumeRequest(v))

    // ---------- Favoriten / Playlists ----------
    suspend fun favorites(): List<Track> = get<Items<Track>>("/api/favorites").items
    suspend fun setFavorite(id: String, on: Boolean) {
        val req = request("/api/favorites/${seg(id)}", null, true)
        execute((if (on) req.put(EMPTY) else req.delete()).build())
    }
    suspend fun playlists(): List<Playlist> = get<Items<Playlist>>("/api/playlists").items
    suspend fun playlist(id: String): PlaylistDetail = get("/api/playlists/${seg(id)}")
    suspend fun createPlaylist(name: String, ids: List<String> = emptyList()): Playlist =
        post("/api/playlists", PlaylistCreate(name, ids))
    suspend fun renamePlaylist(id: String, name: String) {
        send("/api/playlists/${seg(id)}", "PATCH", PlaylistRename(name))
    }
    suspend fun deletePlaylist(id: String) {
        execute(request("/api/playlists/${seg(id)}", null, true).delete().build())
    }
    suspend fun addToPlaylist(id: String, ids: List<String>) {
        postUnit("/api/playlists/${seg(id)}/tracks", TrackIdsRequest(ids))
    }
    suspend fun removeFromPlaylist(id: String, position: Int) {
        execute(request("/api/playlists/${seg(id)}/tracks/$position", null, true).delete().build())
    }
    suspend fun movePlaylistTrack(id: String, from: Int, to: Int) {
        postUnit("/api/playlists/${seg(id)}/move", MoveRequest(from, to))
    }

    // ---------- intern ----------
    private fun seg(id: String): String = java.net.URLEncoder.encode(id, "UTF-8")

    private suspend inline fun <reified B> send(path: String, method: String, payload: B) {
        val rb = json.encodeToString(payload).toRequestBody(jsonType)
        execute(request(path, null, true).method(method, rb).build())
    }

    private suspend inline fun <reified T> get(path: String, base: String? = null, auth: Boolean = true): T {
        val body = execute(request(path, base, auth).get().build())
        return json.decodeFromString(body)
    }

    private suspend inline fun <reified B, reified T> post(path: String, payload: B, base: String? = null, auth: Boolean = true): T {
        val rb = json.encodeToString(payload).toRequestBody(jsonType)
        val body = execute(request(path, base, auth).post(rb).build())
        return json.decodeFromString(body)
    }

    private suspend inline fun <reified B> postUnit(path: String, payload: B) {
        val rb = json.encodeToString(payload).toRequestBody(jsonType)
        execute(request(path, null, true).post(rb).build())
    }

    private suspend inline fun <reified T> postNoBody(path: String): T {
        val body = execute(request(path, null, true).post(EMPTY).build())
        return json.decodeFromString(body)
    }

    private suspend fun postEmpty(path: String) {
        execute(request(path, null, true).post(EMPTY).build())
    }

    private fun request(path: String, base: String?, auth: Boolean): Request.Builder {
        val b = base ?: baseUrlProvider() ?: throw ApiException(0, "NOT_LOGGED_IN", "Nicht angemeldet")
        val rb = Request.Builder().url(b.trimEnd('/') + path).header("Accept", "application/json")
        if (auth) tokenProvider()?.let { rb.header("Authorization", "Bearer $it") }
        return rb
    }

    private suspend fun execute(req: Request): String = withContext(Dispatchers.IO) {
        try {
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { json.decodeFromString<ApiErrorBody>(text) }.getOrNull()
                    throw ApiException(
                        resp.code,
                        err?.code ?: "HTTP_${resp.code}",
                        err?.detail ?: "Serverfehler ${resp.code}",
                    )
                }
                text.ifEmpty { "{}" }
            }
        } catch (e: IOException) {
            throw ApiException(0, ApiException.NETWORK, "Server nicht erreichbar (${e.javaClass.simpleName})")
        }
    }

    companion object {
        private val EMPTY: RequestBody = ByteArray(0).toRequestBody(null)

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
