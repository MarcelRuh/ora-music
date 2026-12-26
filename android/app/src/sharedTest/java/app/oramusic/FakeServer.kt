package app.oramusic

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer

/** ORA-Server im Kleinen für Oberflächen- und Gerätetests. [modern] = false antwortet wie 1.5.0. */
class FakeServer(private val role: String = "listener", private val modern: Boolean = true) : AutoCloseable {
    private val http = MockWebServer()
    /** Alle Aufrufe als "GET /api/home". */
    val calls = CopyOnWriteArrayList<String>()
    val url: String get() = http.url("/").toString().trimEnd('/')

    init {
        http.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.target.substringBefore('?')
                calls += "${request.method} ${request.target}"
                return answer(path)
            }
        }
        http.start()
    }

    override fun close() = http.close()

    private fun answer(path: String): MockResponse = when (path) {
        "/api/info" -> json("""{"name":"Test","version":"2.0.0","server_speaker":{"available":true}}""")
        "/api/auth/login" -> json("""{"token":"test-token","username":"mia"}""")
        "/api/auth/logout" -> json("""{"ok":true}""")
        "/api/albums" -> json("""{"items":[{"id":"a_1","title":"Erstes Album","track_count":2}]}""")
        "/api/favorites", "/api/playlists" -> json("""{"items":[]}""")
        "/api/library/status" -> json("""{"total_tracks":2,"music_dir_readable":true,"scanning":false}""")
        "/api/folders" -> json("""{"path":"","name":"Musik","folders":[],"tracks":[$ONE]}""")
        "/api/player" -> json("""{"available":true,"state":"playing","track":$ONE,"position_ms":0,"queue":["$ID1"],"index":0}""")
        "/api/tracks/$ID1/stream", "/api/tracks/$ID2/stream" -> MockResponse.Builder().code(200)
            .addHeader("Content-Type", "audio/wav").body(Buffer().write(silence(seconds = 4))).build()
        else -> if (modern) newer(path) else gone()
    }

    private fun newer(path: String): MockResponse = when (path) {
        "/api/auth/me" -> json("""{"username":"mia","role":"$role"}""")
        "/api/home" -> json("""{"recent":[$ONE],"newest":[$TWO],"favorites":[],"albums":[{"id":"a_1","title":"Erstes Album"}]}""")
        "/api/stats" -> json("""{"period":"2026-12","plays":7,"tracks":3,"minutes":200,"top":[$TWO]}""")
        "/api/mix" -> json("""{"items":[$ONE,$TWO]}""")
        "/api/history" -> json("""{"ok":true}""")
        "/api/handoff" -> json("""{"state":null}""")
        else -> gone()
    }

    private fun gone() = json("""{"detail":"Not Found","code":"HTTP_ERROR"}""", 404)
    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    companion object {
        val ID1 = "t_" + "a1".repeat(32)
        val ID2 = "t_" + "a2".repeat(32)
        private val ONE = """{"id":"$ID1","title":"Erster Titel","artist":"Band","duration_ms":4000,"format":"wav"}"""
        private val TWO = """{"id":"$ID2","title":"Zweiter Titel","artist":"Band","duration_ms":4000,"format":"wav"}"""

        private fun silence(seconds: Int): ByteArray {
            val rate = 8_000
            val size = rate * 2 * seconds
            return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
                putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                put("data".toByteArray()).putInt(size)
            }.array()
        }
    }
}
