package app.oramusic

import app.oramusic.data.ApiClient
import app.oramusic.data.ApiException
import app.oramusic.data.HandoffState
import app.oramusic.data.MixMode
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ProtocolException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.Request
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ApiClientTest {
    private lateinit var server: MockWebServer
    private var token: String? = null
    private lateinit var api: ApiClient

    @Before fun setUp() {
        server = MockWebServer().apply { start() }
        val base = server.url("/").toString().trimEnd('/')
        api = ApiClient({ base }, { token })
    }

    @After fun tearDown() = server.close()

    private fun json(code: Int, body: String) =
        MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()

    @Test fun loginSendsCredentialsWithoutBearer() = runTest {
        server.enqueue(json(200, """{"token":"abc","username":"marcel"}"""))
        val r = api.login(server.url("/").toString().trimEnd('/'), "marcel", "geheim", "Pixel")
        assertEquals("abc", r.token)
        val req = server.takeRequest()
        assertEquals("/api/auth/login", req.target)
        assertNull(req.headers["Authorization"])
        assertTrue(req.body!!.utf8().contains("\"device_name\":\"Pixel\""))
    }

    @Test fun idsStayOnePathSegment() = runTest {
        server.enqueue(json(200, """{"id":"t_1","title":"x"}"""))
        server.enqueue(json(404, "{}"))
        api.track("t_1/../../auth?x=1")
        try { api.album("a_1/../x#y"); fail("404 erwartet") } catch (e: ApiException) { assertEquals(404, e.status) }
        assertEquals("/api/tracks/t_1%2F..%2F..%2Fauth%3Fx%3D1", server.takeRequest().target)
        assertEquals("/api/albums/a_1%2F..%2Fx%23y", server.takeRequest().target)
    }

    @Test fun noLoginOnPublicHttp() = runTest {
        try {
            api.login("http://server.invalid", "user", "secret", "Phone")
            fail("HTTP-Anfrage an öffentliche Adresse erlaubt")
        } catch (e: ApiException) {
            assertEquals(ApiException.HTTPS_REQUIRED, e.code)
            assertTrue(e.isNetwork)
        }
        assertFalse(api.http.followSslRedirects)
    }

    @Test fun noHttpCredentialsViaProxy() {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(server.hostName, server.port))
        val client = api.http.newBuilder().proxy(proxy).build()
        server.enqueue(MockResponse())
        val request = Request.Builder().url("http://music.local/").header("Authorization", "Bearer test").build()
        assertThrows(ProtocolException::class.java) { client.newCall(request).execute().close() }
        assertEquals(0, server.requestCount)
    }

    @Test fun redirectChecksHostnameAgainEvenWhenDnsReturnsLoopback() {
        val client = api.http.newBuilder().dns(object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.1"))
        }).build()
        val target = server.url("/other").newBuilder().host("public.invalid").build()
        server.enqueue(MockResponse.Builder().code(302).setHeader("Location", target).build())
        server.enqueue(MockResponse())
        val request = Request.Builder().url(server.url("/")).build()
        assertThrows(ProtocolException::class.java) { client.newCall(request).execute().close() }
        assertEquals(1, server.requestCount)
    }

    @Test fun authenticatedCallsUseBearer() = runTest {
        token = "tok123"
        server.enqueue(json(200, """{"items":[{"id":"a_1","title":"Album","track_count":2}]}"""))
        val albums = api.albums()
        assertEquals("Album", albums.single().title)
        assertEquals("Bearer tok123", server.takeRequest().headers["Authorization"])
    }

    @Test fun serverQueueCanBeReusedUntilVersionChanges() = runTest {
        token = "tok123"
        server.enqueue(json(200, """{"queue":["a","a","b"],"queue_version":"v1"}"""))
        server.enqueue(json(200, """{"index":1,"queue_version":"v1"}"""))
        server.enqueue(json(200, """{"queue":[],"queue_version":"v2"}"""))
        server.enqueue(json(200, """{"queue":["legacy"]}"""))
        val first = api.player()
        val second = api.player(first)
        val third = api.player(second)
        assertEquals("/api/player", server.takeRequest().target)
        assertEquals("/api/player?known_queue=v1", server.takeRequest().target)
        assertEquals(listOf("a", "a", "b"), second.queue)
        assertEquals(1, second.index)
        assertTrue(third.queue.isEmpty())
        assertEquals(listOf("legacy"), api.player(third).queue)
    }

    @Test fun errorCodeAndGermanDetailAreMapped() = runTest {
        token = "t"
        server.enqueue(json(503, """{"detail":"Am Server ist keine Soundkarte freigegeben.","code":"SPEAKER_UNAVAILABLE"}"""))
        try { api.serverCommand("pause"); fail("erwartet ApiException") } catch (e: ApiException) {
            assertEquals(503, e.status)
            assertEquals("SPEAKER_UNAVAILABLE", e.code)
            assertEquals("Am Server ist keine Soundkarte freigegeben.", e.message)
            assertFalse(e.isUnauthorized)
        }
    }

    @Test fun unauthorizedIsDetected() = runTest {
        server.enqueue(json(401, """{"detail":"Bitte anmelden.","code":"UNAUTHORIZED"}"""))
        try { api.player(); fail() } catch (e: ApiException) { assertTrue(e.isUnauthorized) }
    }

    @Test fun onlySessionCodesLogOut() {
        assertFalse(ApiException(401, "SOMETHING_ELSE", "x").isUnauthorized)
        assertTrue(ApiException(401, "BAD_CREDENTIALS", "x").isUnauthorized)
    }

    /** Antworten eines Reverse-Proxys (ohne ORA-Fehlercode) heissen "nicht erreichbar", nicht "abgemeldet"/"geloescht". */
    @Test fun proxyAnswersCountAsUnreachable() = runTest {
        token = "t"
        for (status in listOf(401, 403, 404, 502, 503, 504, 530)) {
            server.enqueue(MockResponse.Builder().code(status).body("<html>Bad Gateway</html>").build())
            try { api.playlist("p_1"); fail("erwartet ApiException") } catch (e: ApiException) {
                assertTrue("$status", e.isNetwork)
                assertFalse("$status", e.isUnauthorized)
                assertFalse("$status", e.isGone)
            }
        }
    }

    @Test fun ownServerErrorsAreNotUnreachable() = runTest {
        token = "t"
        for (code in listOf("SPEAKER_UNAVAILABLE", "TRANSCODE_BUSY", "MUSIC_DIR_UNREADABLE")) {
            server.enqueue(json(503, """{"detail":"x","code":"$code"}"""))
            try { api.player(); fail("erwartet ApiException") } catch (e: ApiException) { assertFalse(code, e.isNetwork) }
        }
        server.enqueue(MockResponse.Builder().code(500).body("Internal Server Error").build())
        try { api.player(); fail("erwartet ApiException") } catch (e: ApiException) { assertFalse(e.isNetwork) }
    }

    @Test fun onlyOwnNotFoundMeansGone() {
        assertTrue(ApiException(404, "NOT_FOUND", "x").isGone)
        assertFalse(ApiException(422, "INVALID_REQUEST", "x").isGone)
        assertFalse(ApiException(422, "INVALID_PATH", "x").isGone)
        assertFalse(ApiException(404, "HTTP_404", "x").isGone)
        assertFalse(ApiException(404, "HTTP_ERROR", "x").isGone)
        assertFalse(ApiException(503, "MUSIC_DIR_UNREADABLE", "x").isGone)
    }

    /** WLAN-Anmeldeseite oder abgeschnittene Antwort mit Status 200: sauberer Fehler statt Absturz. */
    @Test fun unreadableAnswerIsAnApiException() = runTest {
        token = "t"
        for (body in listOf("<html>Anmelden</html>", "{\"items\":[{\"id\"", "", "[]")) {
            server.enqueue(MockResponse.Builder().code(200).body(body).build())
            try { api.album("a_1"); fail("erwartet ApiException: $body") } catch (e: ApiException) {
                assertEquals(ApiException.BAD_RESPONSE, e.code)
                assertTrue(e.isNetwork)
            }
        }
    }

    @Test fun incompleteResponsesDoNotLookLikeEmptyPins() = runTest {
        token = "t"
        for (body in listOf("", "{}", """{"error":"unavailable"}""")) {
            server.enqueue(json(200, body))
            try { api.favorites(); fail("Favoriten") } catch (e: ApiException) { assertTrue(e.isNetwork) }
            server.enqueue(json(200, body))
            try { api.folder(); fail("Ordner") } catch (e: ApiException) { assertTrue(e.isNetwork) }
        }
        server.enqueue(json(200, """{"items":[]}"""))
        assertTrue(api.favorites().isEmpty())
    }

    @Test fun emptyScanningAndUnreadableLibrariesProtectOfflineFiles() = runTest {
        token = "t"
        for (fields in listOf(
            """{"total_tracks":0,"music_dir_readable":true,"scanning":false}""",
            """{"total_tracks":4,"music_dir_readable":false,"scanning":false}""",
            """{"total_tracks":4,"music_dir_readable":true,"scanning":true}""",
        )) {
            server.enqueue(json(200, fields))
            assertFalse(api.libraryStatus().allowsOfflineRemoval)
            assertEquals("/api/library/status", server.takeRequest().target)
        }
        server.enqueue(json(200, """{"total_tracks":4,"music_dir_readable":true,"scanning":false}"""))
        assertTrue(api.libraryStatus().allowsOfflineRemoval)
    }

    @Test fun searchDecodesArtistsAsList() = runTest {
        token = "t"
        server.enqueue(json(200, """{"albums":[],"tracks":[],"artists":[{"name":"Band","album_count":1,"track_count":3}]}"""))
        val r = api.search("band")
        assertEquals("Band", r.artists.single().name)
        assertEquals(3, r.artists.single().trackCount)
    }

    @Test fun networkErrorIsMarked() = runTest {
        server.close()
        try { api.albums(); fail() } catch (e: ApiException) { assertTrue(e.isNetwork) }
    }

    // ---------- Favoriten / Playlists / Modus (Antworten wie vom echten Server) ----------

    @Test fun favoritesDecodeAndTogglePutDelete() = runTest {
        token = "t"
        server.enqueue(json(200, """{"items":[{"id":"t_1","title":"Song A2","artist":"Artist A","album":"Album A","album_id":"a_1","track_no":2,"disc_no":1,"year":null,"duration_ms":6034,"format":"mp3","favorite":true,"stream_url":"/api/tracks/t_1/stream","cover_url":null}]}"""))
        val favs = api.favorites()
        assertTrue(favs.single().favorite)
        server.takeRequest()
        server.enqueue(json(200, """{"ok":true}"""))
        api.setFavorite("t_1", true)
        server.takeRequest().let { assertEquals("PUT", it.method); assertEquals("/api/favorites/t_1", it.target) }
        server.enqueue(json(200, """{"ok":true}"""))
        api.setFavorite("t_1", false)
        server.takeRequest().let { assertEquals("DELETE", it.method); assertEquals("/api/favorites/t_1", it.target) }
    }

    @Test fun playlistDetailKeepsPositions() = runTest {
        token = "t"
        server.enqueue(json(200, """{"playlist":{"id":"p_1","name":"Zweite","created_at":"2026-12-10T00:39:26+00:00","updated_at":"2026-12-10T00:39:32+00:00","track_count":2,"duration_ms":12068,"cover_url":null},"tracks":[{"position":0,"id":"t_b","title":"Song B3","favorite":false,"stream_url":"/s"},{"position":1,"id":"t_a","title":"Song A1","favorite":true,"stream_url":"/s"}]}"""))
        val d = api.playlist("p_1")
        assertEquals("Zweite", d.playlist.name)
        assertEquals("2026-12-10T00:39:32+00:00", d.playlist.updatedAt)
        assertEquals(2, d.playlist.trackCount)
        assertEquals(listOf(0, 1), d.tracks.map { it.position })
        val withGap = d.copy(tracks = listOf(d.tracks[0], d.tracks[1].copy(position = 3)))
        assertEquals(3, withGap.positionAt(1))
        assertTrue(d.tracks[1].favorite)
    }

    @Test fun playlistEditsSendExactVersionAndHandleConflict() = runTest {
        val version = "2026-12-10T00:39:32.123456+00:00"
        val query = "?expected_updated_at=2026-12-10T00%3A39%3A32.123456%2B00%3A00"
        server.enqueue(json(200, """{"id":"p","name":"P","updated_at":"next"}"""))
        assertEquals("next", api.removeFromPlaylist("p", 2, version))
        assertEquals("/api/playlists/p/tracks/2$query", server.takeRequest().target)
        server.enqueue(json(200, """{"updated_at":"renamed"}"""))
        assertEquals("renamed", api.renamePlaylist("p", "Neu", version))
        assertEquals("/api/playlists/p$query", server.takeRequest().target)
        server.enqueue(json(200, """{"updated_at":"added"}"""))
        assertEquals("added", api.addToPlaylist("p", listOf("t_a"), version))
        assertEquals("/api/playlists/p/tracks$query", server.takeRequest().target)
        server.enqueue(json(409, """{"code":"PLAYLIST_CHANGED","detail":"Bitte neu laden."}"""))
        try {
            api.movePlaylistTrack("p", 1, 0, version)
            fail("Veraltete Version angenommen")
        } catch (e: ApiException) {
            assertEquals("PLAYLIST_CHANGED", e.code)
        }
        assertEquals("/api/playlists/p/move$query", server.takeRequest().target)
    }

    @Test fun playlistWritesSendServerFieldNames() = runTest {
        token = "t"
        server.enqueue(json(200, """{"id":"p_1","name":"Neu","track_count":1}"""))
        assertEquals("p_1", api.createPlaylist("Neu", listOf("t_a")).id)
        server.takeRequest().let {
            assertEquals("/api/playlists", it.target)
            assertTrue(it.body!!.utf8().contains("\"track_ids\":[\"t_a\"]"))
        }
        server.enqueue(json(200, """{"ok":true}"""))
        api.movePlaylistTrack("p_1", 2, 0)
        server.takeRequest().let {
            assertEquals("/api/playlists/p_1/move", it.target)
            assertEquals("""{"from_position":2,"to_position":0}""", it.body!!.utf8())
        }
        server.enqueue(json(200, """{"ok":true}"""))
        api.removeFromPlaylist("p_1", 3)
        server.takeRequest().let { assertEquals("DELETE", it.method); assertEquals("/api/playlists/p_1/tracks/3", it.target) }
        server.enqueue(json(200, """{"ok":true}"""))
        api.renamePlaylist("p_1", "Anders")
        server.takeRequest().let { assertEquals("PATCH", it.method); assertEquals("""{"name":"Anders"}""", it.body!!.utf8()) }
    }

    @Test fun modeSendsOnlyGivenFieldsAndDecodesState() = runTest {
        token = "t"
        server.enqueue(json(200, """{"available":false,"reason":"aus","state":"stopped","track":null,"position_ms":0,"duration_ms":0,"volume":70,"queue":[],"index":0,"shuffle":true,"repeat":"all","updated_at":"2026-12-10T00:51:03+00:00"}"""))
        val st = api.serverMode(shuffle = true)
        assertTrue(st.shuffle)
        assertEquals("all", st.repeat)
        assertEquals("""{"shuffle":true}""", server.takeRequest().body!!.utf8())
    }

    /** Gültige Titel-ID: "t_" und 64 Hexzeichen. */
    private fun id(n: Int) = "t_" + n.toString(16).padStart(64, '0')
    private val a = id(10)
    private val b = id(11)
    private val gone = id(12)
    private val broken = id(13)

    private fun items(vararg ids: String) = ids.joinToString(",", """{"items":[""", "]}") { """{"id":"$it","title":"T$it"}""" }

    @Test fun lookupUsesOneRequestAndKeepsOrderAndDuplicates() = runTest {
        token = "t"
        server.enqueue(json(200, items(b, a)))
        val found = api.lookupTracks(listOf(b, a, b, "../x", "", "t_kurz", gone))
        assertEquals(listOf(b, a, b), found.inOrder(listOf(b, a, gone, b)).map { it.id })
        assertEquals(setOf(a, b, gone), found.checked)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/tracks/resolve", req.target)
        assertEquals("Bearer t", req.headers["Authorization"])
        assertEquals("""{"track_ids":["$b","$a","$gone"]}""", req.body!!.utf8())
        assertEquals(1, server.requestCount)
    }

    @Test fun lookupSplitsLargeListsAndSkipsEmptyOnes() = runTest {
        assertTrue(api.lookupTracks(listOf("", "a/b")).checked.isEmpty())
        assertEquals(0, server.requestCount)
        repeat(3) { server.enqueue(json(200, items())) }
        assertEquals(1001, api.lookupTracks((1..1001).map { id(it) }).checked.size)
        assertEquals(listOf(500, 500, 1), List(3) { server.takeRequest().body!!.utf8().split(",").size })
    }

    @Test fun oldServerIsAskedTitleByTitle() = runTest {
        for (status in listOf(404, 405)) {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = when (request.target) {
                    "/api/tracks/$a" -> json(200, """{"id":"$a","title":"Da"}""")
                    "/api/tracks/$gone" -> json(404, """{"detail":"Titel nicht gefunden","code":"NOT_FOUND"}""")
                    "/api/tracks/$broken" -> json(500, "{}")
                    else -> json(status, "{}")
                }
            }
            val found = api.lookupTracks(listOf(a, gone, broken))
            assertEquals(setOf(a), found.tracks.keys)
            // Ein Serverfehler ist keine Auskunft
            assertEquals(setOf(a, gone), found.checked)
        }
    }

    @Test fun oldServerIsNotFloodedWithSingleRequests() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) =
                if (request.method == "POST") json(405, "{}") else json(404, """{"code":"NOT_FOUND"}""")
        }
        assertEquals(300, api.lookupTracks((1..700).map { id(it) }).checked.size)
        assertEquals(301, server.requestCount)
    }

    @Test fun lookupFailsLoudlyInsteadOfReportingMissingTitles() = runTest {
        for (status in listOf(401, 500, 503)) {
            server.enqueue(json(status, "{}"))
            try { api.lookupTracks(listOf(a)); fail("erwartet ApiException") } catch (e: ApiException) {
                assertEquals(status, e.status)
            }
        }
        server.close()
        try { api.lookupTracks(listOf(a)); fail("erwartet ApiException") } catch (e: ApiException) { assertTrue(e.isNetwork) }
    }

    @Test fun cancelledRequestReturnsAtOnce() = runBlocking {
        server.enqueue(json(200, "{}").newBuilder().headersDelay(4, TimeUnit.SECONDS).build())
        val started = System.nanoTime()
        val job = launch(Dispatchers.Default) { api.search("abc") }
        server.takeRequest(5, TimeUnit.SECONDS)
        job.cancelAndJoin()
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 3_000)
    }

    // --- Bibliothek neu einlesen ---

    private fun status(scanning: Boolean) =
        json(200, """{"total_tracks":5,"music_dir_readable":true,"scanning":$scanning,"changed_at":"2026-12-23T10:00:00Z"}""")

    @Test fun rescanReportsWhatChanged() = runTest {
        server.enqueue(json(200, """{"added":3,"updated":1,"removed":2}"""))
        assertEquals("Bibliothek aktualisiert: 3 neu, 1 geändert, 2 entfernt.", api.rescan()!!.summary())
        server.enqueue(json(200, """{"added":0,"updated":0,"removed":0}"""))
        assertEquals("Keine Änderungen in der Bibliothek.", api.rescan()!!.summary())
    }

    // runBlocking: runTest wuerde die Wartezeit ueberspringen, waehrend die Anfrage noch laeuft
    @Test fun longRescanWaitsForTheServerInsteadOfFailing(): Unit = runBlocking {
        for (first in listOf(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build(), json(504, "<html>"))) {
            val before = server.requestCount
            server.enqueue(first)
            server.enqueue(status(true)); server.enqueue(status(true)); server.enqueue(status(false))
            assertNull(api.rescan(pollMs = 1))
            assertEquals(4, server.requestCount - before)
        }
        server.enqueue(status(false))
        assertEquals("2026-12-23T10:00:00Z", api.libraryStatus().changedAt)
    }

    @Test fun endlessRescanIsNotReportedAsFinished(): Unit = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = if (request.method == "POST") json(504, "") else status(true)
        }
        try { api.rescan(pollMs = 5, maxWaitMs = 100); fail("erwartet ApiException") } catch (e: ApiException) {
            assertEquals("SCAN_RUNNING", e.code)
        }
    }

    @Test fun refusedRescanIsReported(): Unit = runBlocking {
        for (code in listOf(403, 500)) {
            server.enqueue(json(code, "{}"))
            try { api.rescan(); fail("erwartet ApiException") } catch (e: ApiException) { assertEquals(code, e.status) }
        }
    }

    // ---------- Server 2.0 ----------

    @Test fun roleComesFromServerAndMissingRoleMeansFullAccount() = runTest {
        server.enqueue(json(200, """{"username":"kind","role":"listener"}"""))
        server.enqueue(json(200, """{"username":"marcel","role":"admin"}"""))
        server.enqueue(json(200, """{"username":"marcel"}"""))
        assertTrue(api.me()!!.isListener)
        assertFalse(api.me()!!.isListener)
        assertFalse(api.me()!!.isListener)
    }

    @Test fun roleIsCheckedWithTheNewTokenBeforeTheSessionIsStored() = runTest {
        token = "alt"
        server.enqueue(json(200, """{"username":"kind","role":"listener"}"""))
        api.me(server.url("/").toString().trimEnd('/'), token = "neu")
        val req = server.takeRequest()
        assertEquals("/api/auth/me", req.target)
        assertEquals(listOf("Bearer neu"), req.headers.values("Authorization"))
    }

    @Test fun olderServersWithoutNewCallsAreNotAnError() = runTest {
        for (code in listOf(404, 405)) {
            repeat(7) { server.enqueue(json(code, """{"detail":"Not Found"}""")) }
            assertNull(api.me())
            assertNull(api.home())
            assertNull(api.stats("2026"))
            assertNull(api.mix(MixMode.RANDOM))
            assertNull(api.handoff())
            assertFalse(api.addHistory("t_1"))
            assertFalse(api.saveHandoff(HandoffState(listOf("t_1"))))
        }
    }

    @Test fun otherFailuresOfNewCallsStayVisible() = runTest {
        server.enqueue(json(401, """{"detail":"x","code":"UNAUTHORIZED"}"""))
        try { api.home(); fail("erwartet ApiException") } catch (e: ApiException) { assertTrue(e.isUnauthorized) }
        server.enqueue(json(200, "<html>Anmeldeseite</html>"))
        try { api.home(); fail("erwartet ApiException") } catch (e: ApiException) { assertTrue(e.isNetwork) }
    }

    @Test fun homeAndStatsAreRead() = runTest {
        val t = """{"id":"t_1","title":"Eins"}"""
        server.enqueue(json(200, """{"recent":[$t],"newest":[],"favorites":[$t],"albums":[{"id":"a_1","title":"A"}]}"""))
        server.enqueue(json(200, """{"period":"2026-12","plays":7,"tracks":3,"minutes":21,"top":[$t]}"""))
        val home = api.home()!!
        assertEquals(listOf("Eins"), home.recent.map { it.title })
        assertEquals(1, home.albums.size)
        val stats = api.stats("2026-12")!!
        assertEquals(listOf(7, 3, 21), listOf(stats.plays, stats.tracks, stats.minutes))
        server.takeRequest()
        assertEquals("/api/stats?period=2026-12", server.takeRequest().target)
    }

    @Test fun mixFiltersAreOptionalAndEncoded() = runTest {
        repeat(2) { server.enqueue(json(200, """{"items":[]}""")) }
        api.mix(MixMode.FREQUENT, genre = " ")
        api.mix(MixMode.RANDOM, 2020, "R&B Soul")
        assertEquals("/api/mix?mode=frequent", server.takeRequest().target)
        assertEquals("/api/mix?mode=random&year=2020&genre=R%26B+Soul", server.takeRequest().target)
    }

    @Test fun historyNamesTheTrack() = runTest {
        server.enqueue(json(200, """{"ok":true}"""))
        assertTrue(api.addHistory("t_1"))
        val req = server.takeRequest()
        assertEquals("POST /api/history", "${req.method} ${req.target}")
        assertEquals("""{"track_id":"t_1"}""", req.body!!.utf8())
    }

    @Test fun deletedTrackIsNotMistakenForAnOldServer() = runTest {
        server.enqueue(json(404, """{"detail":"Not Found","code":"HTTP_ERROR"}"""))
        assertFalse(api.addHistory("t_1"))
        server.enqueue(json(404, """{"detail":"Titel nicht gefunden","code":"NOT_FOUND"}"""))
        assertThrows(ApiException::class.java) { kotlinx.coroutines.runBlocking { api.addHistory("t_1") } }
    }

    @Test fun handoffKeepsDuplicatesAndOmitsServerTime() = runTest {
        server.enqueue(json(200, """{"ok":true}"""))
        server.enqueue(json(200, """{"state":null}"""))
        server.enqueue(json(200, """{"state":{"track_ids":["a","a"],"index":1,"position_ms":5,"device":"Pixel","updated_at":"2026-12-26T10:00:00Z"}}"""))
        assertTrue(api.saveHandoff(HandoffState(listOf("a", "a"), 1, 5, "Pixel", updatedAt = "alt")))
        val req = server.takeRequest()
        assertEquals("PUT /api/handoff", "${req.method} ${req.target}")
        assertEquals("""{"track_ids":["a","a"],"index":1,"position_ms":5,"device":"Pixel"}""", req.body!!.utf8())
        assertNull(api.handoff())
        assertEquals(HandoffState(listOf("a", "a"), 1, 5, "Pixel", "2026-12-26T10:00:00Z"), api.handoff())
    }
}
