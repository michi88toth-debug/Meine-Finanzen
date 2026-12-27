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

    LaunchedEffect(controller) {
        while (true) { controller?.let { isPlaying = it.isPlaying; shuffleEnabled = it.shuffleModeEnabled; repeatMode = it.repeatMode }; delay(500) }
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
            title = { Text("Hörbuch-Sleeptimer") },
            text = {
                Column {
                    Text("Abschalten nach: $sleepMinutes Minuten")
                    Slider(value = sleepMinutes.toFloat(), onValueChange = { sleepMinutes = it.toInt().coerceIn(1, 720) }, valueRange = 1f..720f)
                    Text("Beim nächsten Öffnen zurückspringen: $rewindMinutes Minuten")
                    Slider(value = rewindMinutes.toFloat(), onValueChange = { rewindMinutes = it.toInt().coerceIn(0, 60) }, valueRange = 0f..60f)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    ctx.startService(Intent(ctx, AudiobookPlaybackService::class.java).setAction(AudiobookPlaybackService.ACTION_START_TIMER).putExtra(AudiobookPlaybackService.EXTRA_MINUTES, sleepMinutes))
                    showSleepTimer = false
                    status = "Sleeptimer auf $sleepMinutes Minuten gestellt."
                }) { Text("Starten") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        ctx.startService(Intent(ctx, AudiobookPlaybackService::class.java).setAction(AudiobookPlaybackService.ACTION_CANCEL_TIMER))
                        showSleepTimer = false
                        status = "Sleeptimer abgebrochen."
                    }) { Text("Abbrechen") }
                    TextButton(onClick = { showSleepTimer = false }) { Text("Schliessen") }
                }
            }
        )
    }
    if (showResumePrompt) {
        AlertDialog(
            onDismissRequest = { showResumePrompt = false },
            title = { Text("Hörbuch fortsetzen?") },
            text = {
                Column {
                    Text("Der Sleeptimer ist abgelaufen. Möchtest du ganz zum Anfang oder etwas zurückspringen?")
                    Text("Zurückspringen: $rewindMinutes Minuten")
                    Slider(value = rewindMinutes.toFloat(), onValueChange = { rewindMinutes = it.toInt().coerceIn(0, 60) }, valueRange = 0f..60f)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    audiobookController?.let { it.seekTo(0); }
                    ctx.getSharedPreferences("cm_audiobooks", 0).edit().putBoolean("sleep_expired", false).apply()
                    showResumePrompt = false
                }) { Text("Ganz zurück") }
            },
            dismissButton = {
                TextButton(onClick = {
                    audiobookController?.let { it.seekTo((it.currentPosition - rewindMinutes * 60_000L).coerceAtLeast(0L)) }
                    ctx.getSharedPreferences("cm_audiobooks", 0).edit().putBoolean("sleep_expired", false).apply()
                    showResumePrompt = false
                }) { Text("$rewindMinutes Min. zurück") }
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
        if (audiobookMode) {
            Scaffold(containerColor = Color(0xFF101411)) { padding ->
                Column(Modifier.fillMaxSize().padding(padding).padding(18.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column { Text("CloudMusic", style = MaterialTheme.typography.headlineLarge, color = Color(0xFF1ED760)); Text("Hörbuchplayer", color = Color.LightGray) }
                        Box {
                            TextButton(onClick = { menuExpanded = true }) { Text("Menü", color = Color.White) }
                            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Zu Musikplayer") }, onClick = { audiobookMode = false; menuExpanded = false })
                                DropdownMenuItem(text = { Text("Datenbank aktualisieren") }, onClick = { menuExpanded = false; rescanSavedLibrary(true) })
                                DropdownMenuItem(text = { Text("Zurücksetzen") }, onClick = { menuExpanded = false; showResetConfirm = true })
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(enabled = !audiobookBusy && !busy, onClick = {
                        scope.launch {
                            try {
                                if (!ctx.getSharedPreferences("cm_onedrive", 0).contains("refresh_token")) {
                                    oneDrive.signIn()
                                    status = "Microsoft-Anmeldung erfolgreich. Du kannst jetzt den Hörbuchordner auswählen."
                                } else {
                                    folderTargetAudiobook = true
                                    folderStack = listOf(null to "OneDrive")
                                    folders = oneDrive.listFolders()
                                    folderDialog = true
                                }
                            } catch (e: Exception) { status = e.message ?: "OneDrive-Verbindung fehlgeschlagen." }
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Cloud, null); Text("  Hörbuchordner hinzufügen") }
                    OutlinedButton(onClick = { showSleepTimer = true }, modifier = Modifier.fillMaxWidth()) { Text("Sleeptimer einstellen") }
                    Spacer(Modifier.height(8.dp))
                    Text(status, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF202923))) {
                        Column(Modifier.padding(14.dp)) {
                            Text("JETZT LÄUFT", color = Color(0xFF1ED760), style = MaterialTheme.typography.labelSmall)
                            Text(audiobookController?.mediaMetadata?.title?.toString() ?: "Noch kein Hörbuch ausgewählt", color = Color.White, style = MaterialTheme.typography.titleMedium)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                                IconButton(onClick = { audiobookController?.seekToPrevious() }) { Icon(Icons.Default.SkipPrevious, null, tint = Color.White) }
                                FilledIconButton(onClick = { audiobookController?.let { if (it.isPlaying) it.pause() else it.play() } }) { Icon(if (audiobookController?.isPlaying == true) Icons.Default.Pause else Icons.Default.PlayArrow, null) }
                                IconButton(onClick = { audiobookController?.seekToNext() }) { Icon(Icons.Default.SkipNext, null, tint = Color.White) }
                            }
                        }
                    }
                    val audiobookAlbums = audiobookTracks.map { it.name.substringBeforeLast(" · ") }.distinct().sorted()
                    if (selectedAudiobookAlbum != null) {
                        TextButton(onClick = { selectedAudiobookAlbum = null }) { Text("← Alle Hörbücher", color = Color(0xFF1ED760)) }
                        Text(selectedAudiobookAlbum!!.substringAfterLast("/"), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    } else {
                        Text("MEINE HÖRBÜCHER · ${audiobookAlbums.size} ALBEN", color = Color(0xFF1ED760), modifier = Modifier.padding(vertical = 8.dp))
                    }
                    LazyColumn(Modifier.weight(1f)) {
                        if (selectedAudiobookAlbum == null) {
                            itemsIndexed(audiobookAlbums) { _, albumPath ->
                                Row(Modifier.fillMaxWidth().clickable { selectedAudiobookAlbum = albumPath }.padding(12.dp)) {
                                    Icon(Icons.Default.Album, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp))
                                    Column { Text(albumPath.substringAfterLast("/"), color = Color.White); Text(albumPath.substringBeforeLast("/", ""), color = Color.LightGray, style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                        } else {
                            val albumTracks = audiobookTracks.filter { it.name.substringBeforeLast(" · ") == selectedAudiobookAlbum }
                            itemsIndexed(albumTracks) { index, track ->
                                Row(Modifier.fillMaxWidth().clickable {
                                    audiobookController?.let { player ->
                                        val queue = albumTracks.map { item ->
                                            MediaItem.Builder().setUri(Uri.parse(item.streamUrl))
                                                .setMediaMetadata(MediaMetadata.Builder().setTitle(item.name.substringAfterLast(" · ")).setAlbumTitle(selectedAudiobookAlbum!!.substringAfterLast("/")).build()).build()
                                        }
                                        player.setMediaItems(queue, index, 0); player.prepare(); player.play()
                                    }
                                }.padding(12.dp)) {
                                    Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(track.name.substringAfterLast(" · "), color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        } else {
        Scaffold(containerColor = Color(0xFF101411)) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(18.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Column { Text("CloudMusic", style = MaterialTheme.typography.headlineLarge, color = Color(0xFF1ED760)); Text("Deine Musik. Deine Cloud.", color = Color.LightGray) }; Box {
                    TextButton(onClick = { menuExpanded = true }) { Text("Menü", color = Color.White) }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(text = { Text("Zu Hörbuchplayer") }, onClick = { audiobookMode = true; menuExpanded = false })
                        DropdownMenuItem(text = { Text("Datenbank aktualisieren") }, onClick = { menuExpanded = false; rescanSavedLibrary(false) })
                        DropdownMenuItem(text = { Text("Zurücksetzen") }, onClick = { menuExpanded = false; showResetConfirm = true })
                        DropdownMenuItem(text = { Text("Einstellungen") }, onClick = { showSettings = true; menuExpanded = false })
                    }
                } }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Titel, Interpret oder Album suchen") }, leadingIcon = { Icon(Icons.Default.Search, null) })
                Spacer(Modifier.height(8.dp))
                Button(
                    enabled = !busy,
                    onClick = {
                        folderTargetAudiobook = false
                        scope.launch {
                            busy = true
                            try {
                                if (!ctx.getSharedPreferences("cm_onedrive", 0).contains("refresh_token")) {
                                    status = "Microsoft-Anmeldung wird geöffnet …"
                                    oneDrive.signIn()
                                    status = "Microsoft-Anmeldung erfolgreich. CloudMusic ist bereit. Tippe erneut auf „OneDrive-Ordner auswählen“, um deine Musikbibliothek zu laden."
                                } else {
                                    status = "OneDrive-Ordner werden geladen …"
                                    folderStack = listOf(null to "OneDrive")
                                    folders = oneDrive.listFolders()
                                    folderDialog = true
                                    status = "Bitte Musikordner auswählen."
                                }
                            } catch (e: Exception) {
                                status = e.message ?: "OneDrive-Verbindung fehlgeschlagen."
                            } finally { busy = false }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Cloud, contentDescription = null)
                    Text(if (busy) "  Bitte warten …" else "  OneDrive-Ordner auswählen")
                }

                OutlinedButton(onClick = { filePicker.launch(arrayOf("audio/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Einzelne Musikdateien öffnen")
                }
                OutlinedButton(onClick = { folderPicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Geräteordner auswählen")
                }
                Spacer(Modifier.height(8.dp))
                Text(status, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(12.dp))
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Color(0xFF202923))) {
                    Column(Modifier.padding(12.dp)) {
                        Text("JETZT LÄUFT", color = Color(0xFF1ED760), style = MaterialTheme.typography.labelSmall)
                        Text(current, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            IconButton(onClick = { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; shuffleEnabled = it.shuffleModeEnabled } }) { Icon(Icons.Default.Shuffle, null, tint = if (shuffleEnabled) Color(0xFF1ED760) else Color.LightGray) }
                            IconButton(onClick = { controller?.seekToPrevious() }) { Icon(Icons.Default.SkipPrevious, null, tint = Color.White) }
                            FilledIconButton(onClick = { controller?.let { if (it.isPlaying) it.pause() else it.play() } }) { Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null) }
                            IconButton(onClick = { controller?.seekToNext() }) { Icon(Icons.Default.SkipNext, null, tint = Color.White) }
                            IconButton(onClick = { controller?.let { it.repeatMode = (it.repeatMode + 1) % 3; repeatMode = it.repeatMode } }) { Icon(Icons.Default.Repeat, null, tint = if (repeatMode != 0) Color(0xFF1ED760) else Color.LightGray) }
                        }
                    }
                }
                val matchingArtists = cloudTracks.map { artistOf(it) }.distinct().filter { searchQuery.isNotBlank() && it.contains(searchQuery, true) }.sorted()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { selectedTrackIds = if (selectedTrackIds.size == cloudTracks.size) emptySet() else cloudTracks.map { it.id }.toSet() }, modifier = Modifier.weight(1f)) { Text(if (selectedTrackIds.size == cloudTracks.size && cloudTracks.isNotEmpty()) "Auswahl aufheben" else "Alle markieren") }
                    Button(onClick = { playlistName = ""; showCreatePlaylist = true }, enabled = selectedTrackIds.isNotEmpty(), modifier = Modifier.weight(1f)) { Text("Playlist erstellen") }
                }
                if (activePlaylist != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("PLAYLIST · $activePlaylist", color = Color(0xFF1ED760)); TextButton(onClick = { activePlaylist = null }) { Text("Zurück") } }
                } else if (playlists.isNotEmpty()) {
                    Text("MEINE PLAYLISTS", color = Color(0xFF1ED760), modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                    playlists.forEach { (name, ids) -> Row(Modifier.fillMaxWidth().clickable { activePlaylist = name }.padding(vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) { Text(name, color = Color.White); Text("${ids.size} Titel", color = Color.LightGray) } }
                }
                LazyColumn(Modifier.weight(1f)) {
                    if (matchingArtists.isNotEmpty()) {
                        item { Text("INTERPRETEN", color = Color(0xFF1ED760), modifier = Modifier.padding(vertical = 8.dp)) }
                        itemsIndexed(matchingArtists) { _, artist -> Row(Modifier.fillMaxWidth().clickable { selectedArtist = artist; showArtistAlbums = false }.padding(12.dp)) { Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(artist, color = Color.White) } }
                    }
                    if (cloudTracks.isNotEmpty()) {
                        item { Text("ONEDRIVE · " + cloudTracks.size + " TITEL", color = Color(0xFF1ED760), modifier = Modifier.padding(vertical = 8.dp)) }
                        itemsIndexed(cloudTracks.filter { track -> (activePlaylist == null || playlists[activePlaylist]?.contains(track.id) == true) && (searchQuery.isBlank() || track.name.contains(searchQuery, ignoreCase = true)) }) { _, track ->
                            val index = cloudTracks.indexOf(track)
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Checkbox(checked = selectedTrackIds.contains(track.id), onCheckedChange = { checked -> selectedTrackIds = if (checked) selectedTrackIds + track.id else selectedTrackIds - track.id })
                                Row(Modifier.weight(1f).clickable { playCloud(index) }.padding(8.dp)) { Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(track.name, color = Color.White) }
                            }
                        }
                    }
                    if (names.isNotEmpty()) {
                        item { Text("LOKALE DATEIEN", color = Color(0xFF1ED760), modifier = Modifier.padding(vertical = 8.dp)) }
                        itemsIndexed(names.filter { searchQuery.isBlank() || it.contains(searchQuery, ignoreCase = true) }) { _, name ->
                            val index = names.indexOf(name)
                            Row(Modifier.fillMaxWidth().clickable {
                                controller?.let { player ->
                                    player.setMediaItems(songs.map { MediaItem.fromUri(it) }, index, 0)
                                    player.prepare(); player.play(); current = name
                                }
                            }.padding(12.dp)) {
                                Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760))
                                Spacer(Modifier.width(12.dp)); Text(name, color = Color.White)
                            }
                        }
                    }
                }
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
