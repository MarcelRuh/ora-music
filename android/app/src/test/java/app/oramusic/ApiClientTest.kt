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

    @Test fun spotifyDisconnectDoesNotLogOut() {
        val e = ApiException(409, "SPOTIFY_NOT_CONNECTED", "x")
        assertFalse(e.isUnauthorized)
        assertTrue(e.isSpotifyDisconnected)
        // auch ein aelterer Server mit 401 darf die ora-Sitzung nicht beenden
        assertFalse(ApiException(401, "SPOTIFY_NOT_CONNECTED", "x").isUnauthorized)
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
}
