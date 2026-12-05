package app.oramusic.ui

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Logout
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

enum class Tab(val label: String, val icon: ImageVector) {
    LIBRARY("Bibliothek", Icons.Filled.LibraryMusic),
    SEARCH("Suche", Icons.Filled.Search),
    PLAYER("Player", Icons.Filled.MusicNote),
    SPOTIFY("Spotify", Icons.AutoMirrored.Filled.OpenInNew),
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
        Text("ora-music", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
        Text("Bei deinem Musik-Server anmelden", style = MaterialTheme.typography.bodyMedium)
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
fun MainScreen(vm: MainViewModel, tab: Tab, onTab: (Tab) -> Unit, actions: PlatformActions) {
    var openAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    val connError by vm.connectionError.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (tab == Tab.LIBRARY && openAlbum != null) "Album" else tab.label) },
                navigationIcon = {
                    if (tab == Tab.LIBRARY && openAlbum != null) {
                        IconButton({ openAlbum = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurueck") }
                    }
                },
                actions = {
                    if (tab == Tab.LIBRARY) IconButton({ vm.rescan() }) { Icon(Icons.Filled.Refresh, "Bibliothek neu einlesen") }
                    IconButton({ vm.logout() }) { Icon(Icons.Filled.Logout, "Abmelden") }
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
            connError?.let { ConnectionBanner(it) { vm.refreshAll() } }
            if (tab != Tab.SPOTIFY) TargetSelector(vm)
            when (tab) {
                Tab.LIBRARY -> if (openAlbum == null) LibraryScreen(vm) { openAlbum = it } else AlbumScreen(vm, openAlbum!!)
                Tab.SEARCH -> SearchScreen(vm) { openAlbum = it; onTab(Tab.LIBRARY) }
                Tab.PLAYER -> PlayerScreen(vm)
                Tab.SPOTIFY -> SpotifyScreen(vm, actions)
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

// ======================= Spotify =======================

/** Plattform-Aktionen, die eine Activity brauchen (Browser, Spotify-App). */
interface PlatformActions {
    fun openUrl(url: String)
    fun openSpotifyApp()
    val spotifyInstalled: Boolean
}

@Composable
fun SpotifyScreen(vm: MainViewModel, actions: PlatformActions) {
    DisposableEffect(Unit) { vm.setSpotifyVisible(true); onDispose { vm.setSpotifyVisible(false) } }
    val ui by vm.spotify.collectAsState()
    val st = ui.status

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(
                "ora-music steuert Spotify nur fern (offizielle Spotify Web API). Den Ton gibt immer ein Spotify-Geraet aus – " +
                    "die Spotify-App auf dem Handy, ein Lautsprecher oder ein PC mit Spotify. Lokale Musik und Spotify werden nicht gemischt.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        ui.message?.let { m ->
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null)
                        Text("Naechster Schritt: $m", Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        when {
            ui.loading && st == null -> item { CircularProgressIndicator() }
            st == null -> item { TextButton({ vm.refreshSpotify() }) { Text("Erneut versuchen") } }
            !st.configured -> item {
                Text("Spotify ist am Server nicht eingerichtet (ORA_SPOTIFY_CLIENT_ID fehlt). Bis dahin: offizielle Spotify-App nutzen.")
            }
            !st.connected -> item {
                Button({ vm.spotifyAuthorize(actions::openUrl) }, Modifier.fillMaxWidth()) { Text("Mit Spotify verbinden") }
                Text("Oeffnet die Spotify-Anmeldung im Browser; danach geht es automatisch zurueck in die App. " +
                    "Fernsteuerung erfordert Spotify Premium.", style = MaterialTheme.typography.bodySmall)
            }
            else -> {
                val pb = ui.playback
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                when {
                                    pb?.device != null && pb.isPlaying ->
                                        "Hoerbar auf: ${pb.device.name}${pb.device.type?.let { " ($it)" } ?: ""}"
                                    pb?.device != null -> "Pausiert auf: ${pb.device.name} – nichts zu hoeren"
                                    else -> "Gerade spielt kein Spotify-Geraet"
                                },
                                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
                            )
                            if (pb?.track != null) {
                                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Cover(vm, pb.track.imageUrl, Modifier.size(64.dp))
                                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                        Text(pb.track.name ?: "", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(listOfNotNull(pb.track.artists.joinToString(", ").ifBlank { null }, pb.track.album).joinToString(" · "),
                                            style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.Center) {
                                IconButton({ vm.spotifyCommand("previous") }) { Icon(Icons.Filled.SkipPrevious, "Vorheriger Titel (Spotify)") }
                                FilledIconButton({ vm.spotifyCommand("toggle") }) {
                                    Icon(if (pb?.isPlaying == true) Icons.Filled.Pause else Icons.Filled.PlayArrow, "Spotify Play/Pause")
                                }
                                IconButton({ vm.spotifyCommand("next") }) { Icon(Icons.Filled.SkipNext, "Naechster Titel (Spotify)") }
                            }
                            Text("Konto: ${st.account?.displayName ?: "verbunden"}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                item { SectionTitle("Spotify-Geraete (Spotify Connect)") }
                if (ui.devices.isEmpty()) item {
                    Text("Kein Geraet gefunden. Spotify auf dem Handy, PC oder Lautsprecher oeffnen – dann erscheint es hier.",
                        style = MaterialTheme.typography.bodySmall)
                }
                items(ui.devices, key = { it.id ?: it.name }) { d ->
                    ListItem(
                        headlineContent = { Text(d.name) },
                        supportingContent = { Text((d.type ?: "") + when {
                            d.isActive && ui.playback?.isPlaying == true -> " · spielt gerade (hoerbar)"
                            d.isActive -> " · aktiv, pausiert"
                            else -> ""
                        }) },
                        leadingContent = { Icon(if (d.type == "Smartphone") Icons.Filled.Smartphone else Icons.Filled.Speaker, null) },
                        trailingContent = {
                            if (!d.isActive && d.id != null && !d.isRestricted) TextButton({ vm.spotifyTransfer(d.id) }) { Text("Hier abspielen") }
                        },
                    )
                }
                item {
                    Text(
                        "Server-Lautsprecher als Spotify-Ziel: erscheint hier nur, wenn am Server ein offizieller Spotify-Client " +
                            "(Spotify-Desktop-App) laeuft. Details in der Anleitung.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                item { TextButton({ vm.spotifyDisconnect() }) { Text("Spotify-Verbindung trennen") } }
            }
        }
        item { HorizontalDivider() }
        item {
            OutlinedButton({ actions.openSpotifyApp() }, Modifier.fillMaxWidth()) {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, null)
                Text(if (actions.spotifyInstalled) "  Wechsel zur Spotify-App" else "  Spotify-App installieren")
            }
            Text(
                "Wechsel zur offiziellen Spotify-App: dort suchen und abspielen, Ton auf dem Handy. " +
                    "Im Auto: den eigenen Spotify-Eintrag in Android Auto nutzen – ora-music zeigt im Auto nur deine lokale Musik.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
