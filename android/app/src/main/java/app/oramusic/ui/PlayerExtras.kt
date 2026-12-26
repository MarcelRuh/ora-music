package app.oramusic.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oramusic.data.Target
import app.oramusic.playback.Sleep
import app.oramusic.playback.SleepTimer
import kotlinx.coroutines.delay

/** Vollbild-Player über allem anderen. Steigt aus dem Mini-Player auf und lässt sich nach unten wieder wegziehen. */
@Composable
fun PlayerOverlay(vm: MainViewModel, sheet: PlayerSheet, snackbar: @Composable () -> Unit) {
    val np = rememberNowPlaying(vm)
    val tint = rememberCoverTint(vm, np.coverUrl)
    val colors = MaterialTheme.colorScheme
    BackHandler(sheet.open) { sheet.show(false) }
    Box(
        Modifier.fillMaxSize().semantics { paneTitle = "Player" }
            .draggable(rememberDraggableState { sheet.drag(it) }, Orientation.Vertical, onDragStopped = { sheet.release(it) })
            .nestedScroll(sheet)
            .pointerInput(Unit) { detectTapGestures { } } // Tippen darf nicht auf die Liste darunter durchschlagen
            .graphicsLayer {
                val closed = 1f - sheet.progress
                translationY = closed * (sheet.travel.takeIf { it > 0f } ?: size.height)
                alpha = (sheet.progress * 6f).coerceIn(0f, 1f)
                val corner = 24.dp * closed.coerceIn(0f, 1f)
                shape = RoundedCornerShape(topStart = corner, topEnd = corner)
                clip = closed > 0f
            }
            .drawBehind { drawRect(Brush.verticalGradient(listOf(colors.background, tint.value, colors.background))) },
    ) {
        CompositionLocalProvider(LocalContentColor provides colors.onBackground) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                PlayerHeader(vm) { sheet.show(false) }
                PlayerScreen(vm, Modifier.weight(1f))
            }
            Box(Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing)) { snackbar() }
        }
    }
}

@Composable
private fun PlayerHeader(vm: MainViewModel, onClose: () -> Unit) {
    val target by vm.target.collectAsState()
    val sleep by vm.sleep.collectAsState()
    var queue by rememberSaveable { mutableStateOf(false) }
    var timer by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClose) { Icon(Icons.Filled.KeyboardArrowDown, "Player schließen") }
        Spacer(Modifier.weight(1f))
        if (target == Target.DEVICE) {
            if (sleep != null) TextButton({ timer = true }) { SleepLabel(vm) }
            else IconButton({ timer = true }) { Icon(Icons.Filled.Bedtime, "Sleep-Timer") }
            IconButton({ queue = true }) { Icon(Icons.AutoMirrored.Filled.QueueMusic, "Warteschlange") }
        }
        TargetMenu(vm)
    }
    if (queue && target == Target.DEVICE) QueueSheet(vm) { queue = false }
    if (timer) SleepDialog(vm) { timer = false }
}

@Composable
private fun SleepLabel(vm: MainViewModel) {
    val sleep by vm.sleep.collectAsState()
    var left by remember { mutableLongStateOf(vm.sleepRemaining()) }
    LaunchedEffect(sleep) {
        while (sleep is Sleep.At) {
            left = vm.sleepRemaining()
            delay(1000)
        }
    }
    Icon(Icons.Filled.Bedtime, "Sleep-Timer", Modifier.size(18.dp))
    Text(if (sleep is Sleep.At) SleepTimer.label(left) else "bis Titelende", Modifier.padding(start = 6.dp))
}

@Composable
private fun SleepDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val sleep by vm.sleep.collectAsState()
    val choice = @Composable { label: String, chosen: Boolean, run: () -> Unit ->
        ListItem(
            content = { Text(label) },
            modifier = Modifier.clickable { run(); onDismiss() }.semantics { selected = chosen },
            trailingContent = if (chosen) { { Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.primary) } } else null,
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sleep-Timer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Die Musik wird am Ende langsam leiser und hält dann an.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                SleepTimer.CHOICES.forEach { m -> choice("$m Minuten", false) { vm.sleepIn(m) } }
                choice("Bis zum Ende des Titels", sleep == Sleep.EndOfTrack) { vm.sleepAtTrackEnd() }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Schließen") } },
        dismissButton = if (sleep != null) { { TextButton({ vm.cancelSleep(); onDismiss() }) { Text("Timer ausschalten") } } } else null,
    )
}

/** Warteschlange dieses Geräts: Tippen springt zum Titel, Wischen nach links oder das Kreuz nimmt ihn heraus. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(vm: MainViewModel, onDismiss: () -> Unit) {
    DisposableEffect(vm) {
        vm.showQueue(true)
        onDispose { vm.showQueue(false) }
    }
    val entries by vm.queue.collectAsState()
    val current by vm.queueIndex.collectAsState()
    val shuffle = rememberNowPlaying(vm).shuffle
    val list = rememberLazyListState()
    val filled = entries.isNotEmpty()
    LaunchedEffect(filled) { if (filled && current > 0) list.scrollToItem(current) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Text("Warteschlange", Modifier.padding(horizontal = 16.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        Text(countLabel(entries.size) + if (shuffle) " · Zufall ist an, die Reihenfolge weicht ab" else "",
            Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxWidth(), list) {
            itemsIndexed(entries, key = { _, e -> e.key }, contentType = { _, _ -> "queue" }) { i, e ->
                QueueRow(vm, e, i == current, Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun QueueRow(vm: MainViewModel, e: QueueEntry, current: Boolean, modifier: Modifier) {
    SwipeRow(Icons.Filled.Delete, toEnd = false, enabled = true, onSwipe = { vm.removeFromQueue(e) }, modifier = modifier) {
        ListItem(
            content = {
                Text(e.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (current) FontWeight.SemiBold else null,
                    color = if (current) MaterialTheme.colorScheme.primary else Color.Unspecified)
            },
            supportingContent = e.artist?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
            leadingContent = { Cover(vm, e.coverUrl, Modifier.size(44.dp)) },
            trailingContent = {
                IconButton({ vm.removeFromQueue(e) }) { Icon(Icons.Filled.Close, "\"${e.title}\" aus der Warteschlange entfernen") }
            },
            modifier = Modifier.clickable(onClickLabel = "Abspielen") { vm.playFromQueue(e) }.semantics { if (current) selected = true },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}
