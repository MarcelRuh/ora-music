package app.oramusic.offline

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import app.oramusic.MainActivity
import app.oramusic.OraApp
import app.oramusic.R

/** Vordergrund-Dienst, der die Offline-Downloads laufen laesst (auch wenn die App geschlossen ist). */
@androidx.annotation.OptIn(UnstableApi::class)
class OfflineDownloadService : DownloadService(
    NOTIFICATION_ID,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    CHANNEL_ID,
    R.string.offline_channel,
    0,
) {
    override fun getDownloadManager(): DownloadManager = (application as OraApp).offline.manager

    // Kein JobScheduler: wartende Downloads starten, sobald die App wieder laeuft bzw. WLAN da ist.
    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return DownloadNotificationHelper(this, CHANNEL_ID).buildProgressNotification(
            this,
            android.R.drawable.stat_sys_download,
            open,
            null,
            downloads,
            notMetRequirements,
        )
    }

    // Android 15+: dataSync-Dienste duerfen hoechstens 6 Stunden laufen.
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    companion object {
        private const val NOTIFICATION_ID = 7201
        private const val CHANNEL_ID = "ora_downloads"
    }
}
