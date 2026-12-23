package app.oramusic.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.oramusic.data.Target

/**
 * Markierungen in Titellisten (Herz, Download, aktueller Titel). Einmal gesammelt statt in jeder Zeile;
 * die Zeilen lesen nur ihren eigenen Wert und zeichnen sich nur neu, wenn der sich aendert.
 */
class TrackMarks(val favorites: State<Set<String>>, val downloaded: State<Set<String>>, val current: State<String?>)

val LocalTrackMarks = staticCompositionLocalOf<TrackMarks> { error("TrackMarks fehlen") }

@Composable
fun rememberTrackMarks(vm: MainViewModel): TrackMarks {
    val favorites = vm.favoriteIds.collectAsState()
    val downloaded = vm.downloaded.collectAsState()
    val target = vm.target.collectAsState()
    val local = vm.local.collectAsState()
    val server = vm.server.collectAsState()
    return remember(vm) {
        TrackMarks(favorites, downloaded, derivedStateOf {
            (if (target.value == Target.SERVER) server.value else local.value).trackId
        })
    }
}

/** Leerer Zustand oder Fehler mitten auf der Seite, auf Wunsch mit dem naechsten Schritt als Knopf. */
@Composable
fun CenterMessage(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, textAlign = TextAlign.Center)
        if (action != null) OutlinedButton(onAction) { Text(action) }
    }
}

@Composable
fun CenterLoading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/** Schalter mit Beschriftung: die ganze Zeile ist antippbar und wird als ein Schalter vorgelesen. */
@Composable
fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, null)
    }
}
