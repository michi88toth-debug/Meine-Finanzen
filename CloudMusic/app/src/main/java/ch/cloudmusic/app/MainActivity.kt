package ch.cloudmusic.app

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import org.json.JSONArray

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val crashFile = getFileStreamPath("cloudmusic_crashlog.txt")
        val crashText = try { if (crashFile.exists()) crashFile.readText() else null } catch (_: Exception) { null }
        if (!crashText.isNullOrBlank()) {
            setContent { CrashReportScreen(crashText) }
        } else {
            setContent { PlayerScreen() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}

@Composable
fun PlayerScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val oneDrive = remember { OneDriveClient(ctx) }
    var songs by remember { mutableStateOf(listOf<Uri>()) }
    var names by remember { mutableStateOf(listOf<String>()) }
    var cloudTracks by remember { mutableStateOf(listOf<CloudTrack>()) }
    var folders by remember { mutableStateOf(listOf<OneDriveClient.CloudFolder>()) }
    var folderDialog by remember { mutableStateOf(false) }
    var folderStack by remember { mutableStateOf(listOf<Pair<String?, String>>()) }
    var status by remember { mutableStateOf("Verbinde OneDrive oder öffne einzelne Musikdateien.") }
    var current by remember { mutableStateOf("Noch kein Song ausgewählt") }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var busy by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isPlaying by remember { mutableStateOf(false) }
    var shuffleEnabled by remember { mutableStateOf(false) }
    var repeatMode by remember { mutableIntStateOf(0) }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    var showArtistAlbums by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var continueArtist by remember { mutableStateOf(ctx.getSharedPreferences("cm_settings", 0).getBoolean("continue_artist", false)) }
    var audiobookMode by remember { mutableStateOf(false) }
    var homeTab by remember { mutableIntStateOf(0) }
    var showExpandedPlayer by remember { mutableStateOf(false) }
    var audiobookTracks by remember { mutableStateOf(listOf<CloudTrack>()) }
    var audiobookBusy by remember { mutableStateOf(false) }
    var folderTargetAudiobook by remember { mutableStateOf(false) }
    var audiobookController by remember { mutableStateOf<MediaController?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var sleepMinutes by remember { mutableIntStateOf(45) }
    var rewindMinutes by remember { mutableIntStateOf(5) }
    var showResumePrompt by remember { mutableStateOf(false) }
    var selectedAudiobookAlbum by remember { mutableStateOf<String?>(null) }
    var scanNotice by remember { mutableStateOf<String?>(null) }
    var playlists by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var selectedTrackIds by remember { mutableStateOf(setOf<String>()) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    var activePlaylist by remember { mutableStateOf<String?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        future.addListener({
            try { controller = future.get() } catch (_: Exception) { status = "Player-Dienst konnte nicht gestartet werden." }
        }, MoreExecutors.directExecutor())
        onDispose { controller?.release() }
    }
    DisposableEffect(Unit) {
        val token = SessionToken(ctx, ComponentName(ctx, AudiobookPlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        future.addListener({
            try { audiobookController = future.get() } catch (_: Exception) { status = "Hörbuchplayer konnte nicht gestartet werden." }
        }, MoreExecutors.directExecutor())
        onDispose { audiobookController?.release() }
    }

    fun addUris(uris: List<Uri>) {
        val merged = songs.zip(names).toMutableList()
        var added = 0
        uris.forEach { uri ->
            try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            if (merged.none { it.first == uri }) {
                val name = DocumentFile.fromSingleUri(ctx, uri)?.name ?: uri.lastPathSegment ?: "Musikdatei"
                merged.add(uri to name); added++
            }
        }
        songs = merged.map { it.first }; names = merged.map { it.second }
        ctx.getSharedPreferences("cm", 0).edit().putStringSet("song_uris", songs.map { it.toString() }.toSet()).apply()
        status = if (added > 0) "$added lokale Titel hinzugefügt." else "Diese Titel sind bereits in der Liste."
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addUris(uris)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let {
            try { ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            val found = mutableListOf<Uri>()
            val root = DocumentFile.fromTreeUri(ctx, it)
            fun walk(dir: DocumentFile) {
                dir.listFiles().forEach { file ->
                    if (file.isDirectory) walk(file)
                    else if ((file.name ?: "").substringAfterLast('.', "").lowercase() in listOf("mp3","m4a","flac","ogg","wav","aac","opus")) found.add(file.uri)
                }
            }
            if (root != null) try { walk(root); addUris(found) } catch (_: Exception) { status = "Ordner konnte nicht vollständig gelesen werden." }
        }
    }

    LaunchedEffect(Unit) {
        val saved = ctx.getSharedPreferences("cm", 0).getStringSet("song_uris", emptySet()).orEmpty()
        val restored = saved.mapNotNull { raw ->
            try { val uri = Uri.parse(raw); uri to (DocumentFile.fromSingleUri(ctx, uri)?.name ?: uri.lastPathSegment ?: "Musikdatei") }
            catch (_: Exception) { null }
        }
        songs = restored.map { it.first }; names = restored.map { it.second }
        try {
            val raw = ctx.getSharedPreferences("cm_playlists", 0).getString("items", "[]") ?: "[]"
            val arr = JSONArray(raw)
            playlists = (0 until arr.length()).associate { i ->
                val item = arr.getJSONObject(i); val ids = item.getJSONArray("ids")
                item.getString("name") to (0 until ids.length()).map { ids.getString(it) }
            }
        } catch (_: Exception) { playlists = emptyMap() }
    }
    
    LaunchedEffect(busy) {
        if (!busy) return@LaunchedEffect
        val scanPrefs = ctx.getSharedPreferences("cm_scan", 0)
        while (true) {
            val running = scanPrefs.getBoolean("running", false)
            val finished = scanPrefs.getBoolean("finished", false)
            val scanStatus = scanPrefs.getString("status", null)
            if (!scanStatus.isNullOrBlank()) status = scanStatus
            if (finished) {
                try {
                    val json = ctx.openFileInput("cloudmusic_tracks.json").bufferedReader().use { it.readText() }
                    val array = JSONArray(json)
                    cloudTracks = (0 until array.length()).map { i ->
                        val item = array.getJSONObject(i)
                        CloudTrack(item.getString("id"), item.getString("name"), item.getString("url"))
                    }
                    status = cloudTracks.size.toString() + " Titel geladen."
                    scanNotice = "OneDrive-Import abgeschlossen: ${cloudTracks.size} Musiktitel wurden geladen."
                    selectedTrackIds = emptySet()
                } catch (e: Exception) {
                    status = "Bibliothek konnte nicht geöffnet werden: " + (e.message ?: "")
                    scanNotice = "OneDrive-Import fehlgeschlagen: " + (e.message ?: "Bibliothek konnte nicht gelesen werden.")
                }
                busy = false
                break
            }
            if (!running && !finished) {
                scanNotice = "OneDrive-Import fehlgeschlagen: " + (scanStatus ?: "Unbekannter Fehler beim Laden.")
                busy = false; break
            }
            delay(1000)
        }
    }

    LaunchedEffect(Unit) {
        try {
            val file = ctx.getFileStreamPath("cloudmusic_audiobooks.json")
            if (file.exists()) {
                val array = JSONArray(file.readText())
                audiobookTracks = (0 until array.length()).map { i ->
                    val item = array.getJSONObject(i)
                    CloudTrack(item.getString("id"), item.getString("name"), item.getString("url"))
                }
            }
            showResumePrompt = ctx.getSharedPreferences("cm_audiobooks", 0).getBoolean("sleep_expired", false)
        } catch (_: Exception) { }
    }

    LaunchedEffect(audiobookBusy) {
        if (!audiobookBusy) return@LaunchedEffect
        val scanPrefs = ctx.getSharedPreferences("cm_audiobook_scan", 0)
        while (true) {
            val finished = scanPrefs.getBoolean("finished", false)
            val scanStatus = scanPrefs.getString("status", null)
            if (!scanStatus.isNullOrBlank()) status = scanStatus
            if (finished) {
                try {
                    val json = ctx.openFileInput("cloudmusic_audiobooks.json").bufferedReader().use { it.readText() }
                    val array = JSONArray(json)
                    audiobookTracks = (0 until array.length()).map { i ->
                        val item = array.getJSONObject(i)
                        CloudTrack(item.getString("id"), item.getString("name"), item.getString("url"))
                    }
                    status = audiobookTracks.size.toString() + " Hörbuchtitel geladen."
                    scanNotice = "Hörbuch-Import abgeschlossen: ${audiobookTracks.size} Titel wurden geladen."
                } catch (e: Exception) {
                    status = "Hörbuchbibliothek konnte nicht geöffnet werden: " + (e.message ?: "")
                    scanNotice = "Hörbuch-Import fehlgeschlagen: " + (e.message ?: "Bibliothek konnte nicht gelesen werden.")
                }
                audiobookBusy = false
                break
            }
            if (!scanPrefs.getBoolean("running", false) && !finished) {
                scanNotice = "Hörbuch-Import fehlgeschlagen: " + (scanStatus ?: "Unbekannter Fehler beim Laden.")
                audiobookBusy = false; break
            }
            delay(1000)
        }
    }

    LaunchedEffect(audiobookMode) {
        while (true) {
            val prefsName = if (audiobookMode) "cm_audiobooks" else "cm_sleep"
            if (ctx.getSharedPreferences(prefsName, 0).getBoolean("sleep_expired", false)) showResumePrompt = true
            delay(1000)
        }
    }

    LaunchedEffect(controller) {
        while (true) { controller?.let { isPlaying = it.isPlaying; shuffleEnabled = it.shuffleModeEnabled; repeatMode = it.repeatMode }; delay(500) }
    }

    fun openOneDriveFolderPicker() {
        folderTargetAudiobook = audiobookMode
        scope.launch {
            if (busy || audiobookBusy) return@launch
            try {
                if (!ctx.getSharedPreferences("cm_onedrive", 0).contains("refresh_token")) {
                    status = "Microsoft-Anmeldung wird geöffnet …"
                    oneDrive.signIn()
                }
                status = "OneDrive-Ordner werden geladen …"
                folderStack = listOf(null to "OneDrive")
                folders = oneDrive.listFolders()
                folderDialog = true
                status = "Bitte den Ordner für " + (if (audiobookMode) "Hörbücher" else "Musik") + " auswählen."
            } catch (e: Exception) {
                status = "OneDrive-Verbindung fehlgeschlagen: " + (e.message ?: e.javaClass.simpleName)
                scanNotice = status
            }
        }
    }

    fun rescanSavedLibrary(isAudiobook: Boolean) {
        val prefsName = if (isAudiobook) "cm_audiobook_library" else "cm_music_library"
        val saved = ctx.getSharedPreferences(prefsName, 0)
        val folderId = saved.getString("folder_id", null)
        val folderName = saved.getString("folder_name", "OneDrive") ?: "OneDrive"
        if (folderId.isNullOrBlank()) {
            status = "Bitte zuerst den OneDrive-Ordner auswählen."
            return
        }
        val scanPrefsName = if (isAudiobook) "cm_audiobook_scan" else "cm_scan"
        ctx.getSharedPreferences(scanPrefsName, 0).edit()
            .putBoolean("running", true).putBoolean("finished", false)
            .putInt("count", 0).putString("status", "Datenbank wird aktualisiert …").apply()
        if (isAudiobook) audiobookBusy = true else busy = true
        status = if (isAudiobook) "Hörbuchbibliothek wird aktualisiert …" else "Musikbibliothek wird aktualisiert …"
        val scanIntent = Intent(ctx, LibraryScanService::class.java).apply {
            action = LibraryScanService.ACTION_SCAN
            putExtra(LibraryScanService.EXTRA_FOLDER_ID, folderId)
            putExtra(LibraryScanService.EXTRA_FOLDER_NAME, folderName)
            putExtra(LibraryScanService.EXTRA_IS_AUDIOBOOK, isAudiobook)
        }
        try { ctx.startForegroundService(scanIntent) }
        catch (e: Exception) {
            if (isAudiobook) audiobookBusy = false else busy = false
            status = "Aktualisierung konnte nicht gestartet werden: " + (e.message ?: "")
        }
    }

    fun artistOf(track: CloudTrack): String {
        val parts = track.name.substringBeforeLast(" · ", "").split("/")
        return if (parts.size >= 2) parts[parts.size - 2] else parts.firstOrNull() ?: "Unbekannter Interpret"
    }
    fun albumOf(track: CloudTrack): String = track.name.substringBeforeLast(" · ", "").substringAfterLast("/")
    fun playArtistRandom(artist: String) {
        val matches = cloudTracks.filter { artistOf(it).equals(artist, true) }.shuffled()
        val player = controller ?: return
        val media = matches.map { track -> MediaItem.Builder().setUri(Uri.parse(track.streamUrl)).setMediaMetadata(MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artist).setAlbumTitle(albumOf(track)).build()).build() }
        player.setMediaItems(media); player.prepare(); player.play(); current = "Zufallswiedergabe · " + artist; selectedArtist = null
    }
    fun playArtistAlbum(artist: String, album: String) {
        val selected = cloudTracks.filter { artistOf(it).equals(artist, true) && albumOf(it).equals(album, true) }.sortedBy { it.name.lowercase() }
        val rest = if (continueArtist) cloudTracks.filter { artistOf(it).equals(artist, true) && !albumOf(it).equals(album, true) }.shuffled() else emptyList()
        val player = controller ?: return
        val media = (selected + rest).map { track -> MediaItem.Builder().setUri(Uri.parse(track.streamUrl)).setMediaMetadata(MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artist).setAlbumTitle(albumOf(track)).build()).build() }
        player.setMediaItems(media); player.prepare(); player.play(); current = album; selectedArtist = null; showArtistAlbums = false
    }
    fun playCloud(index: Int) {
        val player = controller ?: run { status = "Player startet noch."; return }
        val selectedTrack = cloudTracks[index]
        val artist = artistOf(selectedTrack)
        val queue = if (continueArtist) listOf(selectedTrack) + cloudTracks.filter { it.id != selectedTrack.id && artistOf(it).equals(artist, true) }.shuffled() else cloudTracks
        val media = queue.map { track ->
            val metadata = MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artistOf(track)).setAlbumTitle(albumOf(track)).build()
            MediaItem.Builder().setUri(Uri.parse(track.streamUrl)).setMediaMetadata(metadata).build()
        }
        player.setMediaItems(media, if (continueArtist) 0 else index, 0); player.prepare(); player.play()
        current = selectedTrack.name.substringAfterLast(" · ")
    }

    if (selectedArtist != null) { /* artist dialog follows below */ }
    if (showSettings) AlertDialog(onDismissRequest = { showSettings = false }, title = { Text("Einstellungen") }, text = { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Column(Modifier.weight(1f)) { Text("Interpret weiterspielen"); Text("Nach Album oder Titel weitere Songs dieses Interpreten zufällig abspielen.", style = MaterialTheme.typography.bodySmall, color = Color.Gray) }; Switch(checked = continueArtist, onCheckedChange = { continueArtist = it; ctx.getSharedPreferences("cm_settings", 0).edit().putBoolean("continue_artist", it).apply() }) } }, confirmButton = { TextButton(onClick = { showSettings = false }) { Text("Fertig") } })
    if (selectedArtist != null) {
        val artist = selectedArtist!!
        val albums = cloudTracks.filter { artistOf(it).equals(artist, true) }.map { albumOf(it) }.distinct().sortedBy { it.lowercase() }
        AlertDialog(onDismissRequest = { selectedArtist = null; showArtistAlbums = false }, title = { Text(artist) }, text = {
            Column {
                if (!showArtistAlbums) {
                    Text(cloudTracks.count { artistOf(it).equals(artist, true) }.toString() + " Titel · " + albums.size + " Alben", color = Color.Gray)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { playArtistRandom(artist) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Shuffle, null); Text("  Alle Titel zufällig abspielen") }
                    OutlinedButton(onClick = { showArtistAlbums = true }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Album, null); Text("  Diskographie anzeigen") }
                } else {
                    TextButton(onClick = { showArtistAlbums = false }) { Text("← Zurück") }
                    LazyColumn(Modifier.heightIn(max = 350.dp)) {
                        itemsIndexed(albums) { _, album ->
                            Row(Modifier.fillMaxWidth().clickable { playArtistAlbum(artist, album) }.padding(12.dp)) { Icon(Icons.Default.Album, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(10.dp)); Text(album, color = Color.White) }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = { selectedArtist = null; showArtistAlbums = false }) { Text("Schliessen") } })
    }
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF1ED760), background = Color(0xFF101411))) {

    if (showCreatePlaylist) {
        AlertDialog(onDismissRequest = { showCreatePlaylist = false }, title = { Text("Neue Playlist") }, text = {
            Column { Text("${selectedTrackIds.size} Titel ausgewählt"); OutlinedTextField(value = playlistName, onValueChange = { playlistName = it }, label = { Text("Playlistname") }, singleLine = true) }
        }, confirmButton = { TextButton(enabled = playlistName.isNotBlank(), onClick = {
            val name = playlistName.trim()
            if (name.isNotEmpty()) {
                playlists = playlists + (name to selectedTrackIds.toList())
                val arr = JSONArray()
                playlists.forEach { (title, ids) -> val idArray = JSONArray(); ids.forEach { idArray.put(it) }; arr.put(org.json.JSONObject().put("name", title).put("ids", idArray)) }
                ctx.getSharedPreferences("cm_playlists", 0).edit().putString("items", arr.toString()).apply()
                selectedTrackIds = emptySet(); showCreatePlaylist = false; status = "Playlist «$name» erstellt."
            }
        }) { Text("Erstellen") } }, dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Abbrechen") } })
    }
    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(if (audiobookMode) "Hörbuchbibliothek zurücksetzen?" else "Musikbibliothek zurücksetzen?") },
            text = { Text("Alle importierten Titel werden aus dieser Bibliothek entfernt. Die OneDrive-Ordnerauswahl bleibt gespeichert. Du musst die Bibliothek danach neu scannen.") },
            confirmButton = {
                TextButton(onClick = {
                    if (audiobookMode) {
                        ctx.deleteFile("cloudmusic_audiobooks.json")
                        audiobookTracks = emptyList()
                        selectedAudiobookAlbum = null
                    } else {
                        ctx.deleteFile("cloudmusic_tracks.json")
                        cloudTracks = emptyList()
                        selectedTrackIds = emptySet()
                        activePlaylist = null
                    }
                    showResetConfirm = false
                    status = "Bibliothek zurückgesetzt. Bitte «Datenbank aktualisieren» wählen oder den OneDrive-Ordner neu scannen."
                }) { Text("Zurücksetzen") }
            },
            dismissButton = { TextButton(onClick = { showResetConfirm = false }) { Text("Abbrechen") } }
        )
    }
    if (scanNotice != null) {
        AlertDialog(onDismissRequest = { scanNotice = null }, title = { Text(if (scanNotice!!.contains("fehlgeschlagen")) "Import fehlgeschlagen" else "Import abgeschlossen") }, text = { Text(scanNotice!!) }, confirmButton = { TextButton(onClick = { scanNotice = null }) { Text("OK") } })
    }
    if (showSleepTimer) {
        AlertDialog(
            onDismissRequest = { showSleepTimer = false },
            title = { Text("Sleeptimer") },
            text = {
                Column {
                    Text("Player nach $sleepMinutes Minuten anhalten")
                    Slider(value = sleepMinutes.toFloat(), onValueChange = { sleepMinutes = it.toInt().coerceIn(1, 720) }, valueRange = 1f..720f)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val service = if (audiobookMode) AudiobookPlaybackService::class.java else PlaybackService::class.java
                    ctx.startService(Intent(ctx, service).setAction(AudiobookPlaybackService.ACTION_START_TIMER).putExtra(AudiobookPlaybackService.EXTRA_MINUTES, sleepMinutes))
                    showSleepTimer = false
                    status = "Sleeptimer auf $sleepMinutes Minuten gestellt."
                }) { Text("Starten") }
            },
            dismissButton = { TextButton(onClick = { showSleepTimer = false }) { Text("Abbrechen") } }
        )
    }
    if (showResumePrompt) {
        val prefsName = if (audiobookMode) "cm_audiobooks" else "cm_sleep"
        AlertDialog(
            onDismissRequest = {
                ctx.getSharedPreferences(prefsName, 0).edit().putBoolean("sleep_expired", false).apply()
                showResumePrompt = false
            },
            title = { Text("Sleeptimer abgelaufen") },
            text = {
                Column {
                    Text("Möchtest du beim Fortsetzen etwas zurückspringen?")
                    Text("$rewindMinutes Minuten zurück")
                    Slider(value = rewindMinutes.toFloat(), onValueChange = { rewindMinutes = it.toInt().coerceIn(0, 60) }, valueRange = 0f..60f)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val active = if (audiobookMode) audiobookController else controller
                    active?.let { it.seekTo((it.currentPosition - rewindMinutes * 60_000L).coerceAtLeast(0L)) }
                    ctx.getSharedPreferences(prefsName, 0).edit().putBoolean("sleep_expired", false).apply()
                    showResumePrompt = false
                }) { Text("Bestätigen") }
            },
            dismissButton = {
                TextButton(onClick = {
                    ctx.getSharedPreferences(prefsName, 0).edit().putBoolean("sleep_expired", false).apply()
                    showResumePrompt = false
                }) { Text("Abbrechen") }
            }
        )
    }
        if (folderDialog) {
            AlertDialog(
                onDismissRequest = { folderDialog = false },
                title = { Text(folderStack.lastOrNull()?.second ?: "OneDrive") },
                text = {
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                        item {
                            if (folderStack.size > 1) {
                                Text("← Übergeordneter Ordner", modifier = Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        busy = true
                                        folderStack = folderStack.dropLast(1)
                                        val parent = folderStack.last()
                                        folders = oneDrive.listFolders(parent.first)
                                        busy = false
                                    }
                                }.padding(12.dp))
                            }
                        }
                        itemsIndexed(folders) { _, folder ->
                            Text("📁  ${folder.name}", modifier = Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    busy = true
                                    try {
                                        folderStack = folderStack + (folder.id to folder.name)
                                        folders = oneDrive.listFolders(folder.id)
                                    } catch (e: Exception) { status = e.message ?: "Ordner konnten nicht geladen werden." }
                                    finally { busy = false }
                                }
                            }.padding(12.dp))
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val selected = folderStack.lastOrNull()
                        if (selected != null && selected.first != null) {
                            folderDialog = false
                            if (folderTargetAudiobook) audiobookBusy = true else busy = true
                            status = if (folderTargetAudiobook) "Hörbuchbibliothek wird geladen …" else "Bibliothek wird im Hintergrund geladen …"
                            val libraryPrefsName = if (folderTargetAudiobook) "cm_audiobook_library" else "cm_music_library"
                            ctx.getSharedPreferences(libraryPrefsName, 0).edit()
                                .putString("folder_id", selected.first!!)
                                .putString("folder_name", selected.second).apply()
                            val scanPrefsName = if (folderTargetAudiobook) "cm_audiobook_scan" else "cm_scan"
                            ctx.getSharedPreferences(scanPrefsName, 0).edit()
                                .putBoolean("running", true).putBoolean("finished", false)
                                .putInt("count", 0).putString("status", "OneDrive-Scan wird gestartet …").apply()
                            val scanIntent = Intent(ctx, LibraryScanService::class.java).apply {
                                action = LibraryScanService.ACTION_SCAN
                                putExtra(LibraryScanService.EXTRA_FOLDER_ID, selected.first!!)
                                putExtra(LibraryScanService.EXTRA_FOLDER_NAME, selected.second)
                                putExtra(LibraryScanService.EXTRA_IS_AUDIOBOOK, folderTargetAudiobook)
                            }
                            try { ctx.startForegroundService(scanIntent) }
                            catch (e: Exception) {
                                if (folderTargetAudiobook) audiobookBusy = false else busy = false
                                status = "Hintergrundladen konnte nicht gestartet werden: " + (e.message ?: "")
                            }
                        } else { status = if (folderTargetAudiobook) "Bitte zuerst einen Hörbuchordner öffnen." else "Bitte zuerst einen Musikordner öffnen."; }
                    }) { Text("Diesen Ordner auswählen") }
                },
                dismissButton = { TextButton(onClick = { folderDialog = false }) { Text("Abbrechen") } }
            )
        }
        Scaffold(
            containerColor = Color(0xFF101411),
            bottomBar = {
                Column {
                    val miniTitle = if (audiobookMode) audiobookController?.mediaMetadata?.title?.toString() ?: "Noch kein Hörbuch" else current
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp).clickable { showExpandedPlayer = true }, color = Color(0xFF173F37), shape = RoundedCornerShape(18.dp)) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Surface(Modifier.size(46.dp), shape = RoundedCornerShape(10.dp), color = Color(0xFF285A4E)) {
                                Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Icon(if (audiobookMode) Icons.Default.Headphones else Icons.Default.MusicNote, null, tint = Color.White) }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(miniTitle, color = Color.White, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                                Text(if (audiobookMode) "Hörbuchplayer" else "CloudMusic", color = Color(0xFFB9D4CC), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { if (audiobookMode) audiobookController?.let { if (it.isPlaying) it.pause() else it.play() } else controller?.let { if (it.isPlaying) it.pause() else it.play() } }) {
                                Icon(if ((if (audiobookMode) audiobookController?.isPlaying else isPlaying) == true) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Color(0xFF1ED760))
                            }
                        }
                    }
                    NavigationBar(containerColor = Color(0xFF171F1A), contentColor = Color.White) {
                        NavigationBarItem(selected = homeTab == 0, onClick = { homeTab = 0 }, icon = { Icon(Icons.Default.Home, null) }, label = { Text("Start") })
                        NavigationBarItem(selected = homeTab == 1, onClick = { homeTab = 1 }, icon = { Icon(Icons.Default.Search, null) }, label = { Text("Suchen") })
                        NavigationBarItem(selected = homeTab == 2, onClick = { homeTab = 2 }, icon = { Icon(Icons.Default.LibraryMusic, null) }, label = { Text("Bibliothek") })
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column {
                        Text("CloudMusic", style = MaterialTheme.typography.headlineMedium, color = Color(0xFF1ED760))
                        Text(if (audiobookMode) "Deine Hörbücher. Deine Cloud." else "Deine Musik. Deine Cloud.", color = Color.LightGray)
                    }
                    Box {
                        TextButton(onClick = { menuExpanded = true }) { Text("Menü", color = Color.White) }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(text = { Text("Mit OneDrive verbinden") }, onClick = { menuExpanded = false; openOneDriveFolderPicker() })
                            DropdownMenuItem(text = { Text("Datenbank aktualisieren") }, onClick = { menuExpanded = false; rescanSavedLibrary(audiobookMode) })
                            if (!audiobookMode) DropdownMenuItem(text = { Text("Einstellungen") }, onClick = { menuExpanded = false; showSettings = true })
                            DropdownMenuItem(text = { Text("Bibliothek zurücksetzen") }, onClick = { menuExpanded = false; showResetConfirm = true })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 14.dp).height(48.dp).background(Color(0xFF202923), RoundedCornerShape(16.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(Modifier.weight(1f).fillMaxHeight().clickable { audiobookMode = false; homeTab = 0 }, shape = RoundedCornerShape(12.dp), color = if (!audiobookMode) Color(0xFF1ED760) else Color.Transparent) {
                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text("♫  Musikplayer", color = if (!audiobookMode) Color(0xFF07140B) else Color.White) }
                    }
                    Surface(Modifier.weight(1f).fillMaxHeight().clickable { audiobookMode = true; homeTab = 0 }, shape = RoundedCornerShape(12.dp), color = if (audiobookMode) Color(0xFF1ED760) else Color.Transparent) {
                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text("▣  Hörbuchplayer", color = if (audiobookMode) Color(0xFF07140B) else Color.White) }
                    }
                }
                when (homeTab) {
                    0 -> {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF202923))) {
                                Column(Modifier.padding(16.dp)) {
                                    Text("JETZT LÄUFT", color = Color(0xFF1ED760), style = MaterialTheme.typography.labelSmall)
                                    Text(if (audiobookMode) audiobookController?.mediaMetadata?.title?.toString() ?: "Noch kein Hörbuch ausgewählt" else current, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 2)
                                    Spacer(Modifier.height(8.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        if (!audiobookMode) IconButton(onClick = { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; shuffleEnabled = it.shuffleModeEnabled } }) { Icon(Icons.Default.Shuffle, null, tint = if (shuffleEnabled) Color(0xFF1ED760) else Color.LightGray) }
                                        IconButton(onClick = { if (audiobookMode) audiobookController?.seekToPrevious() else controller?.seekToPrevious() }) { Icon(Icons.Default.SkipPrevious, null, tint = Color.White) }
                                        FilledIconButton(onClick = { if (audiobookMode) audiobookController?.let { if (it.isPlaying) it.pause() else it.play() } else controller?.let { if (it.isPlaying) it.pause() else it.play() } }, modifier = Modifier.size(58.dp), shape = CircleShape) {
                                            Icon(if ((if (audiobookMode) audiobookController?.isPlaying else isPlaying) == true) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                                        }
                                        IconButton(onClick = { if (audiobookMode) audiobookController?.seekToNext() else controller?.seekToNext() }) { Icon(Icons.Default.SkipNext, null, tint = Color.White) }
                                        if (!audiobookMode) IconButton(onClick = { controller?.let { it.repeatMode = (it.repeatMode + 1) % 3; repeatMode = it.repeatMode } }) { Icon(Icons.Default.Repeat, null, tint = if (repeatMode != 0) Color(0xFF1ED760) else Color.LightGray) }
                                    }
                                        }
                            }
                            if (audiobookMode) {
                                Text("HÖRBÜCHER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val albums = audiobookTracks.map { it.name.substringBeforeLast(" · ") }.distinct().sorted()
                                albums.take(8).forEach { album ->
                                    Surface(Modifier.fillMaxWidth().clickable { selectedAudiobookAlbum = album; homeTab = 2 }, color = Color(0xFF1B241E), shape = RoundedCornerShape(18.dp)) {
                                        Row(Modifier.padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Icon(Icons.Default.Headphones, null, tint = Color(0xFF1ED760), modifier = Modifier.size(28.dp))
                                            Spacer(Modifier.width(12.dp)); Column { Text(album.substringAfterLast("/"), color = Color.White); Text(album.substringBeforeLast("/", ""), color = Color.LightGray, style = MaterialTheme.typography.bodySmall) }
                                        }
                                    }
                                }
                                if (audiobookTracks.isEmpty()) Text("Füge unter Bibliothek deinen Hörbuchordner hinzu.", color = Color.LightGray)
                            } else {
                                Text("KÜNSTLER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val artistNames = cloudTracks.map { artistOf(it) }.distinct().sorted().take(8)
                                artistNames.chunked(2).forEach { pair ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        pair.forEach { artist ->
                                            Surface(Modifier.weight(1f).clickable { selectedArtist = artist; showArtistAlbums = false }, color = Color(0xFF1B241E), shape = RoundedCornerShape(18.dp)) {
                                                Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                    Surface(Modifier.size(42.dp), shape = CircleShape, color = Color(0xFF294B36)) { Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text(artist.take(1).uppercase(), color = Color(0xFF1ED760), style = MaterialTheme.typography.titleLarge) } }
                                                    Spacer(Modifier.width(10.dp)); Text(artist, color = Color.White, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                                                }
                                            }
                                        }
                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                                if (artistNames.isEmpty()) Text("Nach dem OneDrive-Import erscheinen deine Künstler hier.", color = Color.LightGray)
                                Text("ZULETZT GEHÖRT", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                Surface(Modifier.fillMaxWidth().clickable { homeTab = 2 }, color = Color(0xFF1B241E), shape = RoundedCornerShape(18.dp)) {
                                    Row(Modifier.padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Icon(Icons.Default.History, null, tint = Color(0xFF1ED760), modifier = Modifier.size(26.dp)); Spacer(Modifier.width(12.dp))
                                        Column { Text(current, color = Color.White, maxLines = 1); Text("Zuletzt abgespielt", color = Color.LightGray, style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                                Text("PLAYLISTS", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                if (playlists.isEmpty()) {
                                    Surface(Modifier.fillMaxWidth().clickable { homeTab = 2 }, color = Color(0xFF1B241E), shape = RoundedCornerShape(18.dp)) {
                                        Row(Modifier.padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Icon(Icons.Default.QueueMusic, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text("Deine Playlists erscheinen hier", color = Color.LightGray) }
                                    }
                                } else playlists.entries.take(4).forEach { (name, ids) ->
                                    Surface(Modifier.fillMaxWidth().clickable { activePlaylist = name; homeTab = 2 }, color = Color(0xFF1B241E), shape = RoundedCornerShape(18.dp)) {
                                        Row(Modifier.padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Icon(Icons.Default.QueueMusic, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(name, color = Color.White, modifier = Modifier.weight(1f)); Text("${ids.size} Titel", color = Color.LightGray) }
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), placeholder = { Text(if (audiobookMode) "Hörbuch suchen" else "Titel, Künstler oder Album suchen") }, leadingIcon = { Icon(Icons.Default.Search, null) })
                            Spacer(Modifier.height(12.dp))
                            LazyColumn(Modifier.weight(1f)) {
                                if (audiobookMode) {
                                    val filtered = audiobookTracks.filter { searchQuery.isBlank() || it.name.contains(searchQuery, true) }
                                    itemsIndexed(filtered) { _, track ->
                                        Row(Modifier.fillMaxWidth().clickable { val group = filtered.filter { it.name.substringBeforeLast(" · ") == track.name.substringBeforeLast(" · ") }; val pos = group.indexOf(track); audiobookController?.let { p -> val media = group.map { item -> MediaItem.Builder().setUri(Uri.parse(item.streamUrl)).setMediaMetadata(MediaMetadata.Builder().setTitle(item.name.substringAfterLast(" · ")).build()).build() }; p.setMediaItems(media, pos.coerceAtLeast(0), 0); p.prepare(); p.play() } }.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Icon(Icons.Default.Headphones, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(track.name.substringAfterLast(" · "), color = Color.White) }
                                    }
                                } else {
                                    val filtered = cloudTracks.filter { searchQuery.isBlank() || it.name.contains(searchQuery, true) }
                                    itemsIndexed(filtered) { _, track ->
                                        Row(Modifier.fillMaxWidth().clickable { playCloud(cloudTracks.indexOf(track)) }.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Column { Text(track.name.substringAfterLast(" · "), color = Color.White); Text(artistOf(track) + " · " + albumOf(track), color = Color.LightGray, style = MaterialTheme.typography.bodySmall) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (busy || audiobookBusy) {
                                val scanPrefs = ctx.getSharedPreferences(if (audiobookMode) "cm_audiobook_scan" else "cm_scan", 0)
                                val count = scanPrefs.getInt("count", 0)
                                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2922)), shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                                        Text("OneDrive-Scan läuft …", color = Color.White)
                                        Spacer(Modifier.height(8.dp))
                                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xFF1ED760))
                                        Text("$count Titel gefunden", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            if (!audiobookMode) {
                                Text("KÜNSTLER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val artists = cloudTracks.map { artistOf(it) }.distinct().sortedBy { it.lowercase() }
                                if (artists.isEmpty()) Text("Noch keine Künstler – verbinde OneDrive über das Menü.", color = Color.LightGray)
                                artists.forEach { artist ->
                                    Surface(Modifier.fillMaxWidth().clickable { selectedArtist = artist; showArtistAlbums = false }, color = Color(0xFF1B241E), shape = RoundedCornerShape(16.dp)) {
                                        Row(Modifier.padding(13.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Surface(Modifier.size(38.dp), shape = CircleShape, color = Color(0xFF294B36)) { Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text(artist.take(1).uppercase(), color = Color(0xFF1ED760)) } }
                                            Spacer(Modifier.width(12.dp)); Text(artist, color = Color.White, modifier = Modifier.weight(1f)); Text("›", color = Color.LightGray)
                                        }
                                    }
                                }
                                Text("ALBEN", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val albums = cloudTracks.map { albumOf(it) }.distinct().filter { it.isNotBlank() }.sortedBy { it.lowercase() }
                                if (albums.isEmpty()) Text("Noch keine Alben vorhanden.", color = Color.LightGray)
                                albums.forEach { album ->
                                    Surface(Modifier.fillMaxWidth().clickable {
                                        val tracks = cloudTracks.filter { albumOf(it).equals(album, true) }.sortedBy { it.name.lowercase() }
                                        controller?.let { player ->
                                            val media = tracks.map { track -> MediaItem.Builder().setUri(Uri.parse(track.streamUrl)).setMediaMetadata(MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artistOf(track)).setAlbumTitle(album).build()).build() }
                                            player.setMediaItems(media); player.prepare(); player.play(); current = album; homeTab = 0
                                        }
                                    }, color = Color(0xFF1B241E), shape = RoundedCornerShape(16.dp)) {
                                        Row(Modifier.padding(13.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Icon(Icons.Default.Album, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(album, color = Color.White, modifier = Modifier.weight(1f)); Text("›", color = Color.LightGray)
                                        }
                                    }
                                }
                                Text("PLAYLISTS", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val orderedPlaylists = playlists.entries.sortedBy { it.key.lowercase() }
                                if (orderedPlaylists.isEmpty()) Text("Noch keine Playlists erstellt.", color = Color.LightGray)
                                orderedPlaylists.forEach { (name, ids) ->
                                    Surface(Modifier.fillMaxWidth().clickable { activePlaylist = name }, color = Color(0xFF1B241E), shape = RoundedCornerShape(16.dp)) {
                                        Row(Modifier.padding(13.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Icon(Icons.Default.QueueMusic, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(name, color = Color.White, modifier = Modifier.weight(1f)); Text("${ids.size} Titel", color = Color.LightGray)
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    TextButton(onClick = { selectedTrackIds = cloudTracks.map { it.id }.toSet(); homeTab = 1 }) { Text("Alle Titel markieren", color = Color(0xFF1ED760)) }
                                    TextButton(enabled = selectedTrackIds.isNotEmpty(), onClick = { playlistName = ""; showCreatePlaylist = true }) { Text("Playlist erstellen", color = Color(0xFF1ED760)) }
                                }
                            } else {
                                Text("HÖRBÜCHER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val books = audiobookTracks.map { it.name.substringBeforeLast(" · ") }.distinct().sortedBy { it.lowercase() }
                                books.forEach { album ->
                                    Surface(Modifier.fillMaxWidth().clickable { selectedAudiobookAlbum = album }, color = Color(0xFF1B241E), shape = RoundedCornerShape(16.dp)) {
                                        Row(Modifier.padding(13.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Icon(Icons.Default.Headphones, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(album.substringAfterLast("/"), color = Color.White) }
                                    }
                                }
                                if (books.isEmpty()) Text("Noch keine Hörbücher – verbinde OneDrive über das Menü.", color = Color.LightGray)
                            }
                            Text(status, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
    if (showExpandedPlayer) {
        Dialog(onDismissRequest = { showExpandedPlayer = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF101411)) {
                Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("PLAYER", color = Color(0xFF1ED760), style = MaterialTheme.typography.labelLarge)
                        TextButton(onClick = { showExpandedPlayer = false }) { Text("Schliessen", color = Color.White) }
                    }
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                        Surface(Modifier.fillMaxWidth().aspectRatio(1f).padding(18.dp), shape = RoundedCornerShape(28.dp), color = Color(0xFF1B3028)) {
                            Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Icon(if (audiobookMode) Icons.Default.Headphones else Icons.Default.MusicNote, null, tint = Color(0xFF1ED760), modifier = Modifier.size(110.dp)) }
                        }
                        Spacer(Modifier.height(22.dp))
                        Text(if (audiobookMode) audiobookController?.mediaMetadata?.title?.toString() ?: "Noch kein Hörbuch" else current, color = Color.White, style = MaterialTheme.typography.headlineSmall, maxLines = 2)
                        Text(if (audiobookMode) "Hörbuchplayer" else "Musikplayer", color = Color.LightGray)
                        Spacer(Modifier.height(26.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            if (!audiobookMode) IconButton(onClick = { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; shuffleEnabled = it.shuffleModeEnabled } }) { Icon(Icons.Default.Shuffle, null, tint = if (shuffleEnabled) Color(0xFF1ED760) else Color.LightGray) }
                            IconButton(onClick = { if (audiobookMode) audiobookController?.seekToPrevious() else controller?.seekToPrevious() }) { Icon(Icons.Default.SkipPrevious, null, tint = Color.White, modifier = Modifier.size(34.dp)) }
                            FilledIconButton(onClick = { if (audiobookMode) audiobookController?.let { if (it.isPlaying) it.pause() else it.play() } else controller?.let { if (it.isPlaying) it.pause() else it.play() } }, modifier = Modifier.size(72.dp), shape = CircleShape) {
                                Icon(if ((if (audiobookMode) audiobookController?.isPlaying else isPlaying) == true) Icons.Default.Pause else Icons.Default.PlayArrow, null, modifier = Modifier.size(38.dp))
                            }
                            IconButton(onClick = { if (audiobookMode) audiobookController?.seekToNext() else controller?.seekToNext() }) { Icon(Icons.Default.SkipNext, null, tint = Color.White, modifier = Modifier.size(34.dp)) }
                            if (!audiobookMode) IconButton(onClick = { controller?.let { it.repeatMode = (it.repeatMode + 1) % 3; repeatMode = it.repeatMode } }) { Icon(Icons.Default.Repeat, null, tint = if (repeatMode != 0) Color(0xFF1ED760) else Color.LightGray) }
                        }
                    }
                    Button(onClick = { showSleepTimer = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) { Text("Sleeptimer einstellen") }
                }
            }
        }
    }
}


@Composable
fun CrashReportScreen(crashText: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF1ED760), background = Color(0xFF101411))) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("CloudMusic – Absturzdiagnose", style = MaterialTheme.typography.headlineSmall, color = Color.White)
            Text("Der letzte App-Start ist abgestürzt. Kopiere bitte diesen Fehlertext und sende ihn hier im Chat.", color = Color.LightGray)
            Button(onClick = {
                val clipboard = ctx.getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CloudMusic Absturzdiagnose", crashText))
                android.widget.Toast.makeText(ctx, "Fehlertext kopiert", android.widget.Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Fehlertext kopieren")
            }
            Text("Fehlerprotokoll:", color = Color(0xFF1ED760))
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(crashText, color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
