package app.oramusic.data

import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Fehler eines API-Aufrufs. code = Fehlercode des Servers, NETWORK, BAD_RESPONSE oder HTTP_<status>.
 * ORA Music liefert bei eigenen Fehlern immer einen Code mit; HTTP_<status> heisst also:
 * Die Antwort kam von etwas davor (Reverse-Proxy, WLAN-Anmeldeseite).
 */
class ApiException(val status: Int, val code: String, message: String) : Exception(message) {
    /** ORA Music ist nicht erreichbar: keine Verbindung oder es antwortet nur ein Proxy/Anmeldeportal. */
    val isNetwork: Boolean
        get() = code == NETWORK || code == HTTPS_REQUIRED || code == BAD_RESPONSE || (code == "HTTP_$status" && status in FOREIGN_STATUS)
    /** Der Eintrag ist laut ORA Music wirklich weg (nicht nur ein 404 vom Proxy). */
    val isGone: Boolean get() = status == 404 && code == "NOT_FOUND"
    /** Nur die eigene Sitzung ist ungueltig. */
    val isUnauthorized: Boolean get() = status == 401 && code in SESSION_CODES

    companion object {
        const val NETWORK = "NETWORK"
        const val HTTPS_REQUIRED = "HTTPS_REQUIRED"
        /** Antwort mit Status 200, die kein passendes JSON ist (z. B. HTML einer Anmeldeseite). */
        const val BAD_RESPONSE = "BAD_RESPONSE"
        private val SESSION_CODES = setOf("UNAUTHORIZED", "BAD_CREDENTIALS")
        private val FOREIGN_STATUS = setOf(401, 403, 404, 407, 502, 503, 504, 511) + (520..530)
    }
}

private class CleartextBlocked : ProtocolException("HTTP ist nur direkt im Heimnetz erlaubt.")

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
        return !u.isHttps && !isLocalHost(u.host)
    }

    /** Für den optionalen Berechtigungshinweis vor der Anmeldung, auch bei lokalem HTTPS. */
    fun isLocalServer(url: String): Boolean = url.toHttpUrlOrNull()?.let { isLocalHost(it.host) } ?: false

    private fun isLocalHost(h: String): Boolean {
        if (h.contains(':')) {
            // IPv6: nur Loopback, ULA (fc00::/7) und Link-Local (fe80::/10) gelten als Heimnetz
            return (h == "::1" || h.startsWith("fc") || h.startsWith("fd") ||
                Regex("^fe[89ab]").containsMatchIn(h))
        }
        val ipv4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(h)
        val local = h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") ||
            h == "fritz.box" || h.endsWith(".fritz.box") || h.endsWith(".home") || h.endsWith(".internal") ||
            (ipv4 && (h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("127.") ||
                h.startsWith("169.254.") || Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(h))) ||
            (!ipv4 && !h.contains('.'))
        return local
    }

    // Auch ein lokaler Hostname kann auf eine öffentliche IP zeigen. Die verbundene
    // Adresse prüfen, ohne den Namen ein zweites Mal per DNS aufzulösen.
    internal fun isLanAddress(ip: InetAddress): Boolean =
        ip.isLoopbackAddress || ip.isLinkLocalAddress ||
            if (ip is Inet6Address) (ip.address[0].toInt() and 0xfe) == 0xfc else ip.isSiteLocalAddress

    // Bei gemischten DNS-Antworten für Heimnetznamen die private Route verwenden.
    // Öffentliches HTTPS und reine IPv6-Antworten bleiben möglich.
    internal fun routes(host: String, addresses: List<InetAddress>): List<InetAddress> =
        if (isLocalHost(host)) addresses.filter(::isLanAddress).ifEmpty { addresses } else addresses

    /** Relative URL des Servers (z. B. /api/covers/..) absolut machen. */
    fun resolve(base: String, path: String?): String? {
        if (path.isNullOrBlank()) return null
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        return base.trimEnd('/') + (if (path.startsWith("/")) path else "/$path")
    }
}

/** Ergebnis eines Sammelabrufs. [checked] = Titel, zu denen der Server eine Aussage gemacht hat. */
class TrackLookup(val tracks: Map<String, Track>, val checked: Set<String>) {
    /** Gefundene Titel in der gewünschten Reihenfolge, mehrfach genannte auch mehrfach. */
    fun inOrder(ids: List<String>): List<Track> = ids.mapNotNull { tracks[it] }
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

    /**
     * Konto und Rolle; null = älterer Server ohne Rollen.
     * [base] und [token] nur direkt nach der Anmeldung, bevor die Sitzung gespeichert ist.
     */
    suspend fun me(base: String? = null, token: String? = null): Me? = orNullIfOld {
        val req = request("/api/auth/me", base, auth = token == null)
        token?.let { req.header("Authorization", "Bearer $it") }
        decode<Me>(execute(req.get().build()))
    }

    // ---------- Persönliches (ab Server 2.0; null bzw. false = Server kennt es nicht) ----------
    suspend fun home(): HomeFeed? = orNullIfOld { get<HomeFeed>("/api/home") }

    /** [period] = JJJJ oder JJJJ-MM. */
    suspend fun stats(period: String): ListenStats? = orNullIfOld { get<ListenStats>("/api/stats?period=" + seg(period)) }

    suspend fun mix(mode: MixMode, year: Int? = null, genre: String? = null): List<Track>? = orNullIfOld {
        val filter = year?.let { "&year=$it" }.orEmpty() +
            genre?.trim()?.takeIf { it.isNotEmpty() }?.let { "&genre=" + seg(it) }.orEmpty()
        get<Items<Track>>("/api/mix?mode=${mode.key}$filter").items
    }

    /** Einen auf diesem Gerät gehörten Titel melden. */
    suspend fun addHistory(trackId: String): Boolean = orNullIfOld {
        val rb = json.encodeToString(HistoryRequest(trackId)).toRequestBody(jsonType)
        execute(request("/api/history", null, true).post(rb).build())
    } != null

    suspend fun handoff(): HandoffState? = orNullIfOld { get<HandoffResponse>("/api/handoff") }?.state

    suspend fun saveHandoff(state: HandoffState): Boolean = orNullIfOld {
        val rb = json.encodeToString(state.copy(updatedAt = null)).toRequestBody(jsonType)
        execute(request("/api/handoff", null, true).put(rb).build())
    } != null

    /** Ältere Server kennen den Aufruf nicht (404/405). Das ist weder ein Fehler noch „offline“, ein fehlender Titel schon. */
    private suspend fun <T : Any> orNullIfOld(block: suspend () -> T): T? = try {
        block()
    } catch (e: ApiException) {
        if ((e.status == 404 || e.status == 405) && !e.isGone) null else throw e
    }

    // ---------- Bibliothek ----------
    suspend fun albums(): List<Album> = get<Items<Album>>("/api/albums").items
    suspend fun album(id: String): AlbumDetail = get("/api/albums/${seg(id)}")
    suspend fun track(id: String): Track = get("/api/tracks/${seg(id)}")

    /**
     * Viele Titel auf einmal nachschlagen (höchstens [MAX_RESOLVE] je Anfrage). Ältere Server kennen
     * den Sammelabruf nicht (404/405): dann einzeln, aber höchstens [MAX_SINGLE_LOOKUPS] Titel.
     * Was so nicht geprüft werden konnte, fehlt in [TrackLookup.checked].
     */
    suspend fun lookupTracks(ids: Collection<String>): TrackLookup {
        val wanted = ids.filter { TRACK_ID.matches(it) }.distinct()
        val found = HashMap<String, Track>()
        val checked = HashSet<String>()
        for (chunk in wanted.chunked(MAX_RESOLVE)) {
            val items = try {
                post<TrackIdsRequest, Items<Track>>("/api/tracks/resolve", TrackIdsRequest(chunk)).items
            } catch (e: ApiException) {
                if (e.status == 404 || e.status == 405) break // älterer Server
                throw e
            }
            val asked = chunk.toHashSet()
            items.forEach { if (it.id in asked) found[it.id] = it }
            checked += asked
        }
        for (part in wanted.filter { it !in checked }.take(MAX_SINGLE_LOOKUPS).chunked(PARALLEL_LOOKUPS)) {
            val results = coroutineScope { part.map { id -> async { id to lookupSingle(id) } }.awaitAll() }
            for ((id, result) in results) {
                result ?: continue
                checked += id
                result.track?.let { found[id] = it }
            }
        }
        return TrackLookup(found, checked)
    }

    private class Single(val track: Track?)

    /** null = nicht feststellbar. Ohne Verbindung oder Anmeldung abbrechen. */
    private suspend fun lookupSingle(id: String): Single? = try {
        Single(track(id))
    } catch (e: ApiException) {
        when {
            e.isGone -> Single(null)
            e.isNetwork || e.isUnauthorized -> throw e
            else -> null
        }
    }

    /** Inhalt eines Ordners ("" = Musikordner selbst): Unterordner und direkt enthaltene Titel. */
    suspend fun folder(path: String = ""): FolderDetail =
        get("/api/folders?path=" + java.net.URLEncoder.encode(path, "UTF-8"))
    suspend fun tracks(limit: Int = 500, offset: Long = 0): Items<Track> =
        get("/api/tracks?limit=$limit&offset=$offset")
    suspend fun search(q: String): SearchResult =
        get("/api/search?q=" + java.net.URLEncoder.encode(q, "UTF-8"))

    /**
     * Bibliothek neu einlesen. Der Server antwortet erst, wenn er fertig ist; bei großen Sammlungen dauert das länger
     * als eine Anfrage warten darf. Dann zeigt der Status, wann er fertig ist (null = ohne Zahlen).
     */
    suspend fun rescan(pollMs: Long = 2_000, maxWaitMs: Long = 15 * 60_000): RescanResult? {
        try {
            return postNoBody("/api/library/rescan")
        } catch (e: ApiException) {
            currentCoroutineContext().ensureActive()
            // Nur Abbruch oder Zeitlimit (auch vom Proxy davor) heisst: der Server arbeitet vielleicht noch
            if (e.code != ApiException.NETWORK && e.status !in GATEWAY_STATUS) throw e
        }
        withTimeoutOrNull(maxWaitMs) {
            while (libraryStatus().scanning) delay(pollMs)
            true
        } ?: throw ApiException(200, "SCAN_RUNNING", "Der Server liest die Bibliothek noch ein. Neue Titel erscheinen, sobald er fertig ist.")
        return null
    }

    suspend fun libraryStatus(): LibraryStatus = get("/api/library/status")

    // ---------- Server-Lautsprecher ----------
    suspend fun player(previous: PlayerState? = null): PlayerState {
        val version = previous?.queueVersion ?: return get("/api/player")
        val state = get<PlayerState>("/api/player?known_queue=" + seg(version))
        return if (state.queueVersion == version) state.copy(queue = previous.queue) else state
    }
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
    suspend fun renamePlaylist(id: String, name: String, version: String? = null): String? {
        val path = "/api/playlists/${seg(id)}" + playlistVersion(version)
        val rb = json.encodeToString(PlaylistRename(name)).toRequestBody(jsonType)
        return decode<PlaylistRevision>(execute(request(path, null, true).patch(rb).build())).updatedAt
    }
    suspend fun deletePlaylist(id: String) {
        execute(request("/api/playlists/${seg(id)}", null, true).delete().build())
    }
    suspend fun addToPlaylist(id: String, ids: List<String>, version: String? = null): String? {
        val path = "/api/playlists/${seg(id)}/tracks" + playlistVersion(version)
        return post<TrackIdsRequest, PlaylistRevision>(path, TrackIdsRequest(ids)).updatedAt
    }
    suspend fun removeFromPlaylist(id: String, position: Int, version: String? = null): String? {
        val path = "/api/playlists/${seg(id)}/tracks/$position" + playlistVersion(version)
        return decode<PlaylistRevision>(execute(request(path, null, true).delete().build())).updatedAt
    }
    suspend fun movePlaylistTrack(id: String, from: Int, to: Int, version: String? = null): String? {
        val path = "/api/playlists/${seg(id)}/move" + playlistVersion(version)
        return post<MoveRequest, PlaylistRevision>(path, MoveRequest(from, to)).updatedAt
    }

    private fun playlistVersion(version: String?) = version?.let { "?expected_updated_at=" + seg(it) }.orEmpty()

    // ---------- intern ----------
    private fun seg(id: String): String = java.net.URLEncoder.encode(id, "UTF-8")

    private suspend inline fun <reified T> get(path: String, base: String? = null, auth: Boolean = true): T {
        return decode(execute(request(path, base, auth).get().build()))
    }

    private suspend inline fun <reified B, reified T> post(path: String, payload: B, base: String? = null, auth: Boolean = true): T {
        val rb = json.encodeToString(payload).toRequestBody(jsonType)
        return decode(execute(request(path, base, auth).post(rb).build()))
    }

    private suspend inline fun <reified T> postNoBody(path: String): T {
        return decode(execute(request(path, null, true).post(EMPTY).build()))
    }

    private inline fun <reified T> decode(body: String): T = try {
        json.decodeFromString(body)
    } catch (e: IllegalArgumentException) { // SerializationException: kein (passendes) JSON
        throw ApiException(200, ApiException.BAD_RESPONSE, "Unerwartete Antwort vom Server.")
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

    /** Wird der Aufruf nicht mehr gebraucht (z. B. überholte Suche), bricht auch die Anfrage ab. */
    private suspend fun execute(req: Request): String = withContext(Dispatchers.IO) {
        val call = http.newCall(req)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            cont.resumeWith(runCatching { read(call) })
        }
    }

    private fun read(call: Call): String =
        try {
            call.execute().use { resp ->
                val text = resp.body.string()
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
        } catch (_: CleartextBlocked) {
            throw ApiException(0, ApiException.HTTPS_REQUIRED, "Für diese Verbindung ist HTTPS erforderlich.")
        } catch (e: IOException) {
            throw ApiException(0, ApiException.NETWORK, "Server nicht erreichbar (${e.javaClass.simpleName})")
        }

    companion object {
        private val GATEWAY_STATUS = setOf(502, 503, 504, 524)
        /** Obergrenze des Servers je Sammelabruf. */
        const val MAX_RESOLVE = 500
        /** Einzelabrufe bei älteren Servern begrenzen. */
        const val MAX_SINGLE_LOOKUPS = 300
        private const val PARALLEL_LOOKUPS = 8
        private val TRACK_ID = Regex("t_[0-9a-f]{64}")
        private val EMPTY: RequestBody = ByteArray(0).toRequestBody(null)

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .followSslRedirects(false)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    ServerUrl.routes(hostname, Dns.SYSTEM.lookup(hostname))
            })
            .addInterceptor { chain ->
                val request = chain.request()
                if (!request.url.isHttps && ServerUrl.isInsecurePublic(request.url.toString())) {
                    throw CleartextBlocked()
                }
                chain.proceed(request)
            }
            .addNetworkInterceptor { chain ->
                // Für jeden HTTP-Aufruf einschließlich Weiterleitungen, vor dem Senden
                // von Passwort, Token oder Nutzdaten. Gilt auch für mediaHttp.
                val request = chain.request()
                if (!request.url.isHttps) {
                    val connection = chain.connection()
                    val peer = connection?.socket()?.inetAddress
                    if (connection?.route()?.proxy?.type() != Proxy.Type.DIRECT ||
                        peer == null || !ServerUrl.isLanAddress(peer) ||
                        ServerUrl.isInsecurePublic(request.url.toString())
                    ) throw CleartextBlocked()
                }
                chain.proceed(request)
            }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
