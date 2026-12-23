package app.oramusic.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import app.oramusic.OraApp

/** Nimmt die Rueckmeldungen des PackageInstallers fuer App-Updates entgegen. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updater = (context.applicationContext as OraApp).updater
        if (updater.isOutdated(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, AppUpdater.NO_SESSION))) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Android zeigt die Bestaetigung "Diese App aktualisieren?" an.
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm == null) {
                    updater.onInstallResult(false, "Installation konnte nicht gestartet werden.")
                    return
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                updater.onConfirmationRequested()
                runCatching { context.startActivity(confirm) }
                    .onFailure { updater.onInstallResult(false, "Installation konnte nicht gestartet werden.") }
            }
            PackageInstaller.STATUS_SUCCESS -> updater.onInstallResult(true, null)
            PackageInstaller.STATUS_FAILURE_ABORTED -> updater.onInstallResult(false, null)
            PackageInstaller.STATUS_FAILURE_STORAGE -> updater.onInstallResult(false, "Zu wenig Speicherplatz auf dem Handy.")
            PackageInstaller.STATUS_FAILURE_BLOCKED -> updater.onInstallResult(false, "Das Handy hat die Installation blockiert.")
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                updater.onInstallResult(false, "Die neue Version passt nicht zur installierten App (andere Signatur oder älter).")
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> updater.onInstallResult(false, "Die neue Version läuft auf diesem Handy nicht.")
            else -> updater.onInstallResult(
                false,
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.takeIf { it.isNotBlank() } ?: "Installation fehlgeschlagen.",
            )
        }
    }
}
