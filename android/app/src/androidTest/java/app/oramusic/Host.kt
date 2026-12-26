package app.oramusic

import android.Manifest
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry

/** Gerät: Die Systemfrage nach Benachrichtigungen läge sonst über der App. */
fun prepareHost(app: OraApp) {
    if (Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation()
        .uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
}
