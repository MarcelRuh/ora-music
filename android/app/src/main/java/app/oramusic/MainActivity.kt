package app.oramusic

import android.Manifest
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import app.oramusic.ui.LoginScreen
import app.oramusic.ui.MainScreen
import app.oramusic.ui.MainViewModel
import app.oramusic.ui.OraTheme
import app.oramusic.ui.Tab

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Nur beim ersten Oeffnen fragen, nicht nach jedem Drehen des Bildschirms
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        // Nicht erneut suchen, wenn die App nur gedreht oder aus der App-Uebersicht geholt wurde
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handleSearch(intent)

        setContent {
            OraTheme {
                val session by vm.session.collectAsState()
                // Ueberlebt Drehen, Wechsel hell/dunkel und das Beenden im Hintergrund
                var tab by rememberSaveable { mutableStateOf(Tab.FOLDERS) }
                androidx.compose.material3.Surface {
                    if (session == null) LoginScreen(vm)
                    else MainScreen(vm, tab, { tab = it })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSearch(intent)
    }

    /** Sprachbefehl "Spiel ..." – es werden nur Suchbegriffe uebernommen, keine Adressen oder IDs. */
    private fun handleSearch(intent: Intent) {
        if (intent.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        // Fremde Apps koennen beliebige Extras schicken: unlesbare wie "ohne Suchbegriff" behandeln
        fun text(key: String): String? = runCatching { intent.getStringExtra(key) }.getOrNull()?.take(200)
        vm.playFromSearch(
            query = text(SearchManager.QUERY).orEmpty(),
            title = text(MediaStore.EXTRA_MEDIA_TITLE),
            album = text(MediaStore.EXTRA_MEDIA_ALBUM),
            artist = text(MediaStore.EXTRA_MEDIA_ARTIST),
        )
    }

    override fun onStart() { super.onStart(); vm.setForeground(true) }
    override fun onStop() { vm.setForeground(false); super.onStop() }
}
