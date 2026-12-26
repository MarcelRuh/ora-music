package app.oramusic

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import app.oramusic.data.ApiClient
import app.oramusic.data.SessionStore
import app.oramusic.offline.OfflineStore
import app.oramusic.playback.PlaybackPrefs
import app.oramusic.playback.SleepTimer
import app.oramusic.update.AppUpdater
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

    /** Offline-Speicher (Downloads gemerkter Listen), eine Instanz pro Prozess. */
    lateinit var offline: OfflineStore
        private set

    /** Wiedergabe-Einstellungen (Lautstaerke angleichen, Datensparmodus). */
    lateinit var playbackPrefs: PlaybackPrefs
        private set

    /** Sleep-Timer für die Wiedergabe auf diesem Gerät: Die App stellt ihn, der Player-Dienst führt ihn aus. */
    val sleep = SleepTimer(SystemClock::elapsedRealtime)

    /** Letzte Warteschlange und noch nicht gemeldete Titel (nur IDs, keine Zugangsdaten). Gehört genau einem Konto. */
    val resumePrefs by lazy { getSharedPreferences("ora_resume", Context.MODE_PRIVATE) }

    /** Beim Abmelden und beim Wechsel des Kontos: nichts Gehörtes an das nächste Konto weitergeben. */
    fun forgetListening() {
        sleep.cancel()
        resumePrefs.edit { clear() }
    }

    /** App-Updates ueber den eigenen Server (nur Release-Build). */
    lateinit var updater: AppUpdater
        private set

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
                    chain.proceed(req.newBuilder().header("Authorization", "Bearer ${s.token}").build())
                } else {
                    chain.proceed(req)
                }
            }
            .build()
        offline = OfflineStore(this)
        playbackPrefs = PlaybackPrefs(this)
        updater = AppUpdater(this)
    }
}
