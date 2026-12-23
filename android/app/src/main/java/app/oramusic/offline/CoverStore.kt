package app.oramusic.offline

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.buffer
import okio.sink
import okio.source

/**
 * Cover der heruntergeladenen Titel als Dateien der App, damit sie auch ohne Netz da sind.
 * [client] liefert gespeicherte Cover ohne Serveranfrage und laedt alles andere wie [http].
 * Ohne Android-Abhaengigkeit (Unit-Tests). [sync] darf nur einmal gleichzeitig laufen.
 */
class CoverStore(
    private val dir: File,
    http: OkHttpClient,
    private val maxTotal: Long = MAX_TOTAL,
    private val maxImage: Long = MAX_IMAGE,
) {
    // Im Hintergrund nur die gepruefte Serveradresse abrufen, auch bei einer Weiterleitung.
    private val downloadHttp = http.newBuilder().followRedirects(false).build()

    /** Fuer Bilder in App, Benachrichtigung und Sperrbildschirm. */
    val client: OkHttpClient = http.newBuilder().addInterceptor(::serve).build()

    @Volatile private var alternatives: Map<String, String> = emptyMap()

    /** Bei geänderter Adresse das letzte verfügbare Bild desselben Titels behalten, auch über Neustarts. */
    internal fun keepPrevious(before: OfflineIndex, after: OfflineIndex): OfflineIndex {
        val base = after.serverUrl
        val previous = mutableMapOf<String, String>()
        if (base != null && base == before.serverUrl && before.username == after.username) {
            fun stored(url: String): Boolean = ownCover(base, url)?.let { File(dir, fileName(it)).isFile } == true
            fun remember(old: String?, new: String?) {
                if (old == null || new == null || new in previous) return
                val fallback = before.previousCovers[old]
                if (old == new && fallback == null) return
                if (stored(new)) return
                if (old != new && stored(old)) previous[new] = old
                else if (fallback != null && stored(fallback)) previous[new] = fallback
            }
            after.tracks.forEach { (id, t) -> remember(before.tracks[id]?.coverUrl, t.coverUrl) }
            after.pins.forEach { (id, p) -> remember(before.pins[id]?.coverUrl, p.coverUrl) }
        }
        return if (previous == after.previousCovers) after else after.copy(previousCovers = previous)
    }

    /** Belegter Speicher, Stand des letzten [sync]. */
    @Volatile var bytes = 0L
        private set

    // Fehlende oder unbrauchbare Bilder bis zum naechsten App-Start nicht erneut anfragen
    private val rejected = HashSet<String>()

    /** Speichergrenze erreicht: erst wieder laden, wenn etwas geloescht wurde. */
    private var full = false

    /**
     * Speicher an [needed] anpassen: Ueberzaehliges loeschen, Fehlendes laden (wichtigste zuerst).
     * [allowed] wird vor jedem Bild gefragt (z. B. nur im WLAN). Bei Netzverlust geht es beim naechsten Mal weiter.
     */
    suspend fun sync(
        base: String?,
        needed: Collection<String>,
        previous: Map<String, String> = emptyMap(),
        allowed: () -> Boolean,
    ) {
        // URL-Parsing und Hashes für große Ordner nebenläufig vorbereiten.
        // Die Abfrage der Media3-Anforderungen über allowed bleibt auf dem aufrufenden Thread.
        val wanted = withContext(Dispatchers.IO) {
            val urls = LinkedHashMap<String, HttpUrl>()
            val keep = mutableMapOf<String, String>()
            for (u in needed) {
                val url = ownCover(base, u) ?: continue
                val name = fileName(url)
                urls[name] = url
                val old = previous[u]?.let { ownCover(base, it) } ?: continue
                if (!File(dir, name).isFile) keep[name] = fileName(old)
            }
            alternatives = keep
            urls
        }
        val pending = withContext(Dispatchers.IO) {
            val stored = cleanUp(wanted.keys + alternatives.values)
            rejected.retainAll(wanted.keys)
            wanted.filterKeys { it !in stored && it !in rejected }
        }
        var failures = 0
        for ((name, url) in pending) {
            if (full || failures >= MAX_FAILURES || !allowed()) break
            when (fetch(url, name)) {
                Loaded.OK -> failures = 0
                Loaded.REJECTED -> { failures = 0; rejected += name }
                Loaded.FAILED -> failures++
                Loaded.FULL -> full = true
                Loaded.DENIED -> break
            }
        }
        if (alternatives.isNotEmpty()) withContext(Dispatchers.IO) {
            val remaining = alternatives.filterKeys { !File(dir, it).isFile }
            if (remaining.size != alternatives.size) {
                alternatives = remaining
                cleanUp(wanted.keys + remaining.values)
            }
        }
    }

    private enum class Loaded { OK, REJECTED, FAILED, DENIED, FULL }

    private fun cleanUp(keep: Set<String>): Set<String> {
        val (stay, gone) = dir.listFiles().orEmpty().partition { it.name in keep }
        gone.forEach { it.delete() }
        if (gone.isNotEmpty()) full = false
        bytes = stay.sumOf { it.length() }
        return stay.mapTo(HashSet()) { it.name }
    }

    /** Ein Abbruch (z. B. Abmelden) beendet auch eine haengende Verbindung sofort. */
    private suspend fun fetch(url: HttpUrl, name: String): Loaded = coroutineScope {
        val call = downloadHttp.newCall(Request.Builder().url(url).build())
        val guard = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            withContext(Dispatchers.IO) { load(call, name) }
        } finally {
            guard.cancel()
        }
    }

    /** Erst vollstaendig in eine Nebendatei laden: Ein Abbruch hinterlaesst nie ein halbes Bild. */
    private fun load(call: Call, name: String): Loaded {
        val part = File(dir, "$name.part")
        try {
            call.execute().use { res ->
                if (res.code == 401 || res.code == 403) return Loaded.DENIED
                if (res.code == 408 || res.code == 429 || res.code >= 500) return Loaded.FAILED
                if (!res.isSuccessful) return Loaded.REJECTED
                val src = res.body.source()
                if (imageType(src.peek().readAtMost(HEADER)) == null) return Loaded.REJECTED
                dir.mkdirs()
                var size = 0L
                part.sink().buffer().use { out ->
                    while (true) {
                        val n = src.read(out.buffer, CHUNK)
                        if (n < 0) break
                        size += n
                        if (size > maxImage) return Loaded.REJECTED
                        if (bytes + size > maxTotal) return Loaded.FULL
                        out.emitCompleteSegments()
                    }
                }
                if (!part.renameTo(File(dir, name))) return Loaded.FAILED
                bytes += size
                return Loaded.OK
            }
        } catch (_: IOException) {
            return Loaded.FAILED
        } finally {
            part.delete()
        }
    }

    private fun serve(chain: Interceptor.Chain): Response {
        val req = chain.request()
        return stored(req) ?: chain.proceed(req)
    }

    private fun stored(req: Request): Response? {
        if (req.method != "GET" || COVER_PATH !in req.url.encodedPath) return null
        val name = fileName(req.url)
        val current = File(dir, name)
        val file = if (current.isFile) current else File(dir, alternatives[name] ?: return null)
        return try {
            val src = file.source().buffer()
            val type = imageType(src.peek().readAtMost(HEADER))
            if (type == null) {
                src.close()
                return null
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                // Liegt schon auf dem Geraet: kein zweites Mal im Bild-Cache ablegen
                .header("Cache-Control", "no-store")
                .body(src.asResponseBody(type.toMediaType(), file.length()))
                .build()
        } catch (_: IOException) {
            null // gerade geloescht oder unlesbar: normal laden
        }
    }

    companion object {
        private const val COVER_PATH = "/api/covers/"
        private const val HEADER = 12L
        private const val CHUNK = 64L * 1024
        private const val MAX_FAILURES = 3

        /** Wie am Server: groessere Bilder liefert er nicht aus. */
        private const val MAX_IMAGE = 16L * 1024 * 1024
        private const val MAX_TOTAL = 256L * 1024 * 1024

        /** Cover-Adressen fuer alles, was offline angezeigt wird: Listen zuerst, dann Titel und Unterordner. */
        fun needed(idx: OfflineIndex): Set<String> = LinkedHashSet<String>().apply {
            idx.pins.values.mapNotNullTo(this) { it.coverUrl }
            idx.tracks.values.mapNotNullTo(this) { it.coverUrl }
            idx.folders.values.forEach { f -> f.folders.mapNotNullTo(this) { it.coverUrl } }
        }

        /** Nur Cover des eigenen Servers; fremde Adressen nie von selbst abrufen. */
        internal fun ownCover(base: String?, url: String): HttpUrl? {
            val b = base?.toHttpUrlOrNull() ?: return null
            val full = if (url.startsWith("/")) base.trimEnd('/') + url else url
            return full.toHttpUrlOrNull()?.takeIf {
                it.scheme == b.scheme && it.host == b.host && it.port == b.port &&
                    it.encodedPath.startsWith(b.encodedPath.trimEnd('/') + COVER_PATH)
            }
        }

        /** Hash der Adresse ohne Signatur: Nichts aus der Adresse wird je Teil eines Dateipfads. */
        internal fun fileName(url: HttpUrl): String =
            url.newBuilder().removeAllQueryParameters("sig").fragment(null).build().toString().encodeUtf8().sha256().hex()

        private fun BufferedSource.readAtMost(n: Long): Buffer = Buffer().also { out ->
            while (out.size < n) if (read(out, n - out.size) < 0) break
        }

        /** Am Inhalt erkannt, damit z. B. eine Fehlerseite nie als Bild gespeichert wird. */
        private fun imageType(head: Buffer): String? {
            val b = head.readByteString()
            return when {
                b.hex().startsWith("ffd8ff") -> "image/jpeg"
                b.hex().startsWith("89504e470d0a1a0a") -> "image/png"
                b.size >= 12 && b.substring(0, 4).utf8() == "RIFF" && b.substring(8, 12).utf8() == "WEBP" -> "image/webp"
                else -> null
            }
        }
    }
}
