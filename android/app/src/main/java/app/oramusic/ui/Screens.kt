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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.material3.SliderState
import androidx.compose.runtime.SideEffect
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
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.OutlinedSecureTextField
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
import app.oramusic.offline.OfflineKeys
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.IconToggleButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import app.oramusic.offline.Pin
import app.oramusic.update.AppUpdater

enum class Tab(val label: String, val icon: ImageVector) {
    FOLDERS("Ordner", Icons.Filled.Folder),
    ALBUMS("Alben", Icons.Filled.Album),
    LISTS("Listen", Icons.AutoMirrored.Filled.QueueMusic),
    SEARCH("Suche", Icons.Filled.Search),
    PLAYER("Player", Icons.Filled.MusicNote),
}

// ======================= Anmeldung =======================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(vm: MainViewModel) {
    var url by rememberSaveable { mutableStateOf(vm.lastServerUrl) }
    var user by rememberSaveable { mutableStateOf(vm.lastUsername) }
    val pw = remember { TextFieldState() }
    val error by vm.loginError.collectAsState()
    val busy by vm.loginBusy.collectAsState()
    val normalized = ServerUrl.normalize(url)
    val insecure = normalized != null && ServerUrl.isInsecurePublic(normalized)
    val canLogin = !busy && !insecure && url.isNotBlank() && user.isNotBlank() && pw.text.isNotEmpty()
    fun submit() {
        if (!canLogin) return
        vm.login(url, user, pw.text.toString())
        pw.clearText()
    }

    Column(
        Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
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
        if (normalized != null && !insecure && (ServerUrl.isLocalServer(normalized) || error != null)) {
            LanAccessButton()
        }
        if (insecure) {
            Text(
                "Für diese Adresse ist HTTPS erforderlich. Gib die https-Adresse deines Servers ein.",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            user, { user = it }, label = { Text("Benutzername") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        OutlinedSecureTextField(
            state = pw, label = { Text("Passwort") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            onKeyboardAction = { submit() },
            modifier = Modifier.fillMaxWidth(),
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = ::submit,
            enabled = canLogin,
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
    // Album aus der Suche geoeffnet: "Zurueck" fuehrt wieder zu den Treffern
    var albumFromSearch by rememberSaveable { mutableStateOf(false) }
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
        if (inAlbum) {
            openAlbum = null
            if (albumFromSearch) { albumFromSearch = false; onTab(Tab.SEARCH) }
        }
        else if (inList) openList = null
        else folderPath = BrowseIds.parentPath(folderPath)
    }
    BackHandler(enabled = canGoBack) { goBack() }
    val rescanning by vm.rescanning.collectAsState()
    // Merkt sich je Ansicht Scrollstand und Suchtext, auch beim Wechsel zwischen den Reitern
    val places = rememberSaveableStateHolder()
    val place = when (tab) {
        Tab.FOLDERS -> "folder:$folderPath"
        Tab.ALBUMS -> "album:${openAlbum.orEmpty()}"
        Tab.LISTS -> "list:${openList.orEmpty()}"
        else -> tab.name
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            inAlbum -> "Album"
                            inFolder -> folderPath.substringAfterLast('/')
                            inList && openList == FAVORITES_KEY -> "Favoriten"
                            inList && openList == ORPHANS_KEY -> "Ohne Liste"
                            inList -> playlistDetail?.playlist?.takeIf { it.id == openList }?.name ?: "Playlist"
                            else -> tab.label
                        },
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (canGoBack) {
                        IconButton({ goBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    }
                },
                actions = {
                    if (tab == Tab.FOLDERS || tab == Tab.ALBUMS) IconButton({ vm.rescan() }, enabled = !rescanning) {
                        if (rescanning) CircularProgressIndicator(
                            Modifier.size(22.dp).semantics { contentDescription = "Bibliothek wird neu eingelesen" }, strokeWidth = 2.dp,
                        ) else Icon(Icons.Filled.Refresh, "Bibliothek neu einlesen")
                    }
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
                            selected = t == tab,
                            onClick = {
                                // Aktiven Reiter noch einmal tippen: zurueck zu seinem Anfang
                                if (t == tab) when (t) {
                                    Tab.FOLDERS -> folderPath = ""
                                    Tab.ALBUMS -> openAlbum = null
                                    Tab.LISTS -> openList = null
                                    else -> Unit
                                }
                                albumFromSearch = false
                                onTab(t)
                            },
                            icon = { Icon(t.icon, null) }, label = { Text(t.label) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            UpdateBanner(vm)
            connError?.let {
                ConnectionBanner(it) { vm.refreshAll() }
                if (vm.offlineMode.collectAsState().value) LanAccessButton { vm.refreshAll() }
            }
            TargetSelector(vm)
            CompositionLocalProvider(LocalTrackMarks provides rememberTrackMarks(vm)) {
                places.SaveableStateProvider(place) {
                    when (tab) {
                        Tab.FOLDERS -> FolderScreen(vm, folderPath) { folderPath = it }
                        Tab.ALBUMS -> openAlbum?.let { id -> AlbumScreen(vm, id) { openAlbum = null } }
                            ?: LibraryScreen(vm) { openAlbum = it }
                        Tab.LISTS -> when (val l = openList) {
                            null -> ListsScreen(vm) { openList = it }
                            FAVORITES_KEY -> FavoritesScreen(vm)
                            ORPHANS_KEY -> OrphanScreen(vm)
                            else -> PlaylistScreen(vm, l) { openList = null }
                        }
                        Tab.SEARCH -> SearchScreen(vm) { openAlbum = it; albumFromSearch = true; onTab(Tab.ALBUMS) }
                        Tab.PLAYER -> PlayerScreen(vm)
                    }
                }
            }
        }
    }
}

/** Menue oben rechts: Wiedergabe, Nach Updates suchen, Abmelden (mit Rueckfrage, wenn Downloads auf dem Handy liegen). */
@Composable
fun MoreMenu(vm: MainViewModel) {
    var menuExpanded by remember { mutableStateOf(false) }
    var askLogout by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val index by vm.offlineIndex.collectAsState()
    Box {
        IconButton({ menuExpanded = true }) { Icon(Icons.Filled.MoreVert, "Weitere Optionen") }
        DropdownMenu(menuExpanded, { menuExpanded = false }) {
            DropdownMenuItem(
                text = { Text("Wiedergabe") },
                leadingIcon = { Icon(Icons.Filled.Tune, null) },
                onClick = { menuExpanded = false; settings = true },
            )
            if (vm.updatesEnabled) {
                DropdownMenuItem(
                    text = { Text("Nach Updates suchen") },
                    leadingIcon = { Icon(Icons.Filled.SystemUpdate, null) },
                    onClick = { menuExpanded = false; vm.checkForUpdate() },
                )
            }
            DropdownMenuItem(
                text = { Text("Abmelden") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Logout, null) },
                onClick = {
                    menuExpanded = false
                    if (index.pins.isEmpty() && index.unassigned.isEmpty()) vm.logout() else askLogout = true
                },
            )
        }
    }
    if (askLogout) {
        AlertDialog(
            onDismissRequest = { askLogout = false },
            title = { Text("Abmelden?") },
            text = { Text("Beim Abmelden werden alle heruntergeladenen Titel vom Handy gelöscht. Auf dem Server ändert sich nichts." +
                if (index.unassigned.isEmpty()) "" else
                    "\n\nAchtung: ${countLabel(index.unassigned.size)} ohne Liste findet der Server vielleicht nicht mehr. " +
                        "Sie lassen sich dann nicht neu laden.") },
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
                SwitchRow("Lautstärke angleichen", "Alle Titel klingen etwa gleich laut. Der Server misst dafür jeden Titel einmal.",
                    normalize) { vm.setNormalize(it) }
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
                    DataSaver.OFF -> "Titel kommen immer in Originalqualität."
                    DataSaver.MOBILE -> "Über mobile Daten schickt der Server eine kleinere MP3, im WLAN das Original."
                    DataSaver.ALWAYS -> "Der Server schickt immer eine kleinere MP3."
                } + " Heruntergeladene Titel spielen immer in voller Qualität.")
                if (saver != DataSaver.OFF) {
                    Spacer(Modifier.height(14.dp))
                    Text("Qualität")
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
                        else -> "Update verfügbar: ORA Music ${release.versionName}"
                    },
                    Modifier.weight(1f).padding(horizontal = 12.dp),
                    color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.bodySmall,
                )
                if (passive) {
                    TextButton({ vm.dismissUpdate() }) { Text("Später") }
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
            ) { Text("Dieses Gerät") }
            SegmentedButton(
                selected = target == Target.SERVER, onClick = { vm.setTarget(Target.SERVER) },
                enabled = serverOk, shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = { Icon(Icons.Filled.Speaker, null, Modifier.size(18.dp)) },
            ) { Text("Server-Lautsprecher") }
        }
        if (!serverOk && info != null) {
            Text(
                "Server-Lautsprecher nicht verfügbar: ${info?.serverSpeaker?.reason ?: "keine Soundkarte"}",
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
    val connError by vm.connectionError.collectAsState()
    if (albums.isEmpty()) return when {
        loading -> CenterLoading()
        connError != null -> CenterMessage("Die Alben konnten nicht geladen werden.\nHeruntergeladene Musik findest du unter \"Listen\".")
        else -> CenterMessage("Noch keine Musik gefunden.\nLege Dateien in den Musikordner und lies die Bibliothek neu ein.",
            "Neu einlesen") { vm.rescan() }
    }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(albums, key = { it.id }, contentType = { "album" }) { a -> AlbumTile(vm, a) { onAlbum(a.id) } }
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
    if (d == null || d.path != path) return when {
        error != null -> CenterMessage(error ?: "", "Zum Musikordner") { onFolder("") }
        connError != null -> CenterMessage("Der Ordner konnte nicht geladen werden.", "Erneut laden") { vm.openFolder(path) }
        else -> CenterLoading()
    }
    if (d.folders.isEmpty() && d.tracks.isEmpty()) return CenterMessage("Dieser Ordner enthält keine Musik.")
    LazyColumn {
        item(contentType = "header") {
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
                            "Neue Titel kommen beim nächsten Abgleich automatisch dazu.") { vm.pinFolder(d) }
                }
            }
        }
        if (d.folders.isNotEmpty() && d.tracks.isNotEmpty()) item(contentType = "section") { SectionTitle("Ordner") }
        items(d.folders, key = { "f:" + it.path }, contentType = { "folder" }) { f -> FolderRow(vm, f) { onFolder(f.path) } }
        if (d.folders.isNotEmpty() && d.tracks.isNotEmpty()) item(contentType = "section") { SectionTitle("Titel") }
        itemsIndexed(d.tracks, key = { _, t -> t.id }, contentType = { _, _ -> "track" }) { i, t -> TrackRow(vm, t, showAlbum = true) { vm.playTracks(d.tracks, i) } }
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
                    .heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 6.dp),
            )
        }
    }
}

@Composable
fun FolderRow(vm: MainViewModel, f: Folder, onClick: () -> Unit) {
    ListItem(
        content = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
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
            CoverBadge { Icon(Icons.Filled.Folder, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary) }
        }
    }
}

/** Kleines Abzeichen unten links auf einem Cover. */
@Composable
private fun BoxScope.CoverBadge(content: @Composable () -> Unit) {
    Box(Modifier.align(Alignment.BottomStart).padding(3.dp).clip(RoundedCornerShape(4.dp))
        .background(Color.Black.copy(alpha = 0.6f)).padding(2.dp)) { content() }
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
fun AlbumScreen(vm: MainViewModel, albumId: String, onClosed: () -> Unit) {
    LaunchedEffect(albumId) { vm.openAlbum(albumId) }
    val detail by vm.albumDetail.collectAsState()
    val error by vm.albumError.collectAsState()
    val connError by vm.connectionError.collectAsState()
    val d = detail
    if (d == null || d.album.id != albumId) return when {
        error != null -> CenterMessage(error ?: "", "Zu den Alben", onClosed)
        connError != null -> CenterMessage("Das Album konnte nicht geladen werden.", "Erneut laden") { vm.openAlbum(albumId) }
        else -> CenterLoading()
    }
    LazyColumn {
        item(contentType = "header") {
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
        itemsIndexed(d.tracks, key = { _, t -> t.id }, contentType = { _, _ -> "track" }) { i, t -> TrackRow(vm, t, showAlbum = false) { vm.playTracks(d.tracks, i) } }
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
        text = { Text(removePinText(pin)) },
        confirmButton = { TextButton({ remove = false; vm.unpin(key) }) { Text("Entfernen") } },
        dismissButton = { TextButton({ remove = false }) { Text("Abbrechen") } },
    )
}

/** Rueckfrage vor dem Entfernen: findet der Server die Liste nicht mehr, ist die Kopie auf dem Handy vielleicht die letzte. */
fun removePinText(pin: Pin?): String = "\"${pin?.title.orEmpty()}\" wird vom Handy gelöscht. " +
    if (pin?.missing == true) "Der Server findet diese Liste nicht mehr. Die Titel lassen sich danach vielleicht nicht neu laden."
    else "Auf dem Server bleibt alles erhalten."

/** Eintrag im Titel-Menue (drei Punkte). */
data class TrackAction(val label: String, val icon: ImageVector, val enabled: Boolean = true, val run: () -> Unit)

/**
 * Titelzeile mit Cover, Nummer [leading], Herz (Favorit) und Menue "Zur Playlist hinzufuegen".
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
    val marks = LocalTrackMarks.current
    val fav by remember(marks, t.id) { derivedStateOf { t.id in marks.favorites.value } }
    val onPhone by remember(marks, t.id) { derivedStateOf { t.id in marks.downloaded.value } }
    val current by remember(marks, t.id) { derivedStateOf { t.id == marks.current.value } }
    var menu by remember { mutableStateOf(false) }
    var addDialog by remember { mutableStateOf(false) }
    ListItem(
        content = {
            Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (current) MaterialTheme.colorScheme.primary else Color.Unspecified,
                fontWeight = if (current) FontWeight.SemiBold else null)
        },
        supportingContent = {
            Text(listOfNotNull(t.artist, if (showAlbum) t.album else null, formatMs(t.durationMs ?: 0)).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Cover(vm, vm.cover(t.coverUrl), Modifier.fillMaxSize())
                if (current) Box(
                    Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.6f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.GraphicEq, "Aktueller Titel", tint = MaterialTheme.colorScheme.primary) }
                else if (leading != null) CoverBadge {
                    Text(leading, Modifier.padding(horizontal = 2.dp), color = Color.White, maxLines = 1,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (onPhone) Icon(Icons.Filled.DownloadDone, "Auf dem Handy", Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton({ vm.toggleFavorite(t.id) }) {
                    Icon(
                        if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        if (fav) "Aus Favoriten entfernen" else "Zu Favoriten",
                        tint = if (fav) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    )
                }
                Box {
                    IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "Weitere Aktionen für \"${t.title}\"") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Zur Playlist hinzufügen") },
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
        title = { Text("Zur Playlist hinzufügen") },
        text = {
            Column {
                LazyColumn(Modifier.fillMaxWidth().height(if (lists.isEmpty()) 0.dp else 220.dp)) {
                    items(lists, key = { it.id }) { pl ->
                        ListItem(
                            content = { Text(pl.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                content = { Text("Favoriten", fontWeight = FontWeight.SemiBold) },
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
            Text("Noch keine Playlists. Lege eine an oder wähle im Menü eines Titels (drei Punkte) \"Zur Playlist hinzufügen\".",
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(lists, key = { it.id }, contentType = { "playlist" }) { pl -> PlaylistRow(vm, pl) { onOpen(pl.id) } }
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
        if (index.pins.isEmpty() && index.unassigned.isEmpty()) {
            Text("Noch nichts heruntergeladen. Tippe in den Favoriten, einer Playlist, einem Album oder Ordner auf " +
                "\"Herunterladen\" – dann läuft die Musik auch ohne Netz, z. B. im Auto.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val pins = remember(index.pins) { index.pins.entries.sortedBy { it.value.title.lowercase() } }
        pins.forEach { (key, pin) ->
            val total = pin.trackIds.size
            val ok = remember(pin, done) { pin.trackIds.count { it in done } }
            val cover = remember(pin, index.tracks) { index.coverOf(pin) }
            val target: (() -> Unit)? = when {
                key == OfflineKeys.FAVORITES -> { { onOpen(FAVORITES_KEY) } }
                OfflineKeys.playlistId(key) != null -> { { onOpen(OfflineKeys.playlistId(key)!!) } }
                else -> null
            }
            ListItem(
                content = { Text(pin.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
                supportingContent = {
                    Column {
                        Text(listOfNotNull(pin.subtitle, if (ok >= total) countLabel(total) else "$ok von $total Titeln")
                            .joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (pin.missing) Text("Am Server nicht gefunden, bleibt auf dem Handy")
                        else if (ok < total) LinearProgressIndicator(
                            progress = { if (total == 0) 0f else ok.toFloat() / total },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                },
                leadingContent = {
                    Box(Modifier.size(48.dp)) {
                        Cover(vm, vm.cover(cover), Modifier.fillMaxSize())
                        CoverBadge {
                            Icon(if (ok >= total) Icons.Filled.DownloadDone else Icons.Filled.Download, null, Modifier.size(14.dp),
                                tint = if (ok >= total) MaterialTheme.colorScheme.primary else Color.White)
                        }
                    }
                },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ vm.playPin(key) }, enabled = ok > 0) { Icon(Icons.Filled.PlayArrow, "\"${pin.title}\" abspielen") }
                        IconButton({ remove = key }) { Icon(Icons.Filled.Delete, "Download \"${pin.title}\" entfernen") }
                    }
                },
                modifier = if (target != null) Modifier.clickable(onClick = target) else Modifier,
            )
        }
        if (index.unassigned.isNotEmpty()) ListItem(
            content = { Text("Ohne Liste", fontWeight = FontWeight.SemiBold) },
            supportingContent = { Text("${countLabel(index.unassigned.size)} · bleiben, bis du sie löschst") },
            leadingContent = { Icon(Icons.Filled.MusicNote, null) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
            modifier = Modifier.clickable { onOpen(ORPHANS_KEY) },
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            if (index.pins.isNotEmpty() || index.unassigned.isNotEmpty()) {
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
            Spacer(Modifier.height(4.dp))
            SwitchRow("Nur im WLAN laden", "Spart mobiles Datenvolumen", wifiOnly) { vm.setWifiOnly(it) }
        }
    }
    remove?.let { key ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("Download entfernen?") },
            text = { Text(removePinText(index.pins[key])) },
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
        content = { Text(pl.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) },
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
    if (favs.isEmpty()) return CenterMessage("Noch keine Favoriten.\nTippe bei einem Titel auf das Herz.")
    LazyColumn {
        item(contentType = "header") {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(countLabel(favs.size), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                DownloadToggle(vm, OfflineKeys.FAVORITES) { vm.pinFavorites() }
                Button({ vm.playTracks(favs, 0) }) { Icon(Icons.Filled.PlayArrow, null); Text("Abspielen") }
            }
        }
        itemsIndexed(favs, key = { _, t -> t.id }, contentType = { _, _ -> "track" }) { i, t ->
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
    if (d == null || d.playlist.id != id) return when {
        error != null -> CenterMessage(error ?: "", "Zur Übersicht", onClosed)
        connError != null -> CenterMessage("Die Playlist konnte nicht geladen werden.", "Erneut laden") { vm.openPlaylist(id) }
        else -> CenterLoading()
    }
    LazyColumn {
        item(contentType = "header") {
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
                    IconButton({ delete = true }) { Icon(Icons.Filled.Delete, "Playlist löschen") }
                }
            }
        }
        if (d.tracks.isEmpty()) item {
            Text("Diese Playlist ist leer. Wähle im Menü eines Titels (drei Punkte) \"Zur Playlist hinzufügen\".",
                Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        itemsIndexed(d.tracks, key = { i, t -> "${t.position ?: i}:${t.id}" }, contentType = { _, _ -> "track" }) { i, t ->
            val pos = t.position ?: i
            TrackRow(
                vm, t, showAlbum = true, leading = "${i + 1}",
                actions = listOf(
                    TrackAction("Nach oben", Icons.Filled.ArrowUpward, enabled = !d.offline && i > 0) { vm.movePlaylistTrack(id, pos, d.positionAt(i - 1)) },
                    TrackAction("Nach unten", Icons.Filled.ArrowDownward, enabled = !d.offline && i < d.tracks.lastIndex) { vm.movePlaylistTrack(id, pos, d.positionAt(i + 1)) },
                    TrackAction("Aus Playlist entfernen", Icons.Filled.Close, enabled = !d.offline) { vm.removeFromPlaylist(id, pos) },
                ),
            ) { vm.playTracks(d.tracks, i) }
        }
    }
    if (rename) NameDialog("Playlist umbenennen", d.playlist.name, "Speichern", { rename = false }) { vm.renamePlaylist(id, it) }
    if (delete) AlertDialog(
        onDismissRequest = { delete = false },
        title = { Text("Playlist löschen?") },
        text = { Text("\"${d.playlist.name}\" wird gelöscht. Die Musikdateien bleiben erhalten.") },
        confirmButton = { TextButton({ delete = false; vm.deletePlaylist(id); onClosed() }) { Text("Löschen") } },
        dismissButton = { TextButton({ delete = false }) { Text("Abbrechen") } },
    )
}

// ======================= Suche =======================

@Composable
fun SearchScreen(vm: MainViewModel, onAlbum: (String) -> Unit) {
    var q by rememberSaveable { mutableStateOf("") }
    val res by vm.search.collectAsState()
    val searching by vm.searching.collectAsState()
    val searchError by vm.searchError.collectAsState()
    val offline by vm.offlineMode.collectAsState()
    val focus = LocalFocusManager.current
    LaunchedEffect(q) { kotlinx.coroutines.delay(300); vm.search(q) }
    Column {
        OutlinedTextField(
            q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            placeholder = { Text("Titel, Interpret oder Album") }, singleLine = true,
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = if (q.isEmpty()) null else {
                { IconButton({ q = "" }) { Icon(Icons.Filled.Close, "Suchtext löschen") } }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.search(q); focus.clearFocus() }),
        )
        // Feste Hoehe, damit die Treffer beim Tippen nicht springen
        Box(Modifier.fillMaxWidth().height(4.dp).padding(horizontal = 16.dp)) {
            if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if (offline && q.isNotBlank()) Text(
            "Kein Server erreichbar: gesucht wird nur in deinen Downloads.",
            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        searchError?.let { return@Column CenterMessage(it, "Erneut versuchen") { vm.search(q) } }
        val r = res
        LazyColumn {
            if (r != null && r.albums.isNotEmpty()) {
                item(contentType = "section") { SectionTitle("Alben") }
                items(r.albums, key = { "a" + it.id }, contentType = { "album" }) { a ->
                    ListItem(
                        content = { Text(a.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(a.artist ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Cover(vm, vm.cover(a.coverUrl), Modifier.size(48.dp)) },
                        modifier = Modifier.clickable { onAlbum(a.id) },
                    )
                }
            }
            if (r != null && r.tracks.isNotEmpty()) {
                item(contentType = "section") { SectionTitle("Titel") }
                itemsIndexed(r.tracks, key = { _, t -> "t" + t.id }, contentType = { _, _ -> "track" }) { i, t -> TrackRow(vm, t, showAlbum = true) { vm.playTracks(r.tracks, i) } }
            }
            if (r != null && !searching && r.albums.isEmpty() && r.tracks.isEmpty()) item {
                Text("Nichts gefunden. Prüfe die Schreibweise oder suche nach einem Teil des Namens.", Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
fun SectionTitle(t: String) =
    Text(t, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp))

// ======================= Player =======================

/** Aktueller Titel ohne laufende Position: sonst zeichnete sich der ganze Player bei jeder Abfrage neu. */
@Composable
fun rememberNowPlaying(vm: MainViewModel): NowPlaying {
    val target = vm.target.collectAsState()
    val local = vm.local.collectAsState()
    val server = vm.server.collectAsState()
    val np by remember(vm) {
        derivedStateOf { (if (target.value == Target.SERVER) server.value else local.value).copy(positionMs = 0) }
    }
    return np
}

@Composable
fun MiniPlayer(vm: MainViewModel, onOpen: () -> Unit) {
    val np = rememberNowPlaying(vm)
    val target by vm.target.collectAsState()
    if (np.title == null) return
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Player öffnen", onClick = onOpen)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(vm, np.coverUrl, Modifier.size(44.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(np.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(
                    (if (target == Target.SERVER) "Server-Lautsprecher" else "Dieses Gerät") + (np.artist?.let { " · $it" } ?: ""),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton({ vm.togglePlay() }) {
                Icon(if (np.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (np.isPlaying) "Pause" else "Abspielen")
            }
            IconButton({ vm.next() }) { Icon(Icons.Filled.SkipNext, "Nächster Titel") }
        }
    }
}

@Composable
fun PlayerScreen(vm: MainViewModel) {
    val np = rememberNowPlaying(vm)
    val target by vm.target.collectAsState()
    val window = LocalWindowInfo.current.containerSize
    if (window.width > window.height) {
        // Quer: Cover links, Bedienung rechts (scrollt, wenn die Hoehe nicht reicht)
        Row(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(0.4f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Cover(vm, np.coverUrl, Modifier.aspectRatio(1f))
            }
            Column(
                Modifier.weight(0.6f).padding(start = 24.dp).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PlayerTarget(target)
                PlayerControls(vm, np, target)
            }
        }
    } else Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PlayerTarget(target)
        Spacer(Modifier.height(12.dp))
        Cover(vm, np.coverUrl, Modifier.widthIn(max = 420.dp).fillMaxWidth(0.8f).aspectRatio(1f))
        Spacer(Modifier.height(16.dp))
        PlayerControls(vm, np, target)
    }
}

@Composable
private fun PlayerTarget(target: Target) {
    Text(
        if (target == Target.SERVER) "Spielt auf: Server-Lautsprecher" else "Spielt auf: diesem Gerät",
        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
    )
}

/** Titel, Fehler, Position und Tasten. */
@Composable
private fun PlayerControls(vm: MainViewModel, np: NowPlaying, target: Target) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val trackId = np.trackId
        val marks = LocalTrackMarks.current
        val fav by remember(marks, trackId) { derivedStateOf { trackId != null && trackId in marks.favorites.value } }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(48.dp))
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(np.title ?: "Nichts ausgewählt", style = MaterialTheme.typography.titleLarge, maxLines = 2,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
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
        PositionBar(vm, np.title != null, np.durationMs)
        Spacer(Modifier.height(8.dp))
        val active = MaterialTheme.colorScheme.primary
        val inactive = MaterialTheme.colorScheme.onSurfaceVariant
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            IconToggleButton(np.shuffle, { vm.toggleShuffle() }) {
                Icon(Icons.Filled.Shuffle, "Zufallswiedergabe", tint = if (np.shuffle) active else inactive)
            }
            IconButton({ vm.previous() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipPrevious, "Vorheriger Titel", Modifier.size(36.dp)) }
            FilledIconButton({ vm.togglePlay() }, Modifier.size(76.dp), colors = IconButtonDefaults.filledIconButtonColors()) {
                if (np.isBuffering) CircularProgressIndicator(Modifier.size(32.dp).semantics { contentDescription = "Lädt" }, color = MaterialTheme.colorScheme.onPrimary)
                else Icon(if (np.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (np.isPlaying) "Pause" else "Abspielen", Modifier.size(44.dp))
            }
            IconButton({ vm.next() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipNext, "Nächster Titel", Modifier.size(36.dp)) }
            IconButton({ vm.cycleRepeat() }, Modifier.semantics {
                stateDescription = when (np.repeat) { "all" -> "alle Titel"; "one" -> "dieser Titel"; else -> "aus" }
            }) {
                Icon(
                    if (np.repeat == "one") Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    "Wiederholen",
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

/** Regler und Zeiten. Nur dieser Teil liest die laufende Position. */
@Composable
private fun PositionBar(vm: MainViewModel, enabled: Boolean, durationMs: Long) {
    val target by vm.target.collectAsState()
    val local by vm.local.collectAsState()
    val server by vm.server.collectAsState()
    val position = (if (target == Target.SERVER) server else local).positionMs
    var dragging by remember { mutableStateOf(false) }
    val dur = durationMs.coerceAtLeast(1)
    val fraction = (position.toFloat() / dur).coerceIn(0f, 1f)
    val slider = remember { SliderState(fraction) }
    if (!dragging) SideEffect { slider.value = fraction }
    val shown = if (dragging) (slider.value * dur).toLong() else position
    Slider(
        state = slider,
        onValueChange = { dragging = true; slider.value = it },
        onValueChangeFinished = { vm.seekTo((slider.value * dur).toLong()); dragging = false },
        enabled = enabled && durationMs > 0,
        modifier = Modifier.semantics {
            contentDescription = "Position im Titel"
            stateDescription = "${formatMs(shown)} von ${formatMs(durationMs)}"
        },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatMs(shown), style = MaterialTheme.typography.bodySmall)
        Text(formatMs(durationMs), style = MaterialTheme.typography.bodySmall)
    }
}

fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}
