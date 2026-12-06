package app.oramusic.spotify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import app.oramusic.MainActivity
import app.oramusic.OraApp
import app.oramusic.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Haelt die App waehrend der Spotify-Wiedergabe im Webplayer im Vordergrund (sonst beendet
 * Android sie im Hintergrund) und zeigt eine Benachrichtigung mit Zurueck / Play-Pause / Weiter.
 */
class SpotifyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    private val spotify get() = (application as OraApp).spotify

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        // startForegroundService verlangt sofort startForeground.
        goForeground(build(spotify.state.value))
        if (watcher == null) {
            watcher = scope.launch {
                spotify.state
                    .map { Snap(it.playing, it.title, it.artist) }
                    .distinctUntilChanged()
                    .collect { s ->
                        if (s.playing) {
                            goForeground(build(spotify.state.value))
                        } else {
                            // Pausiert: Benachrichtigung bleibt (wegwischbar), Dienst darf ruhen.
                            ServiceCompat.stopForeground(this@SpotifyService, ServiceCompat.STOP_FOREGROUND_DETACH)
                            notifySafe(build(spotify.state.value))
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private data class Snap(val playing: Boolean, val title: String?, val artist: String?)

    private fun goForeground(n: Notification) {
        try {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
        } catch (e: Exception) {
            Log.w("OraSpotify", "Vordergrund-Dienst nicht moeglich", e)
            notifySafe(n)
        }
    }

    private fun notifySafe(n: Notification) {
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, n)
        } catch (_: SecurityException) {
            // Benachrichtigungen nicht erlaubt – Wiedergabe laeuft trotzdem.
        }
    }

    private fun build(s: SpotifyWeb.State): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .setAction(MainActivity.ACTION_OPEN_SPOTIFY)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_album)
            .setContentTitle(s.title ?: "Spotify")
            .setContentText(listOfNotNull(s.artist, "Spotify").joinToString(" · "))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(s.playing)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .addAction(0, "Zurück", action(SpotifyActionReceiver.PREVIOUS))
            .addAction(0, if (s.playing) "Pause" else "Abspielen", action(SpotifyActionReceiver.TOGGLE))
            .addAction(0, "Weiter", action(SpotifyActionReceiver.NEXT))
            .build()
    }

    private fun action(name: String): PendingIntent = PendingIntent.getBroadcast(
        this, name.hashCode(),
        Intent(this, SpotifyActionReceiver::class.java).setAction(name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Spotify-Wiedergabe", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        const val CHANNEL = "spotify"
        const val NOTIFICATION_ID = 4711
    }
}

/** Knoepfe der Benachrichtigung (nicht exportiert – nur die eigene App kann sie ausloesen). */
class SpotifyActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val spotify = (context.applicationContext as OraApp).spotify
        when (intent.action) {
            TOGGLE -> spotify.toggle()
            NEXT -> spotify.next()
            PREVIOUS -> spotify.previous()
        }
    }

    companion object {
        const val TOGGLE = "app.oramusic.spotify.TOGGLE"
        const val NEXT = "app.oramusic.spotify.NEXT"
        const val PREVIOUS = "app.oramusic.spotify.PREVIOUS"
    }
}
