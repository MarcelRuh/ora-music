package app.oramusic.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.GraphicEq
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

enum class Tab(val label: String, val icon: ImageVector) {
    FOLDERS("Ordner", Icons.Filled.Folder),
    ALBUMS("Alben", Icons.Filled.Album),
    SEARCH("Suche", Icons.Filled.Search),
    PLAYER("Player", Icons.Filled.MusicNote),
    SPOTIFY("Spotify", Icons.Filled.GraphicEq),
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
    val connError by vm.connectionError.collectAsState()
    val inFolder = tab == Tab.FOLDERS && folderPath.isNotEmpty()
    val inAlbum = tab == Tab.ALBUMS && openAlbum != null
    val canGoBack = inAlbum || inFolder
    val goBack = {
        if (inAlbum) openAlbum = null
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
                    if (tab == Tab.SPOTIFY) {
                        val spotify = (LocalContext.current.applicationContext as app.oramusic.OraApp).spotify
                        IconButton({ spotify.home() }) { Icon(Icons.Filled.Home, "Spotify-Startseite") }
                        IconButton({ spotify.reload() }) { Icon(Icons.Filled.Refresh, "Spotify neu laden") }
                    }
                    IconButton({ vm.logout() }) { Icon(Icons.AutoMirrored.Filled.Logout, "Abmelden") }
                },
            )
        },
        bottomBar = {
            Column {
                if (tab != Tab.PLAYER && tab != Tab.SPOTIFY) MiniPlayer(vm) { onTab(Tab.PLAYER) }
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
            if (tab != Tab.SPOTIFY) {
                connError?.let { ConnectionBanner(it) { vm.refreshAll() } }
                TargetSelector(vm)
            }
            when (tab) {
                Tab.FOLDERS -> FolderScreen(vm, folderPath) { folderPath = it }
                Tab.ALBUMS -> if (openAlbum != null) AlbumScreen(vm, openAlbum!!) else LibraryScreen(vm) { openAlbum = it }
                Tab.SEARCH -> SearchScreen(vm) { openAlbum = it; onTab(Tab.ALBUMS) }
                Tab.PLAYER -> PlayerScreen(vm)
                Tab.SPOTIFY -> SpotifyScreen()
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
            }
        }
        if (d.folders.isNotEmpty() && d.tracks.isNotEmpty()) item { SectionTitle("Ordner") }
        items(d.folders, key = { "f:" + it.path }) { f -> FolderRow(vm, f) { onFolder(f.path) } }
        if (d.folders.isNotEmpty() && d.tracks.isNotEmpty()) item { SectionTitle("Titel") }
        itemsIndexed(d.tracks, key = { _, t -> t.id }) { i, t -> TrackRow(t, showAlbum = true) { vm.playTracks(d.tracks, i) } }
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
                }
            }
        }
        itemsIndexed(d.tracks, key = { _, t -> t.id }) { i, t -> TrackRow(t, showAlbum = false) { vm.playTracks(d.tracks, i) } }
    }
}

@Composable
fun TrackRow(t: Track, showAlbum: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(listOfNotNull(t.artist, if (showAlbum) t.album else null).joinToString(" · "),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingContent = { Text(t.trackNo?.toString() ?: "–", Modifier.width(28.dp)) },
        trailingContent = { Text(formatMs(t.durationMs ?: 0)) },
        modifier = Modifier.clickable(onClick = onClick),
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
                itemsIndexed(r.tracks, key = { _, t -> "t" + t.id }) { i, t -> TrackRow(t, showAlbum = true) { vm.playTracks(r.tracks, i) } }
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
        Text(np.title ?: "Nichts ausgewaehlt", style = MaterialTheme.typography.titleLarge, maxLines = 2)
        Text(listOfNotNull(np.artist, np.album).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)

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
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            IconButton({ vm.previous() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipPrevious, "Vorheriger Titel", Modifier.size(36.dp)) }
            FilledIconButton({ vm.togglePlay() }, Modifier.size(80.dp), colors = IconButtonDefaults.filledIconButtonColors()) {
                if (np.isBuffering) CircularProgressIndicator(Modifier.size(32.dp), color = MaterialTheme.colorScheme.onPrimary)
                else Icon(if (np.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    if (np.isPlaying) "Pause" else "Abspielen", Modifier.size(44.dp))
            }
            IconButton({ vm.next() }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipNext, "Naechster Titel", Modifier.size(36.dp)) }
        }
    }
}

fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}
