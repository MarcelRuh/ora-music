package app.oramusic.ui

import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.oramusic.OraApp

/**
 * Spotify-Tab: der echte Webplayer von open.spotify.com direkt in der App.
 * Anmeldung, Suche, Neuerscheinungen, Playlists – alles wie im Browser, ohne Spotify-App.
 */
@Composable
fun SpotifyScreen() {
    val ctx = LocalContext.current
    val spotify = (ctx.applicationContext as OraApp).spotify
    val state by spotify.state.collectAsState()

    BackHandler(enabled = state.canGoBack) { spotify.goBack() }

    Column(Modifier.fillMaxSize()) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { msg ->
            Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Text(
                    msg, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Box(Modifier.fillMaxSize()) {
            key(state.generation) {
                val view: WebView? = remember { spotify.obtain(ctx) }
                if (view == null) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            "Der Spotify-Webplayer braucht die Android System WebView (bzw. Chrome). " +
                                "Bitte im Play Store aktualisieren.",
                            textAlign = TextAlign.Center,
                        )
                        TextButton({ spotify.home() }) { Text("Erneut versuchen") }
                    }
                } else {
                    AndroidView(
                        factory = {
                            // Die WebView lebt laenger als dieser Tab – ggf. aus der alten Ansicht loesen.
                            (view.parent as? ViewGroup)?.removeView(view)
                            view
                        },
                        modifier = Modifier.fillMaxSize(),
                        onRelease = { (it.parent as? ViewGroup)?.removeView(it) },
                    )
                }
            }
        }
    }
}
