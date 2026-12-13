package app.oramusic.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.FilterChip
import androidx.compose.ui.graphics.Color
import app.oramusic.data.Folder
import app.oramusic.playback.BrowseIds
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.oramusic.data.Album
import app.oramusic.data.ServerUrl
import app.oramusic.data.Target
import app.oramusic.data.Track
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import app.oramusic.R
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import app.oramusic.playback.DataSaver
import app.oramusic.playback.PlaybackTuning
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.LocalContentColor
import app.oramusic.data.Playlist
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material3.Switch
import app.oramusic.offline.OfflineKeys
import app.oramusic.update.AppUpdater

enum class Tab(val label: String, val icon: ImageVector) {
    FOLDERS("Ordner", Icons.Filled.Folder),
    ALBUMS("Alben", Icons.Filled.Album),
    LISTS("Listen", Icons.AutoMirrored.Filled.QueueMusic),
    SEARCH("Suche", Icons.Filled.Search),
    PLAYER("Player", Icons.Filled.MusicNote),
}

// ======================= Anmeldung =======================

@Composable
fun LoginScreen(vm: MainViewModel) {
    var url by rememberSaveable { mutableStateOf(vm.lastServerUrl) }
    var user by rememberSaveable { mutableStateOf(vm.lastUsername) }
    var pw by remember { mutableStateOf("") }
    val error by vm.loginError.collectAsState()
    val busy by vm.loginBusy.collectAsState()
    val normalized = ServerUrl.normalize(url)
    val insecure = normalized != null && ServerUrl.isInsecurePublic(normalized)

    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Image(
            painterResource(R.drawable.ora_logo), "ORA Music",
            Modifier.fillMaxWidth().height(180.dp), contentScale = ContentScale.Fit,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Bei deinem Musik-Server anmelden", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            url, { url = it }, label = { Text("Server-Adresse") },
            placeholder = { Text("https://musik.example.de") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        if (insecure) {
            Text(
                "Achtung: unverschluesselte Verbindung (http) ins Internet. Fuer unterwegs die https-Adresse des Proxys verwenden.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            user, { user = it }, label = { Text("Benutzername") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            pw, { pw = it }, label = { Text("Passwort") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { vm.login(url, user, pw) }),
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { vm.login(url, user, pw); pw = "" },
            enabled = !busy && url.isNotBlank() && user.isNotBlank() && pw.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Anmelden")
        }
    }
}

// ======================= Hauptgeruest =======================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(vm: MainViewModel, tab: Tab, onTab: (Tab) -> Unit) {
    var openAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    // Startansicht: die Ordnerstruktur des Musikordners (z. B. "Remix1" mit seinen Liedern)
    var folderPath by rememberSaveable { mutableStateOf("") }
    // Reiter "Listen": null = Uebersicht, FAVORITES_KEY = Favoriten, sonst Playlist-ID
    var openList by rememberSaveable { mutableStateOf<String?>(null) }
    val connError by vm.connectionError.collectAsState()
    val playlistDetail by vm.playlistDetail.collectAsState()
    val message by vm.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        val m = message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.clearMessage()
    }
    val inFolder = tab == Tab.FOLDERS && folderPath.isNotEmpty()
    val inAlbum = tab == Tab.ALBUMS && openAlbum != null
    val inList = tab == Tab.LISTS && openList != null
    val canGoBack = inAlbum || inFolder || inList
    val goBack = {
        if (inAlbum) openAlbum = null
        else if (inList) openList = null
        else folderPath = BrowseIds.parentPath(folderPath)
    }
    BackHandler(enabled = canGoBack) { goBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            inAlbum -> "Album"
                            inFolder -> folderPath.substringAfterLast('/')
                            inList && openList == FAVORITES_KEY -> "Favoriten"
                            inList -> playlistDetail?.playlist?.takeIf { it.id == openList }?.name ?: "Playlist"
                            else -> tab.label
                        },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (canGoBack) {
                        IconButton({ goBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurueck") }
                    }
                },
                actions = {
                    if (tab == Tab.FOLDERS || tab == Tab.ALBUMS) IconButton({ vm.rescan() }) { Icon(Icons.Filled.Refresh, "Bibliothek neu einlesen") }
                    MoreMenu(vm)
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column {
                if (tab != Tab.PLAYER) MiniPlayer(vm) { onTab(Tab.PLAYER) }
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = t == tab, onClick = { onTab(t) },
                            icon = { Icon(t.icon, null) }, label = { Text(t.label) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            UpdateBanner(vm)
            connError?.let { ConnectionBanner(it) { vm.refreshAll() } }
            TargetSelector(vm)
            when (tab) {
                Tab.FOLDERS -> FolderScreen(vm, folderPath) { folderPath = it }
                Tab.ALBUMS -> if (openAlbum != null) AlbumScreen(vm, openAlbum!!) else LibraryScreen(vm) { openAlbum = it }
                Tab.LISTS -> when (val l = openList) {
                    null -> ListsScreen(vm) { openList = it }
                    FAVORITES_KEY -> FavoritesScreen(vm)
                    else -> PlaylistScreen(vm, l) { openList = null }
                }
                Tab.SEARCH -> SearchScreen(vm) { openAlbum = it; onTab(Tab.ALBUMS) }
                Tab.PLAYER -> PlayerScreen(vm)
            }
        }
    }
}

/** Menue oben rechts: Wiedergabe, Nach Updates suchen, Abmelden (mit Rueckfrage, wenn Downloads auf dem Handy liegen). */
@Composable
fun MoreMenu(vm: MainViewModel) {
    var open by remember { mutableStateOf(false) }
    var askLogout by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val index by vm.offlineIndex.collectAsState()
    Box {
        IconButton({ open = true }) { Icon(Icons.Filled.MoreVert, "Weitere Optionen") }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(
                text = { Text("Wiedergabe") },
                leadingIcon = { Icon(Icons.Filled.Tune, null) },
                onClick = { open = false; settings = true },
            )
            if (vm.updatesEnabled) {
                DropdownMenuItem(
                    text = { Text("Nach Updates suchen") },
                    leadingIcon = { Icon(Icons.Filled.SystemUpdate, null) },
                    onClick = { open = false; vm.checkForUpdate() },
                )
            }
            DropdownMenuItem(
                text = { Text("Abmelden") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Logout, null) },
                onClick = {
                    open = false
                    if (index.pins.isEmpty()) vm.logout() else askLogout = true
                },
            )
        }
    }
    if (askLogout) {
        AlertDialog(
            onDismissRequest = { askLogout = false },
            title = { Text("Abmelden?") },
            text = { Text("Beim Abmelden werden alle heruntergeladenen Titel vom Handy geloescht. Auf dem Server bleibt alles erhalten.") },
            confirmButton = { TextButton({ askLogout = false; vm.logout() }) { Text("Abmelden") } },
            dismissButton = { TextButton({ askLogout = false }) { Text("Abbrechen") } },
        )
    }
    if (settings) PlaybackSettingsDialog(vm) { settings = false }
}

/** Einstellungen fuer die Wiedergabe auf dem Handy: Lautstaerke angleichen und Datensparmodus. */
@Composable
fun PlaybackSettingsDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val normalize by vm.normalize.collectAsState()
    val saver by vm.dataSaver.collectAsState()
    val kbps by vm.saverKbps.collectAsState()
    val hint = @Composable { text: String ->
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Wiedergabe") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Lautstaerke angleichen")
                        hint("Alle Titel klingen etwa gleich laut. Der Server misst dafuer jeden Titel einmal.")
                    }
                    Switch(normalize, { vm.setNormalize(it) })
                }
                Spacer(Modifier.height(20.dp))
                Text("Datensparmodus")
                Spacer(Modifier.height(6.dp))
                val modes = listOf(DataSaver.OFF to "Aus", DataSaver.MOBILE to "Mobil", DataSaver.ALWAYS to "Immer")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { i, (mode, label) ->
                        SegmentedButton(
                            selected = saver == mode, onClick = { vm.setDataSaver(mode) },
                            shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                        ) { Text(label) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                hint(when (saver) {
                    DataSaver.OFF -> "Titel kommen immer in Originalqualitaet."
                    DataSaver.MOBILE -> "Ueber mobile Daten schickt der Server eine kleinere MP3, im WLAN das Original."
                    DataSaver.ALWAYS -> "Der Server schickt immer eine kleinere MP3."
                } + " Heruntergeladene Titel spielen immer in voller Qualitaet.")
                if (saver != DataSaver.OFF) {
                    Spacer(Modifier.height(14.dp))
                    Text("Qualitaet")
                    Spacer(Modifier.height(6.dp))
                    val choices = PlaybackTuning.KBPS_CHOICES
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        choices.forEachIndexed { i, value ->
                            SegmentedButton(
                                selected = kbps == value, onClick = { vm.setSaverKbps(value) },
                                shape = SegmentedButtonDefaults.itemShape(i, choices.size),
                            ) { Text("$value") }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    hint("kbit/s · etwa ${mbPerHour(kbps)} MB pro Stunde Musik")
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Fertig") } },
    )
}

/** Datenmenge pro Stunde bei einer Bitrate (kbit/s). */
fun mbPerHour(kbps: Int): Int = kbps * 3600 / 8 / 1000

/** Hinweis "Update verfuegbar" mit Installation per Tipp (nur Release-App). */
@Composable
fun UpdateBanner(vm: MainViewModel) {
    val state by vm.update.collectAsState()
    val dismissed by vm.updateDismissed.collectAsState()
    val s = state
    val release = when (s) {
        is AppUpdater.State.Available -> s.release
        is AppUpdater.State.Downloading -> s.release
        is AppUpdater.State.Installing -> s.release
        is AppUpdater.State.Failed -> s.release
        else -> null
    } ?: return
    val passive = s is AppUpdater.State.Available || s is AppUpdater.State.Failed
    if (passive && release.versionCode == dismissed) return
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.SystemUpdate, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(
                    when (s) {
                        is AppUpdater.State.Downloading -> "Update ${release.versionName} wird geladen \u2026 ${(s.progress * 100).toInt()} %"
                        is AppUpdater.State.Installing -> "Update ${release.versionName} wird installiert \u2026"
                        is AppUpdater.State.Failed -> "Update fehlgeschlagen: ${s.message}"
                        else -> "Update verfuegbar: ORA Music ${release.versionName}"
                    },
                    Modifier.weight(1f).padding(horizontal = 12.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodySmall,
                )
                if (passive) {
                    TextButton({ vm.dismissUpdate() }) { Text("Spaeter") }
                    TextButton({ vm.installUpdate() }) {
                        Text(if (s is AppUpdater.State.Failed) "Erneut" else "Installieren")
                    }
                }
            }
            when (s) {
                is AppUpdater.State.Downloading -> LinearProgressIndicator(
                    progress = { s.progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
                is AppUpdater.State.Installing -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                else -> Unit
            }
        }
    }
}

@Composable
fun ConnectionBanner(text: String, onRetry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CloudOff, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Text(
                text, Modifier.weight(1f).padding(horizontal = 12.dp),
                color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onRetry) { Text("Erneut versuchen") }
        }
    }
}

/** Wiedergabeziel: "Dieses Geraet" oder "Server-Lautsprecher" (deaktiviert, wenn am Server keine Soundkarte). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TargetSelector(vm: MainViewModel) {
    val target by vm.target.collectAsState()
    val info by vm.info.collectAsState()
    val serverOk = info?.serverSpeaker?.available == true
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = target == Target.DEVICE, onClick = { vm.setTarget(Target.DEVICE) },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                icon = { Icon(Icons.Filled.Smartphone, null, Modifier.size(18.dp)) },
            ) { Text("Dieses Geraet") }
            SegmentedButton(
                selected = target == Target.SERVER, onClick = { vm.setTarget(Target.SERVER) },
                enabled = serverOk, shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = { Icon(Icons.Filled.Speaker, null, Modifier.size(18.dp)) },
            ) { Text("Server-Lautsprecher") }
        }
        if (!serverOk && info != null) {
            Text(
                "Server-Lautsprecher nicht verfuegbar: ${info?.serverSpeaker?.reason ?: "keine Soundkarte"}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ======================= Bibliothek =======================

@Composable
fun LibraryScreen(vm: MainViewModel, onAlbum: (String) -> Unit) {
    val albums by vm.albums.collectAsState()
    val loading by vm.libraryLoading.collectAsState()
    if (albums.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator()
            else Text("Noch keine Musik gefunden.\nDateien in den Musikordner legen und oben \"Neu einlesen\" tippen.",
                Modifier.padding(32.dp))
        }
        return
    }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(albums, key = { it.id }) { a -> AlbumTile(vm, a) { onAlbum(a.id) } }
    }
}

/**
 * Ordneransicht der lokalen Dateien: oben die Pfadleiste, dann Unterordner, dann die Titel
 * direkt in diesem Ordner (z. B. "Remix1" mit seinen Liedern).
 */
@Composable
fun FolderScreen(vm: MainViewModel, path: String, onFolder: (String) -> Unit) {
    LaunchedEffect(path) { vm.openFolder(path) }
    val detail by vm.folderDetail.collectAsState()
    val error by vm.folderError.collectAsState()
    val connError by vm.connectionError.collectAsState()
    val d = detail
    if (d == null || d.path != path) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error ?: "", Modifier.padding(16.dp))
                    TextButton({ onFolder("") }) { Text("Zum Musikordner") }
                }
                connError != null -> TextButton({ vm.openFolder(path) }) { Text("Erneut laden") }
                else -> CircularProgressIndicator()
            }
        }
        return
    }
    if (d.folders.isEmpty() && d.tracks.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Dieser Ordner enthaelt keine Musik.", Modifier.padding(32.dp))
        }
        return
    }
    LazyColumn {
        item {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
                FolderCrumbs(path, onFolder)
                val parts = listOfNotNull(
                    d.folders.size.takeIf { it > 0 }?.let { if (it == 1) "1 Ordner" else "$it Ordner" },
                    d.tracks.size.takeIf { it > 0 }?.let { if (it == 1) "1 Titel" else "$it Titel" },
                )
                Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (d.tracks.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Button({ vm.playTracks(d.tracks, 0) }) {
                        Icon(Icons.Filled.PlayArrow, null); Text("Ordner abspielen")
                    }
                }
                if (path.isNotEmpty()) {
                    DownloadToggle(vm, OfflineKeys.folder(path),
                        confirm = "Alle Titel in diesem Ordner und in seinen Unterordnern werden aufs Handy geladen. " +
                            "Neue Titel kommen beim naechsten Abgleich automatisch dazu.") { vm.pinFolder(d) }
                }
            }
        }
        if (d.folders.isNotEmpty() && d.tracks.isNotEmpty()) item { SectionTitle("Ordner") }
        items(d.folders, key = { "f:" + it.path }) { f -> FolderRow(vm, f) { onFolder(f.path) } }
        if (d.folders.isNotEmpty() && d.tracks.isNotEmpty()) item { SectionTitle("Titel") }
        itemsIndexed(d.tracks, key = { _, t -> t.id }) { i, t -> TrackRow(vm, t, showAlbum = true) { vm.playTracks(d.tracks, i) } }
    }
}

/** Pfadleiste "Musik › Remix1 › Extended" – jedes Stueck springt in diesen Ordner. */
@Composable
fun FolderCrumbs(path: String, onFolder: (String) -> Unit) {
    val parts = if (path.isEmpty()) emptyList() else path.split('/')
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        val crumbs = listOf("Musik" to "") + parts.mapIndexed { i, p -> p to parts.take(i + 1).joinToString("/") }
        crumbs.forEachIndexed { i, (label, target) ->
            if (i > 0) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
            val current = i == crumbs.lastIndex
            Text(
                label, maxLines = 1,
                style = MaterialTheme.typography.labelLarge,
                color = if (current) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
                modifier = Modifier.clip(RoundedCornerShape(6.dp))
                    .then(if (current) Modifier else Modifier.clickable { onFolder(target) })
                    .padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
fun FolderRow(vm: MainViewModel, f: Folder, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
        supportingContent = { Text(if (f.trackCount == 1) "1 Titel" else "${f.trackCount} Titel") },
        leadingContent = { FolderCover(vm, vm.cover(f.coverUrl), Modifier.size(48.dp)) },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** Cover des ersten Titels im Ordner mit kleinem Ordner-Abzeichen; ohne Cover nur das Ordnersymbol. */
@Composable
fun FolderCover(vm: MainViewModel, url: String?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Folder, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (url != null) {
            AsyncImage(url, null, vm.imageLoader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.align(Alignment.BottomStart).padding(3.dp).clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = 0.6f)).padding(2.dp)) {
                Icon(Icons.Filled.Folder, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
fun AlbumTile(vm: MainViewModel, a: Album, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick)) {
        Cover(vm, vm.cover(a.coverUrl), Modifier.fillMaxWidth().aspectRatio(1f))
        Text(a.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 6.dp))
        Text(a.artist ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun Cover(vm: MainViewModel, url: String?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Album, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        if (url != null) AsyncImage(url, null, vm.imageLoader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun AlbumScreen(vm: MainViewModel, albumId: String) {
    LaunchedEffect(albumId) { vm.openAlbum(albumId) }
    val detail by vm.albumDetail.collectAsState()
    val d = detail
    if (d == null || d.album.id != albumId) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    LazyColumn {
        item {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(vm, vm.cover(d.album.coverUrl), Modifier.size(112.dp))
                Column(Modifier.padding(start = 16.dp).weight(1f)) {
                    Text(d.album.title, style = MaterialTheme.typography.titleLarge)
                    Text(listOfNotNull(d.album.artist, d.album.year?.toString()).joinToString(" · "))
                    Spacer(Modifier.height(8.dp))
                    Button({ vm.playTracks(d.tracks, 0) }) {
                        Icon(Icons.Filled.PlayArrow, null); Text("Album abspielen")
                    }
                    DownloadToggle(vm, OfflineKeys.album(d.album.id)) { vm.pinAlbum(d) }
                }
            }
        }
        itemsIndexed(d.tracks, key = { _, t -> t.id }) { i, t -> TrackRow(vm, t, showAlbum = false) { vm.playTracks(d.tracks, i) } }
    }
}

/**
 * Knopf "Herunterladen" fuer Favoriten, Playlist, Album oder Ordner.
 * Gemerkt: Haken (fertig) bzw. Fortschritt "x/y"; Tippen fragt, ob der Download entfernt werden soll.
 * [confirm] = Hinweis, der vor dem Herunterladen bestaetigt werden muss (z. B. bei Ordnern).
 */
@Composable
fun DownloadToggle(vm: MainViewModel, key: String, confirm: String? = null, onPin: () -> Unit) {
    val index by vm.offlineIndex.collectAsState()
    val done by vm.downloaded.collectAsState()
    var ask by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    val pin = index.pins[key]
    if (pin == null) {
        TextButton({ if (confirm != null) ask = true else onPin() }) {
            Icon(Icons.Filled.Download, null, Modifier.size(18.dp)); Text("Herunterladen", Modifier.padding(start = 4.dp))
        }
    } else {
        val total = pin.trackIds.size
        val ok = pin.trackIds.count { it in done }
        TextButton({ remove = true }) {
            if (ok >= total) {
                Icon(Icons.Filled.DownloadDone, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text("Auf dem Handy", Modifier.padding(start = 4.dp))
            } else {
                CircularProgressIndicator(
                    progress = { if (total == 0) 0f else ok.toFloat() / total },
                    modifier = Modifier.size(16.dp), strokeWidth = 2.dp,
                )
                Text("$ok/$total", Modifier.padding(start = 6.dp))
            }
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Herunterladen?") },
        text = { Text(confirm ?: "") },
        confirmButton = { TextButton({ ask = false; onPin() }) { Text("Herunterladen") } },
        dismissButton = { TextButton({ ask = false }) { Text("Abbrechen") } },
    )
    if (remove) AlertDialog(
        onDismissRequest = { remove = false },
        title = { Text("Download entfernen?") },
        text = { Text("\"${pin?.title ?: ""}\" wird vom Handy geloescht. Auf dem Server bleibt alles erhalten.") },
        confirmButton = { TextButton({ remove = false; vm.unpin(key) }) { Text("Entfernen") } },
        dismissButton = { TextButton({ remove = false }) { Text("Abbrechen") } },
    )
}

/** Eintrag im Titel-Menue (drei Punkte). */
data class TrackAction(val label: String, val icon: ImageVector, val enabled: Boolean = true, val run: () -> Unit)

/**
 * Titelzeile mit Herz (Favorit) und Menue "Zur Playlist hinzufuegen".
 * [actions] ergaenzt das Menue (z. B. in Playlists: verschieben, entfernen).
 */
@Composable
fun TrackRow(
    vm: MainViewModel,
    t: Track,
    showAlbum: Boolean,
    leading: String? = t.trackNo?.toString(),
    actions: List<TrackAction> = emptyList(),
    onClick: () -> Unit,
) {
    val favs by vm.favoriteIds.collectAsState()
    val fav = t.id in favs
    val done by vm.downloaded.collectAsState()
    var menu by remember { mutableStateOf(false) }
    var addDialog by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(listOfNotNull(t.artist, if (showAlbum) t.album else null, formatMs(t.durationMs ?: 0)).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = { Text(leading ?: "–", Modifier.width(28.dp)) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (t.id in done) Icon(Icons.Filled.DownloadDone, "Auf dem Handy", Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton({ vm.toggleFavorite(t.id) }) {
                    Icon(
                        if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        if (fav) "Aus Favoriten entfernen" else "Zu Favoriten",
                        tint = if (fav) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    )
                }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "Weitere Aktionen") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Zur Playlist hinzufuegen") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) },
                            onClick = { menu = false; addDialog = true },
                        )
                        actions.forEach { a ->
                            DropdownMenuItem(
                                text = { Text(a.label) }, enabled = a.enabled,
                                leadingIcon = { Icon(a.icon, null) },
                                onClick = { menu = false; a.run() },
                            )
                        }
                    }
                }
            }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
    if (addDialog) AddToPlaylistDialog(vm, listOf(t.id)) { addDialog = false }
}

/** Auswahl: bestehende Playlist oder neue Playlist mit diesen Titeln anlegen. */
@Composable
fun AddToPlaylistDialog(vm: MainViewModel, ids: List<String>, onDismiss: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadLists() }
    val lists by vm.playlists.collectAsState()
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zur Playlist hinzufuegen") },
        text = {
            Column {
                LazyColumn(Modifier.fillMaxWidth().height(if (lists.isEmpty()) 0.dp else 220.dp)) {
                    items(lists, key = { it.id }) { pl ->
                        ListItem(
                            headlineContent = { Text(pl.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            supportingContent = { Text(countLabel(pl.trackCount)) },
                            leadingContent = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) },
                            modifier = Modifier.clickable { vm.addToPlaylist(pl.id, ids); onDismiss() },
                        )
                    }
                }
                if (lists.isEmpty()) Text("Noch keine Playlists – gleich eine anlegen:", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    name, { name = it.take(100) }, label = { Text("Neue Playlist") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (name.isNotBlank()) { vm.createPlaylist(name, ids); onDismiss() }
                    }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton({ vm.createPlaylist(name, ids); onDismiss() }, enabled = name.isNotBlank()) { Text("Anlegen") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Abbrechen") } },
    )
}

/** Einfacher Namensdialog (neue Playlist / umbenennen). */
@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                name, { name = it.take(100) }, label = { Text("Name") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (name.isNotBlank()) { onConfirm(name); onDismiss() } }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton({ onConfirm(name); onDismiss() }, enabled = name.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Abbrechen") } },
    )
}

fun countLabel(n: Int) = if (n == 1) "1 Titel" else "$n Titel"

// ======================= Listen (Favoriten & Playlists) =======================

const val FAVORITES_KEY = "favorites"

@Composable
fun ListsScreen(vm: MainViewModel, onOpen: (String) -> Unit) {
    LaunchedEffect(Unit) { vm.loadLists() }
    val favs by vm.favorites.collectAsState()
    val lists by vm.playlists.collectAsState()
    var create by remember { mutableStateOf(false) }
    LazyColumn {
        item {
            ListItem(
                headlineContent = { Text("Favoriten", fontWeight = FontWeight.SemiBold) },
                supportingContent = { Text(countLabel(favs.size)) },
                leadingContent = {
                    Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.Favorite, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                modifier = Modifier.clickable { onOpen(FAVORITES_KEY) },
            )
        }
        item {
            Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle("Playlists") }
                TextButton({ create = true }, Modifier.padding(top = 8.dp)) {
                    Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Text("Neue Playlist", Modifier.padding(start = 4.dp))
                }
            }
        }
        if (lists.isEmpty()) item {
            Text("Noch keine Playlists. Lege eine an oder tippe bei einem Titel auf ⋮ → \"Zur Playlist hinzufuegen\".",
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(lists, key = { it.id }) { pl -> PlaylistRow(vm, pl) { onOpen(pl.id) } }
        item { DownloadsSection(vm, onOpen) }
    }
    if (create) NameDialog("Neue Playlist", "", "Anlegen", { create = false }) { vm.createPlaylist(it) }
}

/** Uebersicht "Heruntergeladen": gemerkte Listen, Fortschritt, Speicher, "Nur im WLAN". */
@Composable
fun DownloadsSection(vm: MainViewModel, onOpen: (String) -> Unit) {
    val index by vm.offlineIndex.collectAsState()
    val done by vm.downloaded.collectAsState()
    val status by vm.offlineStatus.collectAsState()
    val wifiOnly by vm.wifiOnly.collectAsState()
    var remove by remember { mutableStateOf<String?>(null) }
    Column {
        SectionTitle("Heruntergeladen")
        if (index.pins.isEmpty()) {
            Text("Noch nichts heruntergeladen. Tippe in den Favoriten, einer Playlist, einem Album oder Ordner auf " +
                "\"Herunterladen\" – dann laeuft die Musik auch ohne Netz, z. B. im Auto.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        index.pins.entries.sortedBy { it.value.title.lowercase() }.forEach { (key, pin) ->
            val total = pin.trackIds.size
            val ok = pin.trackIds.count { it in done }
            val target: (() -> Unit)? = when {
                key == OfflineKeys.FAVORITES -> { { onOpen(FAVORITES_KEY) } }
                OfflineKeys.playlistId(key) != null -> { { onOpen(OfflineKeys.playlistId(key)!!) } }
                else -> null
            }
            ListItem(
                headlineContent = { Text(pin.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
                supportingContent = {
                    Column {
                        Text(listOfNotNull(pin.subtitle, if (ok >= total) countLabel(total) else "$ok von $total Titeln")
                            .joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (ok < total) LinearProgressIndicator(
                            progress = { if (total == 0) 0f else ok.toFloat() / total },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                },
                leadingContent = {
                    Icon(if (ok >= total) Icons.Filled.DownloadDone else Icons.Filled.Download, null,
                        tint = if (ok >= total) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ vm.playPin(key) }, enabled = ok > 0) { Icon(Icons.Filled.PlayArrow, "Abspielen") }
                        IconButton({ remove = key }) { Icon(Icons.Filled.Delete, "Download entfernen") }
                    }
                },
                modifier = if (target != null) Modifier.clickable(onClick = target) else Modifier,
            )
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (index.pins.isNotEmpty()) {
                Text("Belegt: ${formatBytes(status.bytes)} · ${countLabel(status.done)} auf dem Handy",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            status.waitingText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
            if (status.failed > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (status.failed == 1) "1 Titel fehlgeschlagen" else "${status.failed} Titel fehlgeschlagen",
                        Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton({ vm.retryDownloads() }) { Text("Erneut versuchen") }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Nur im WLAN laden")
                    Text("Spart mobiles Datenvolumen", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(wifiOnly, { vm.setWifiOnly(it) })
            }
        }
    }
    remove?.let { key ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("Download entfernen?") },
            text = { Text("\"${index.pins[key]?.title ?: ""}\" wird vom Handy geloescht. Auf dem Server bleibt alles erhalten.") },
            confirmButton = { TextButton({ remove = null; vm.unpin(key) }) { Text("Entfernen") } },
            dismissButton = { TextButton({ remove = null }) { Text("Abbrechen") } },
        )
    }
}

fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> String.format(java.util.Locale.GERMANY, "%.1f GB", b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "${b / (1L shl 20)} MB"
    else -> "${b / 1024} KB"
}

@Composable
fun PlaylistRow(vm: MainViewModel, pl: Playlist, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(pl.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
        supportingContent = {
            Text(listOfNotNull(countLabel(pl.trackCount), pl.durationMs?.takeIf { it > 0 }?.let { formatMs(it) }).joinToString(" · "))
        },
        leadingContent = {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.QueueMusic, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                vm.cover(pl.coverUrl)?.let {
                    AsyncImage(it, null, vm.imageLoader, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
        },
        trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
fun FavoritesScreen(vm: MainViewModel) {
    LaunchedEffect(Unit) { vm.loadLists() }
    val favs by vm.favorites.collectAsState()
    if (favs.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Noch keine Favoriten.\nTippe bei einem Titel auf das Herz.", Modifier.padding(32.dp))
        }
        return
    }
    LazyColumn {
        item {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(countLabel(favs.size), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                DownloadToggle(vm, OfflineKeys.FAVORITES) { vm.pinFavorites() }
                Button({ vm.playTracks(favs, 0) }) { Icon(Icons.Filled.PlayArrow, null); Text("Abspielen") }
            }
        }
        itemsIndexed(favs, key = { _, t -> t.id }) { i, t ->
            TrackRow(vm, t, showAlbum = true, leading = "${i + 1}") { vm.playTracks(favs, i) }
        }
    }
}

@Composable
fun PlaylistScreen(vm: MainViewModel, id: String, onClosed: () -> Unit) {
    LaunchedEffect(id) { vm.openPlaylist(id) }
    val detail by vm.playlistDetail.collectAsState()
    val error by vm.playlistError.collectAsState()
    val connError by vm.connectionError.collectAsState()
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val d = detail
    if (d == null || d.playlist.id != id) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(error ?: "", Modifier.padding(16.dp))
                    TextButton(onClosed) { Text("Zur Uebersicht") }
                }
                connError != null -> TextButton({ vm.openPlaylist(id) }) { Text("Erneut laden") }
                else -> CircularProgressIndicator()
            }
        }
        return
    }
    LazyColumn {
        item {
            Column(Modifier.padding(16.dp)) {
                Text(d.playlist.name, style = MaterialTheme.typography.titleLarge)
                Text(countLabel(d.tracks.size), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button({ vm.playTracks(d.tracks, 0) }, enabled = d.tracks.isNotEmpty()) {
                        Icon(Icons.Filled.PlayArrow, null); Text("Abspielen")
                    }
                    Spacer(Modifier.weight(1f))
                    if (d.tracks.isNotEmpty()) DownloadToggle(vm, OfflineKeys.playlist(d.playlist.id)) { vm.pinPlaylist(d) }
                    IconButton({ rename = true }) { Icon(Icons.Filled.Edit, "Umbenennen") }
                    IconButton({ delete = true }) { Icon(Icons.Filled.Delete, "Playlist loeschen") }
                }
            }
        }
        if (d.tracks.isEmpty()) item {
            Text("Diese Playlist ist leer. Tippe bei einem Titel auf ⋮ → \"Zur Playlist hinzufuegen\".",
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        itemsIndexed(d.tracks, key = { i, t -> "${t.position ?: i}:${t.id}" }) { i, t ->
            val pos = t.position ?: i
            TrackRow(
                vm, t, showAlbum = true, leading = "${i + 1}",
                actions = listOf(
                    TrackAction("Nach oben", Icons.Filled.ArrowUpward, enabled = i > 0) { vm.movePlaylistTrack(id, pos, pos - 1) },
                    TrackAction("Nach unten", Icons.Filled.ArrowDownward, enabled = i < d.tracks.lastIndex) { vm.movePlaylistTrack(id, pos, pos + 1) },
                    TrackAction("Aus Playlist entfernen", Icons.Filled.Close) { vm.removeFromPlaylist(id, pos) },
                ),
            ) { vm.playTracks(d.tracks, i) }
        }
    }
    if (rename) NameDialog("Playlist umbenennen", d.playlist.name, "Speichern", { rename = false }) { vm.renamePlaylist(id, it) }
    if (delete) AlertDialog(
        onDismissRequest = { delete = false },
        title = { Text("Playlist loeschen?") },
        text = { Text("\"${d.playlist.name}\" wird geloescht. Die Musikdateien bleiben erhalten.") },
        confirmButton = { TextButton({ delete = false; vm.deletePlaylist(id); onClosed() }) { Text("Loeschen") } },
        dismissButton = { TextButton({ delete = false }) { Text("Abbrechen") } },
    )
}

// ======================= Suche =======================

@Composable
fun SearchScreen(vm: MainViewModel, onAlbum: (String) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val res by vm.search.collectAsState()
    LaunchedEffect(q) { kotlinx.coroutines.delay(300); vm.search(q) }
    Column {
        OutlinedTextField(
            q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("Titel, Interpret oder Album") }, singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, null) },
        )
        val r = res
        LazyColumn {
            if (r != null && r.albums.isNotEmpty()) {
                item { SectionTitle("Alben") }
                items(r.albums, key = { "a" + it.id }) { a ->
                    ListItem(
                        headlineContent = { Text(a.title) }, supportingContent = { Text(a.artist ?: "") },
                        leadingContent = { Cover(vm, vm.cover(a.coverUrl), Modifier.size(48.dp)) },
                        modifier = Modifier.clickable { onAlbum(a.id) },
                    )
                }
            }
            if (r != null && r.tracks.isNotEmpty()) {
                item { SectionTitle("Titel") }
                itemsIndexed(r.tracks, key = { _, t -> "t" + t.id }) { i, t -> TrackRow(vm, t, showAlbum = true) { vm.playTracks(r.tracks, i) } }
            }
            if (r != null && r.albums.isEmpty() && r.tracks.isEmpty()) item { Text("Nichts gefunden.", Modifier.padding(16.dp)) }
        }
    }
}

@Composable
fun SectionTitle(t: String) =
    Text(t, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp))

// ======================= Player =======================

@Composable
fun rememberNowPlaying(vm: MainViewModel): NowPlaying {
    val target by vm.target.collectAsState()
    val local by vm.local.collectAsState()
    val server by vm.server.collectAsState()
    return if (target == Target.SERVER) server else local
}

@Composable
fun MiniPlayer(vm: MainViewModel, onOpen: () -> Unit) {
    val np = rememberNowPlaying(vm)
    val target by vm.target.collectAsState()
    if (np.title == null) return
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(vm, np.coverUrl, Modifier.size(44.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(np.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(
                    (if (target == Target.SERVER) "Server-Lautsprecher" else "Dieses Geraet") + (np.artist?.let { " · $it" } ?: ""),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton({ vm.togglePlay() }) {
                Icon(if (np.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (np.isPlaying) "Pause" else "Abspielen")
            }
            IconButton({ vm.next() }) { Icon(Icons.Filled.SkipNext, "Naechster Titel") }
        }
    }
}

@Composable
fun PlayerScreen(vm: MainViewModel) {
    val np = rememberNowPlaying(vm)
    val target by vm.target.collectAsState()
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            if (target == Target.SERVER) "Spielt auf: Server-Lautsprecher" else "Spielt auf: diesem Geraet",
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(12.dp))
        Cover(vm, np.coverUrl, Modifier.fillMaxWidth(0.8f).aspectRatio(1f))
        Spacer(Modifier.height(16.dp))
        val favs by vm.favoriteIds.collectAsState()
        val trackId = np.trackId
        val fav = trackId != null && trackId in favs
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(48.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(np.title ?: "Nichts ausgewaehlt", style = MaterialTheme.typography.titleLarge, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(np.artist, np.album).joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton({ trackId?.let { vm.toggleFavorite(it) } }, enabled = trackId != null) {
                Icon(
                    if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    if (fav) "Aus Favoriten entfernen" else "Zu Favoriten",
                    tint = if (fav) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                )
            }
        }

        val error = np.error
        if (error != null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null); Text(error, Modifier.padding(start = 8.dp))
                    }
                    if (target == Target.DEVICE) TextButton({ vm.resumeAfterError() }) { Text("Fortsetzen") }
                    else TextButton({ vm.refreshAll() }) { Text("Erneut versuchen") }
                }
            }
        }
        if (target == Target.SERVER && !np.available && np.unavailableReason != null) {
            Text(np.unavailableReason, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
        }

        Spacer(Modifier.height(16.dp))
        val dur = np.durationMs.coerceAtLeast(1)
        Slider(
            value = if (dragging) dragValue else (np.positionMs.toFloat() / dur).coerceIn(0f, 1f),
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = { vm.seekTo((dragValue * dur).toLong()); dragging = false },
            enabled = np.title != null && np.durationMs > 0,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatMs(if (dragging) (dragValue * dur).toLong() else np.positionMs), style = MaterialTheme.typography.bodySmall)
            Text(formatMs(np.durationMs), style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(8.dp))
        val active = MaterialTheme.colorScheme.primary
        val inactive = MaterialTheme.colorScheme.onSurfaceVariant
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton({ vm.toggleShuffle() }) {
                Icon(Icons.Filled.Shuffle, if (np.shuffle) "Zufall aus" else "Zufall an",
                    tint = if (np.shuffle) active else inactive)
            }
            IconButton({ vm.previous() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipPrevious, "Vorheriger Titel", Modifier.size(36.dp)) }
            FilledIconButton({ vm.togglePlay() }, Modifier.size(76.dp), colors = IconButtonDefaults.filledIconButtonColors()) {
                if (np.isBuffering) CircularProgressIndicator(Modifier.size(32.dp), color = MaterialTheme.colorScheme.onPrimary)
                else Icon(if (np.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (np.isPlaying) "Pause" else "Abspielen", Modifier.size(44.dp))
            }
            IconButton({ vm.next() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipNext, "Naechster Titel", Modifier.size(36.dp)) }
            IconButton({ vm.cycleRepeat() }) {
                Icon(
                    if (np.repeat == "one") Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    when (np.repeat) { "all" -> "Alle wiederholen (an)"; "one" -> "Titel wiederholen (an)"; else -> "Wiederholen aus" },
                    tint = if (np.repeat != "off") active else inactive,
                )
            }
        }
        if (np.shuffle || np.repeat != "off") {
            Text(
                listOfNotNull(
                    "Zufall".takeIf { np.shuffle },
                    when (np.repeat) { "all" -> "Alle wiederholen"; "one" -> "Titel wiederholen"; else -> null },
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = active, modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}
