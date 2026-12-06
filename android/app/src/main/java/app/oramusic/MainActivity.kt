package app.oramusic

import android.Manifest
import android.content.pm.PackageManager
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
import app.oramusic.ui.Tab

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val tab = mutableStateOf(Tab.FOLDERS)
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        setContent {
            OraTheme {
                val session by vm.session.collectAsState()
                androidx.compose.material3.Surface {
                    if (session == null) LoginScreen(vm)
                    else MainScreen(vm, tab.value, { tab.value = it })
                }
            }
        }
    }

    override fun onStart() { super.onStart(); vm.setForeground(true) }
    override fun onStop() { vm.setForeground(false); super.onStop() }
}
