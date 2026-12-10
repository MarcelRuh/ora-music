package app.oramusic

import app.oramusic.data.ApiClient
import app.oramusic.data.ApiException
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @After fun tearDown() = server.shutdown()

    private fun json(code: Int, body: String) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Test fun loginSendsCredentialsWithoutBearer() = runTest {
        server.enqueue(json(200, """{"token":"abc","username":"marcel"}"""))
        val r = api.login(server.url("/").toString().trimEnd('/'), "marcel", "geheim", "Pixel")
        assertEquals("abc", r.token)
        val req = server.takeRequest()
        assertEquals("/api/auth/login", req.path)
        assertNull(req.getHeader("Authorization"))
        assertTrue(req.body.readUtf8().contains("\"device_name\":\"Pixel\""))
    }

    @Test fun authenticatedCallsUseBearer() = runTest {
        token = "tok123"
        server.enqueue(json(200, """{"items":[{"id":"a_1","title":"Album","track_count":2}]}"""))
        val albums = api.albums()
        assertEquals("Album", albums.single().title)
        assertEquals("Bearer tok123", server.takeRequest().getHeader("Authorization"))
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

    @Test fun searchDecodesArtistsAsList() = runTest {
        token = "t"
        server.enqueue(json(200, """{"albums":[],"tracks":[],"artists":[{"name":"Band","album_count":1,"track_count":3}]}"""))
        val r = api.search("band")
        assertEquals("Band", r.artists.single().name)
        assertEquals(3, r.artists.single().trackCount)
    }

    @Test fun networkErrorIsMarked() = runTest {
        server.shutdown()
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
        server.takeRequest().let { assertEquals("PUT", it.method); assertEquals("/api/favorites/t_1", it.path) }
        server.enqueue(json(200, """{"ok":true}"""))
        api.setFavorite("t_1", false)
        server.takeRequest().let { assertEquals("DELETE", it.method); assertEquals("/api/favorites/t_1", it.path) }
    }

    @Test fun playlistDetailKeepsPositions() = runTest {
        token = "t"
        server.enqueue(json(200, """{"playlist":{"id":"p_1","name":"Zweite","created_at":"2026-12-10T00:39:26+00:00","updated_at":"2026-12-10T00:39:32+00:00","track_count":2,"duration_ms":12068,"cover_url":null},"tracks":[{"position":0,"id":"t_b","title":"Song B3","favorite":false,"stream_url":"/s"},{"position":1,"id":"t_a","title":"Song A1","favorite":true,"stream_url":"/s"}]}"""))
        val d = api.playlist("p_1")
        assertEquals("Zweite", d.playlist.name)
        assertEquals(2, d.playlist.trackCount)
        assertEquals(listOf(0, 1), d.tracks.map { it.position })
        assertTrue(d.tracks[1].favorite)
    }

    @Test fun playlistWritesSendServerFieldNames() = runTest {
        token = "t"
        server.enqueue(json(200, """{"id":"p_1","name":"Neu","track_count":1}"""))
        assertEquals("p_1", api.createPlaylist("Neu", listOf("t_a")).id)
        server.takeRequest().let {
            assertEquals("/api/playlists", it.path)
            assertTrue(it.body.readUtf8().contains("\"track_ids\":[\"t_a\"]"))
        }
        server.enqueue(json(200, """{"ok":true}"""))
        api.movePlaylistTrack("p_1", 2, 0)
        server.takeRequest().let {
            assertEquals("/api/playlists/p_1/move", it.path)
            assertEquals("""{"from_position":2,"to_position":0}""", it.body.readUtf8())
        }
        server.enqueue(json(200, """{"ok":true}"""))
        api.removeFromPlaylist("p_1", 3)
        server.takeRequest().let { assertEquals("DELETE", it.method); assertEquals("/api/playlists/p_1/tracks/3", it.path) }
        server.enqueue(json(200, """{"ok":true}"""))
        api.renamePlaylist("p_1", "Anders")
        server.takeRequest().let { assertEquals("PATCH", it.method); assertEquals("""{"name":"Anders"}""", it.body.readUtf8()) }
    }

    @Test fun modeSendsOnlyGivenFieldsAndDecodesState() = runTest {
        token = "t"
        server.enqueue(json(200, """{"available":false,"reason":"aus","state":"stopped","track":null,"position_ms":0,"duration_ms":0,"volume":70,"queue":[],"index":0,"shuffle":true,"repeat":"all","updated_at":"2026-12-10T00:51:03+00:00"}"""))
        val st = api.serverMode(shuffle = true)
        assertTrue(st.shuffle)
        assertEquals("all", st.repeat)
        assertEquals("""{"shuffle":true}""", server.takeRequest().body.readUtf8())
    }
}
