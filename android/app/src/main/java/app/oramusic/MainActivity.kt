package app.oramusic

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import app.oramusic.ui.LoginScreen
import app.oramusic.ui.MainScreen
import app.oramusic.ui.MainViewModel
import app.oramusic.ui.OraTheme
import app.oramusic.ui.PlatformActions
import app.oramusic.ui.Tab

class MainActivity : ComponentActivity(), PlatformActions {
    private val vm: MainViewModel by viewModels()
    private val tab = mutableStateOf(Tab.LIBRARY)
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        setContent {
            OraTheme {
                val session by vm.session.collectAsState()
                androidx.compose.material3.Surface {
                    if (session == null) LoginScreen(vm)
                    else MainScreen(vm, tab.value, { tab.value = it }, this)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Ruecksprung nach der Spotify-Anmeldung: ora-music://spotify */
    private fun handleIntent(i: Intent?) {
        val data = i?.data ?: return
        if (data.scheme == "ora-music" && data.host == "spotify") {
            tab.value = Tab.SPOTIFY
            vm.refreshSpotify()
        }
    }

    override fun onStart() { super.onStart(); vm.setForeground(true) }
    override fun onStop() { vm.setForeground(false); super.onStop() }

    override fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: ActivityNotFoundException) { }
    }

    override val spotifyInstalled: Boolean
        get() = packageManager.getLaunchIntentForPackage(SPOTIFY_PKG) != null

    /** Gekennzeichneter Wechsel zur offiziellen Spotify-App (oder in den Play Store). */
    override fun openSpotifyApp() {
        val launch = packageManager.getLaunchIntentForPackage(SPOTIFY_PKG)
        if (launch != null) { startActivity(launch); return }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SPOTIFY_PKG")))
        } catch (_: ActivityNotFoundException) {
            openUrl("https://play.google.com/store/apps/details?id=$SPOTIFY_PKG")
        }
    }

    companion object { const val SPOTIFY_PKG = "com.spotify.music" }
}
