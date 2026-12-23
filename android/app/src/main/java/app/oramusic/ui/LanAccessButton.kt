package app.oramusic.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Nur auf Wunsch anfordern. Offline-Wiedergabe und öffentliche Server brauchen kein LAN. */
@Composable
internal fun LanAccessButton(onGranted: () -> Unit = {}) {
    if (Build.VERSION.SDK_INT < 37) return
    val context = LocalContext.current
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    fun allowed() = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var denied by remember { mutableStateOf(false) }
    fun update(value: Boolean) {
        val changed = value && !granted
        granted = value
        if (changed) onGranted()
    }
    LifecycleResumeEffect(context) {
        update(allowed())
        onPauseOrDispose { }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        denied = !ok
        update(ok)
    }
    if (!granted) {
        TextButton(onClick = {
            if (denied) {
                val settings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                try {
                    context.startActivity(settings)
                } catch (_: ActivityNotFoundException) {
                    request.launch(permission)
                } catch (_: SecurityException) {
                    request.launch(permission)
                }
            } else {
                request.launch(permission)
            }
        }) {
            Text(if (denied) "App-Berechtigungen für Heimnetz öffnen" else "Zugriff auf Server im Heimnetz erlauben")
        }
    }
}
