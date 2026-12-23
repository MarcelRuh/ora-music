package app.oramusic

import app.oramusic.data.Folder
import app.oramusic.data.Track
import app.oramusic.offline.CoverStore
import app.oramusic.offline.FolderSnap
import app.oramusic.offline.OfflineIndex
import app.oramusic.offline.OfflineKeys
import app.oramusic.offline.Pin
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CoverStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var base: String
    private lateinit var dir: File
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private var answer: (String) -> MockResponse = { image(jpeg()) }

    @Before fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer(request.target)
        }
        server.start()
        base = server.url("/").toString().trimEnd('/')
        dir = File(tmp.root, "offline_covers")
    }

    @After fun tearDown() = server.close()

    private fun jpeg(size: Int = 100, fill: Int = 1) = ByteArray(size) { fill.toByte() }.also {
        it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte()
    }

    private fun image(bytes: ByteArray) =
        MockResponse.Builder().code(200).setHeader("Content-Type", "image/jpeg").body(Buffer().write(bytes)).build()

    private fun status(code: Int) = MockResponse.Builder().code(code).body("x").build()
    private fun store(total: Long = 10_000, image: Long = 5_000) = CoverStore(dir, http, total, image)
    private fun url(id: String, sig: String = "s") = "/api/covers/$id?sig=$sig"
    private fun files() = dir.list().orEmpty().toList()

    /** Wie Coil und Media3 ohne Netz: Server aus. */
    private fun load(store: CoverStore, path: String, offline: Boolean = false): ByteArray? {
        val req = Request.Builder().url(base + path)
        if (offline) req.cacheControl(CacheControl.FORCE_CACHE)
        return store.client.newCall(req.build()).execute().use { if (it.isSuccessful) it.body.bytes() else null }
    }

    @Test fun coverIsThereWithoutNetworkAfterRestart() = runBlocking {
        store().sync(base, listOf(url("a"))) { true }
        server.close()
        val restarted = store()
        assertArrayEquals(jpeg(), load(restarted, url("a")))
        assertArrayEquals(jpeg(), load(restarted, url("a"), offline = true))
        assertNull(load(restarted, url("b"), offline = true))
        try {
            load(restarted, url("b"))
            fail("Unbekanntes Cover darf ohne Netz nicht geliefert werden")
        } catch (_: IOException) {
        }
    }

    @Test fun storedCoversAreNeitherLoadedNorRequestedAgain() = runBlocking {
        val s = store()
        s.sync(base, listOf(url("a"), url("a"), url("a", sig = "neu"))) { true }
        s.sync(base, listOf(url("a"))) { true }
        store().sync(base, listOf(url("a", sig = "neu"))) { true }
        load(s, url("a", sig = "neu"))
        assertEquals(1, server.requestCount)
        assertEquals(100L, s.bytes)
    }

    @Test fun storedResponseIsNotCachedTwice() = runBlocking {
        val s = store()
        s.sync(base, listOf(url("a"))) { true }
        s.client.newCall(Request.Builder().url(base + url("a")).build()).execute().use {
            assertTrue(it.cacheControl.noStore)
            assertEquals("image/jpeg", it.header("Content-Type") ?: it.body.contentType().toString())
        }
    }

    @Test fun newVersionReplacesOldCover() = runBlocking {
        val s = store()
        s.sync(base, listOf(url("a") + "&v=1")) { true }
        answer = { image(jpeg(fill = 2)) }
        s.sync(base, listOf(url("a") + "&v=2")) { true }
        assertArrayEquals(jpeg(fill = 2), load(s, url("a") + "&v=2"))
        assertEquals(1, files().size)
    }

    @Test fun foreignAddressesAreNeverRequested() = runBlocking {
        val own = "http://ora.local:8080/musik"
        assertEquals("$own/api/covers/a?sig=s", CoverStore.ownCover(own, "$own${url("a")}").toString())
        assertEquals("http://ora.local:8080/musik/api/covers/a?sig=s", CoverStore.ownCover(own, url("a")).toString())
        for (bad in listOf(
            "http://fremd.example/musik/api/covers/a", "https://ora.local:8080/musik/api/covers/a",
            "http://ora.local:9090/musik/api/covers/a", "http://ora.local:8080/api/covers/a",
            "//fremd.example/api/covers/a", "/api/covers/../../api/tracks", "/api/tracks/x/stream",
            "file:///data/data/app/x", "content://x/api/covers/a", "",
        )) assertNull(bad, CoverStore.ownCover(own, bad))
        assertNull(CoverStore.ownCover(null, url("a")))

        val other = MockWebServer().apply { start() }
        try {
            store().sync(base, listOf(other.url("/api/covers/a").toString())) { true }
            assertEquals(0, other.requestCount + server.requestCount)
        } finally {
            other.close()
        }
    }

    @Test fun backgroundSyncDoesNotFollowCoverRedirects() = runBlocking {
        answer = { path ->
            if ("redirect" in path) MockResponse.Builder().code(302).setHeader("Location", "/other").build()
            else image(jpeg())
        }
        store().sync(base, listOf(url("redirect"))) { true }
        assertEquals(1, server.requestCount)
        assertTrue(files().isEmpty())
    }

    @Test fun fileNamesContainNothingFromTheAddress() {
        val name = CoverStore.fileName("$base/api/covers/..%2F..%2Fgeheim?sig=x".toHttpUrl())
        assertTrue(Regex("[0-9a-f]{64}").matches(name))
        assertNotEquals(name, CoverStore.fileName("http://anderer.local/api/covers/..%2F..%2Fgeheim?sig=x".toHttpUrl()))
    }

    @Test fun missingAndBrokenImagesAreSkippedAndNotRetried() = runBlocking {
        answer = {
            when {
                "fehlt" in it -> status(404)
                "html" in it -> MockResponse.Builder().code(200).body("<html>Anmeldung</html>").build()
                "leer" in it -> MockResponse.Builder().code(200).build()
                "gross" in it -> image(jpeg(5_001))
                else -> image(jpeg())
            }
        }
        val s = store()
        val urls = listOf(url("fehlt"), url("html"), url("leer"), url("gross"), url("a"))
        s.sync(base, urls) { true }
        assertEquals(1, files().size)
        assertArrayEquals(jpeg(), load(s, url("a")))
        s.sync(base, urls) { true }
        assertEquals(5, server.requestCount)
    }

    @Test fun stopsWhenServerIsDownAndResumesLater() = runBlocking {
        answer = { status(502) }
        val s = store()
        val urls = (1..20).map { url("c$it") }
        s.sync(base, urls) { true }
        assertEquals(3, server.requestCount)
        answer = { image(jpeg()) }
        s.sync(base, urls) { true }
        assertEquals(20, files().size)
    }

    @Test fun expiredSessionStopsAtOnce() = runBlocking {
        answer = { status(401) }
        store().sync(base, listOf(url("a"), url("b"))) { true }
        assertEquals(1, server.requestCount)
    }

    @Test fun totalSizeIsLimited() = runBlocking {
        answer = { image(jpeg(1_000)) }
        val s = store(total = 3_500)
        val urls = (1..10).map { url("c$it") }
        s.sync(base, urls) { true }
        assertEquals(3, files().size)
        assertEquals(3_000L, s.bytes)
        // Voll: nicht bei jedem Abgleich erneut anfragen
        val before = server.requestCount
        s.sync(base, urls) { true }
        assertEquals(before, server.requestCount)
        // Platz geschaffen: es geht weiter
        s.sync(base, urls.drop(1)) { true }
        assertEquals(3, files().size)
        assertTrue(server.requestCount > before)
    }

    @Test fun waitsForWifiButKeepsStoredCovers() = runBlocking {
        val s = store()
        s.sync(base, listOf(url("a"))) { true }
        s.sync(base, listOf(url("a"), url("b"))) { false }
        assertEquals(1, server.requestCount)
        assertArrayEquals(jpeg(), load(s, url("a")))
        // Verbindung wechselt mittendrin: nach dem laufenden Bild ist Schluss
        var left = 1
        s.sync(base, listOf(url("a"), url("b"), url("c"))) { left-- > 0 }
        assertEquals(2, server.requestCount)
    }

    @Test fun replacementWaitsForWifiAndSuccessfulDownloadAcrossRestart() = runBlocking {
        fun index(cover: String) = OfflineIndex(
            serverUrl = base, username = "me",
            tracks = mapOf("t" to Track(id = "t", title = "Titel", coverUrl = cover)),
        )
        val old = index(url("a_old"))
        val s = store()
        s.sync(base, CoverStore.needed(old)) { true }
        val fresh = index(url("c_new"))
        assertTrue(s.keepPrevious(old, fresh.copy(username = "other")).previousCovers.isEmpty())
        val changed = s.keepPrevious(old, fresh)
        s.sync(base, CoverStore.needed(changed), changed.previousCovers) { false }
        assertArrayEquals(jpeg(), load(s, url("c_new"), offline = true))
        assertEquals(1, server.requestCount)

        val restarted = store()
        val retry = restarted.keepPrevious(changed, fresh)
        answer = { status(503) }
        restarted.sync(base, CoverStore.needed(retry), retry.previousCovers) { true }
        assertArrayEquals(jpeg(), load(restarted, url("c_new"), offline = true))
        answer = { image(jpeg(fill = 2)) }
        restarted.sync(base, CoverStore.needed(retry), retry.previousCovers) { true }
        assertArrayEquals(jpeg(fill = 2), load(restarted, url("c_new"), offline = true))
        assertNull(load(restarted, url("a_old"), offline = true))
        assertEquals(1, files().size)
        assertTrue(restarted.keepPrevious(retry, fresh).previousCovers.isEmpty())
    }

    @Test fun emptyIndexDeletesEverythingEvenOffline() = runBlocking {
        val s = store()
        s.sync(base, listOf(url("a"), url("b"))) { true }
        File(dir, "rest.part").writeText("x")
        server.close()
        s.sync(null, CoverStore.needed(OfflineIndex())) { false }
        assertTrue(files().isEmpty())
        assertEquals(0L, s.bytes)
    }

    @Test fun cancelStopsHangingRequestWithoutLeftovers() = runBlocking {
        answer = {
            MockResponse.Builder().code(200).body(Buffer().write(jpeg(4_000))).throttleBody(1_000, 10, TimeUnit.SECONDS).build()
        }
        val s = store()
        val job = launch(Dispatchers.Default) { s.sync(base, listOf(url("a"))) { true } }
        withContext(Dispatchers.IO) { server.takeRequest() }
        withTimeout(5_000) { job.cancelAndJoin() }
        assertTrue(files().isEmpty())
    }

    @Test fun neededCoversComeFromListsTracksAndFolders() {
        fun track(id: String, cover: String?) = Track(id = id, title = id, coverUrl = cover)
        val pin = Pin("Favoriten", trackIds = listOf("t1", "t2"))
        val idx = OfflineIndex(
            pins = mapOf(OfflineKeys.FAVORITES to pin, OfflineKeys.playlist("p") to Pin("P", coverUrl = "/p")),
            tracks = mapOf("t1" to track("t1", null), "t2" to track("t2", "/t2"), "t3" to track("t3", "/t2")),
            folders = mapOf("f" to FolderSnap("f", folders = listOf(Folder("f/g", "g", 1, "/g"), Folder("f/h", "h")))),
        )
        assertEquals(listOf("/p", "/t2", "/g"), CoverStore.needed(idx).toList())
        assertEquals("/t2", idx.coverOf(pin))
        assertFalse(CoverStore.needed(OfflineIndex()).any())
    }
}
