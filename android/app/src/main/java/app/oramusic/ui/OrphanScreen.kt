package app.oramusic.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oramusic.offline.OrphanTrack

/** Eintrag "Ohne Liste" im Reiter "Listen". */
const val ORPHANS_KEY = "orphans"

/**
 * Heruntergeladene Titel, die in keiner gemerkten Liste mehr stehen (z. B. Ordner umbenannt, Datei am Server weg).
 * Die App loescht sie nie von selbst: hier hoeren, erneut pruefen oder bewusst loeschen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OrphanScreen(vm: MainViewModel) {
    val orphans by vm.orphans.collectAsState()
    var remove by remember { mutableStateOf<List<OrphanTrack>?>(null) }
    val list = orphans
    if (list == null) return CenterLoading()
    if (list.isEmpty()) return CenterMessage("Alle heruntergeladenen Titel gehören zu einer Liste.")
    LazyColumn {
        item(contentType = "header") {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${countLabel(list.size)} · ${formatBytes(list.sumOf { it.bytes })}", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Diese Titel stehen in keiner heruntergeladenen Liste mehr, zum Beispiel weil ein Ordner umbenannt wurde. " +
                        "Sie bleiben auf dem Handy, bis du sie löschst. Tauchen sie wieder in einer Liste auf, " +
                        "ordnet die App sie von selbst zu.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ vm.playOrphans() }, enabled = list.any { it.playable }) {
                        Icon(Icons.Filled.PlayArrow, null); Text("Abspielen")
                    }
                    OutlinedButton({ vm.recheckOrphans() }) { Text("Erneut prüfen") }
                    TextButton({ remove = list }) { Text("Alle löschen") }
                }
            }
        }
        items(list, key = { it.id }, contentType = { "orphan" }) { o ->
            OrphanRow(vm, o, onPlay = { vm.playOrphans(o.id) }, onRemove = { remove = listOf(o) })
        }
    }
    remove?.let { chosen ->
        val one = chosen.singleOrNull()
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text(if (one != null) "Titel löschen?" else "${countLabel(chosen.size)} löschen?") },
            text = {
                Text(
                    if (one != null) "\"${one.track?.title ?: UNKNOWN_TITLE}\" wird vom Handy gelöscht. " +
                        "Findet der Server den Titel nicht mehr, lässt er sich nicht neu laden."
                    else "Alle Titel ohne Liste (${formatBytes(chosen.sumOf { it.bytes })}) werden vom Handy gelöscht. " +
                        "Titel, die der Server nicht mehr findet, lassen sich nicht neu laden."
                )
            },
            confirmButton = {
                TextButton({ remove = null; vm.removeOrphans(chosen.mapTo(HashSet()) { it.id }) }) { Text("Löschen") }
            },
            dismissButton = { TextButton({ remove = null }) { Text("Behalten") } },
        )
    }
}

@Composable
private fun OrphanRow(vm: MainViewModel, o: OrphanTrack, onPlay: () -> Unit, onRemove: () -> Unit) {
    val title = o.track?.title ?: UNKNOWN_TITLE
    ListItem(
        content = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(
                listOfNotNull(
                    o.track?.artist, o.track?.album, formatBytes(o.bytes), "unvollständig".takeIf { !o.playable },
                ).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        },
        leadingContent = { Cover(vm, vm.cover(o.track?.coverUrl), Modifier.size(48.dp)) },
        trailingContent = { IconButton(onRemove) { Icon(Icons.Filled.Delete, "\"$title\" löschen") } },
        modifier = if (o.playable) Modifier.clickable(onClickLabel = "Abspielen", onClick = onPlay) else Modifier,
    )
}
