package app.oramusic.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oramusic.data.ListenStats
import app.oramusic.data.MixMode
import app.oramusic.data.Track

/** Persönlicher Start: weiterhören, Mixe, zuletzt gehört, Neues, Favoriten, Alben und die eigene Statistik. */
@Composable
fun HomeScreen(vm: MainViewModel, onAlbum: (String) -> Unit) {
    LaunchedEffect(vm) { vm.loadHome() }
    val home by vm.home.collectAsState()
    val favorites by vm.favorites.collectAsState()
    val offer by vm.handoffOffer.collectAsState()
    val stats by vm.stats.collectAsState()
    val h = home ?: return CenterLoading()
    LaunchedEffect(h.full) { if (h.full) vm.loadStats() }
    val favoriteRow = remember(favorites) { favorites.take(ROW) }
    if (!h.full && offer == null && favoriteRow.isEmpty() && h.feed.albums.isEmpty())
        return CenterMessage("Hier erscheint deine Musik, sobald der Server erreichbar ist und Titel gefunden hat.\n" +
            "Heruntergeladene Musik findest du unter \"Listen\".")
    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
        offer?.let { item("handoff", "card") { HandoffCard(vm, it) } }
        if (h.full) item("mixes", "card") { Mixes(vm) }
        trackRow(vm, "Zuletzt gehört", h.feed.recent)
        trackRow(vm, "Neu in der Bibliothek", h.feed.newest)
        trackRow(vm, "Favoriten", favoriteRow)
        if (h.feed.albums.isNotEmpty()) item("Alben", "row") {
            SectionTitle("Alben")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(h.feed.albums, key = { it.id }) { a -> Column(Modifier.width(TILE)) { AlbumTile(vm, a) { onAlbum(a.id) } } }
            }
        }
        if (h.full) {
            item("stats", "card") { StatsCard(vm, stats) }
            stats?.top?.let { top ->
                itemsIndexed(top, key = { i, _ -> "top:$i" }, contentType = { _, _ -> "track" }) { i, t ->
                    TrackRow(vm, t, showAlbum = false, leading = "${i + 1}") { vm.playTracks(top, i) }
                }
            }
        }
    }
}

private const val ROW = 12
private val TILE = 140.dp

private fun LazyListScope.trackRow(vm: MainViewModel, title: String, tracks: List<Track>) {
    if (tracks.isEmpty()) return
    item(title, "row") {
        SectionTitle(title)
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(tracks, key = { i, t -> "$i:${t.id}" }) { i, t -> TrackTile(vm, t) { vm.playTracks(tracks, i) } }
        }
    }
}

@Composable
private fun TrackTile(vm: MainViewModel, t: Track, onClick: () -> Unit) {
    Column(Modifier.width(TILE).clip(MaterialTheme.shapes.medium).clickable(onClickLabel = "Abspielen", onClick = onClick).padding(bottom = 4.dp)) {
        Cover(vm, vm.cover(t.coverUrl), Modifier.fillMaxWidth().aspectRatio(1f), MaterialTheme.shapes.medium)
        Text(t.title, Modifier.padding(start = 2.dp, end = 2.dp, top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall)
        t.artist?.let {
            Text(it, Modifier.padding(horizontal = 2.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Startet nie von selbst: Erst "Hier fortsetzen" holt die Warteschlange des anderen Geräts. */
@Composable
private fun HandoffCard(vm: MainViewModel, offer: HandoffOffer) {
    val busy by vm.handoffBusy.collectAsState()
    val colors = MaterialTheme.colorScheme
    NoticeCard(
        Icons.Filled.Devices,
        "Auf \"${offer.device}\" zuletzt gehört" + offer.title?.let { ": \"$it\"" }.orEmpty() + " · " + countLabel(offer.state.trackIds.size),
        colors.secondaryContainer, colors.onSecondaryContainer, announce = false,
    ) {
        TextButton({ vm.dismissHandoff() }, enabled = !busy) { Text("Ausblenden") }
        TextButton({ vm.acceptHandoff() }, enabled = !busy) { Text("Hier fortsetzen") }
    }
}

@Composable
private fun Mixes(vm: MainViewModel) {
    val busy by vm.mixBusy.collectAsState()
    var year by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(false) }
    val chosen = listOf(year, genre).filter { it.isNotBlank() }.joinToString(" · ")
    SectionTitle("Mixe für dich")
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MixMode.entries.forEach { mode ->
            FilledTonalButton({ vm.playMix(mode, year.toIntOrNull(), genre) }, enabled = !busy) { ButtonLabel(Icons.Filled.PlayArrow, mode.label) }
        }
        FilterChip(chosen.isNotEmpty(), { filter = true }, { Text(chosen.ifEmpty { "Jahr oder Genre" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Icons.Filled.FilterList, null) })
    }
    if (filter) MixFilterDialog(year, genre, { filter = false }) { y, g -> year = y; genre = g; filter = false }
}

@Composable
private fun MixFilterDialog(year: String, genre: String, onDismiss: () -> Unit, onDone: (String, String) -> Unit) {
    var y by rememberSaveable { mutableStateOf(year) }
    var g by rememberSaveable { mutableStateOf(genre) }
    val valid = y.isEmpty() || y.length == 4 && y.toInt() >= 1000
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mix eingrenzen") },
        text = {
            Column {
                OutlinedTextField(y, { v -> y = v.filter { it in '0'..'9' }.take(4) }, label = { Text("Jahr") }, singleLine = true, isError = !valid,
                    supportingText = if (valid) null else { { Text("Vierstellig, z. B. 2020") } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(g, { g = it.take(100) }, label = { Text("Genre, z. B. Pop") }, singleLine = true)
            }
        },
        confirmButton = { TextButton({ onDone(y, g.trim()) }, enabled = valid) { Text("Übernehmen") } },
        dismissButton = { TextButton({ onDone("", "") }) { Text("Alles") } },
    )
}

@Composable
private fun StatsCard(vm: MainViewModel, stats: ListenStats?) {
    val period by vm.statsPeriod.collectAsState()
    val error by vm.statsError.collectAsState()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    SectionTitle("Deine Statistik")
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true to "Monat", false to "Jahr").forEach { (monthly, label) ->
                    FilterChip(StatsPeriod.isMonth(period) == monthly, { vm.loadStats(StatsPeriod.current(monthly)) }, { Text(label) })
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ vm.loadStats(StatsPeriod.shift(period, -1)) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Früher") }
                Text(StatsPeriod.label(period), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleMedium)
                IconButton({ vm.loadStats(StatsPeriod.shift(period, 1)) }, enabled = StatsPeriod.hasNext(period)) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Später")
                }
            }
            when {
                error != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(error.orEmpty(), Modifier.weight(1f), color = muted)
                    TextButton({ vm.loadStats() }) { Text("Erneut laden") }
                }
                stats == null -> Text("Wird geladen …", Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center, color = muted)
                stats.plays == 0 -> Text("In diesem Zeitraum hast du noch nichts gehört.", Modifier.fillMaxWidth().padding(8.dp),
                    textAlign = TextAlign.Center, color = muted)
                else -> Row(Modifier.fillMaxWidth()) {
                    Figure(listenTime(stats.minutes), "Hörzeit", Modifier.weight(1.3f))
                    Figure("${stats.plays}", "Wiedergaben", Modifier.weight(1f))
                    Figure("${stats.tracks}", "Titel", Modifier.weight(1f))
                }
            }
        }
    }
    if (!stats?.top.isNullOrEmpty()) SectionTitle("Am meisten gehört")
}

@Composable
private fun Figure(value: String, label: String, modifier: Modifier) {
    Column(modifier.padding(4.dp).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
