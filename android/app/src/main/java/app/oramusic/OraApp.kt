package app.oramusic

import android.app.Application
import app.oramusic.data.ApiClient
import app.oramusic.data.SessionStore
import app.oramusic.spotify.SpotifyWebPlayer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/** Einfache Abhaengigkeiten fuer App, Player-Dienst und Android Auto (eine gemeinsame Instanz). */
class OraApp : Application() {
    lateinit var sessions: SessionStore
        private set
    lateinit var api: ApiClient
        private set

    /**
     * HTTP-Client fuer Streams und Cover: setzt das Bearer-Token nur fuer Anfragen an den
     * eigenen Server (gleicher Host und Port), nie fuer fremde Adressen.
     */
    lateinit var mediaHttp: OkHttpClient
        private set

    /** Eingebauter Spotify-Player (WebView + Web Playback SDK), erst bei Bedarf erzeugt. */
    val spotifyPlayer: SpotifyWebPlayer by lazy { SpotifyWebPlayer(this) }

    override fun onCreate() {
        super.onCreate()
        sessions = SessionStore(this)
        api = ApiClient(
            baseUrlProvider = { sessions.session.value?.serverUrl },
            tokenProvider = { sessions.session.value?.token },
        )
        mediaHttp = api.http.newBuilder()
            .addInterceptor { chain ->
                val req = chain.request()
                val s = sessions.session.value
                val base = s?.serverUrl?.toHttpUrlOrNull()
                val sameServer = base != null && base.host == req.url.host && base.port == req.url.port &&
                    base.scheme == req.url.scheme
                if (sameServer && req.header("Authorization") == null) {
                    chain.proceed(req.newBuilder().header("Authorization", "Bearer ${s!!.token}").build())
                } else {
                    chain.proceed(req)
                }
            }
            .build()
    }
}
