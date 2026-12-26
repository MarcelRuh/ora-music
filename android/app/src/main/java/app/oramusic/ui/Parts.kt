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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Markierungen in Titellisten (Herz, Download, aktueller Titel). Einmal gesammelt statt in jeder Zeile;
 * die Zeilen lesen nur ihren eigenen Wert und zeichnen sich nur neu, wenn der sich aendert.
 */
class TrackMarks(
    val favorites: State<Set<String>>,
    val downloaded: State<Set<String>>,
    val current: State<String?>,
    val playState: State<PlayState>,
    /** Die Warteschlange lässt sich nur auf diesem Gerät ergänzen. */
    val queueable: State<Boolean>,
)

val LocalTrackMarks = staticCompositionLocalOf<TrackMarks> { error("TrackMarks fehlen") }

@Composable
fun rememberTrackMarks(vm: MainViewModel): TrackMarks {
    val favorites = vm.favoriteIds.collectAsState()
    val downloaded = vm.downloaded.collectAsState()
    val target = vm.target.collectAsState()
    val local = vm.local.collectAsState()
    val server = vm.server.collectAsState()
    return remember(vm) {
        fun now() = if (target.value == Target.SERVER) server.value else local.value
        TrackMarks(favorites, downloaded, derivedStateOf { now().trackId }, derivedStateOf { now().playState() },
            derivedStateOf { target.value == Target.DEVICE })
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
        Text(
            text, Modifier.widthIn(max = 420.dp).semantics { liveRegion = LiveRegionMode.Polite },
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (action != null) OutlinedButton(onAction) { Text(action) }
    }
}

@Composable
fun CenterLoading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.semantics { contentDescription = "Lädt" })
    }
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

/** Symbol und Text einer Taste mit einheitlichem Abstand. */
@Composable
fun ButtonLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(20.dp))
    Text(text, Modifier.padding(start = 8.dp))
}

/**
 * Kopf einer Sammlung (Album, Playlist, Favoriten): Cover, Titel, Angaben, Tasten.
 * [large] stellt das Cover in den Mittelpunkt; auf breiten Bildschirmen steht es neben dem Text.
 * Tasten brechen um, statt bei grosser Schrift abgeschnitten zu werden.
 */
@Composable
fun CollectionHeader(
    title: String,
    subtitle: String,
    large: Boolean = false,
    art: @Composable (Modifier) -> Unit,
    actions: @Composable () -> Unit,
) {
    val wide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 600.dp
    if (large && !wide) Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        art(Modifier.widthIn(max = 280.dp).fillMaxWidth(0.68f).aspectRatio(1f))
        Spacer(Modifier.height(16.dp))
        HeaderText(title, subtitle, Alignment.CenterHorizontally)
        Spacer(Modifier.height(12.dp))
        HeaderActions(Alignment.CenterHorizontally, actions)
    } else Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            art(Modifier.size(if (large) 200.dp else 96.dp))
            Column(Modifier.weight(1f).padding(start = 16.dp)) { HeaderText(title, subtitle, Alignment.Start) }
        }
        Spacer(Modifier.height(12.dp))
        HeaderActions(Alignment.Start, actions)
    }
}

@Composable
private fun HeaderText(title: String, subtitle: String, align: Alignment.Horizontal) {
    val textAlign = if (align == Alignment.Start) TextAlign.Start else TextAlign.Center
    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = textAlign)
    if (subtitle.isNotEmpty()) Text(
        subtitle, Modifier.padding(top = 4.dp), textAlign = textAlign,
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun HeaderActions(align: Alignment.Horizontal, actions: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, align),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) { actions() }
}

private val RESTING_BARS = floatArrayOf(0.45f, 0.8f, 0.6f)

/** Drei Balken: bewegt = laeuft, still = pausiert. Nur das Zeichnen liest die Bewegung (keine Neuzusammensetzung). */
@Composable
fun EqualizerBars(playing: Boolean, color: Color, modifier: Modifier) {
    val phase = if (playing) rememberInfiniteTransition(label = "Balken").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "Balken",
    ) else null
    Canvas(modifier) {
        val p = phase?.value
        val bar = size.width / 5
        repeat(3) { i ->
            val part = if (p == null) RESTING_BARS[i] else 0.3f + 0.7f * abs(sin(PI.toFloat() * (p + i * 0.37f)))
            val h = size.height * part
            drawRoundRect(color, Offset(bar * 2 * i, size.height - h), Size(bar, h), CornerRadius(bar / 2))
        }
    }
}
