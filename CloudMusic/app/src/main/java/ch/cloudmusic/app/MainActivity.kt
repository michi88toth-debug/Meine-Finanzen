package ch.cloudmusic.app

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

data class AudiobookResume(val bookKey: String, val trackId: String, val volumeKey: String, val positionMs: Long, val updatedAt: Long)

class MainActivity : ComponentActivity() {
    var resumeVersion by mutableIntStateOf(0)
        private set

    override fun onResume() {
        super.onResume()
        resumeVersion++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.navigationBarColor = android.graphics.Color.rgb(16, 20, 17)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
        val crashFile = getFileStreamPath("cloudmusic_crashlog.txt")
        val crashText = try { if (crashFile.exists()) crashFile.readText() else null } catch (_: Exception) { null }
        if (!crashText.isNullOrBlank()) {
            setContent {
                CrashReportScreen(crashText) {
                    // Nur das Diagnoseprotokoll entfernen; lokale Bibliothek und Datenbank bleiben unverändert.
                    try { crashFile.delete() } catch (_: Exception) { }
                    setContent { PlayerScreen() }
                }
            }
        } else {
            setContent { PlayerScreen() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val activityResumeVersion = (ctx as? MainActivity)?.resumeVersion ?: 0
    val folderRowState = rememberLazyListState()
    val playlistRowState = rememberLazyListState()
    val artistRowState = rememberLazyListState()
    val recentArtistsRowState = rememberScrollState()
    val favoriteArtistsRowState = rememberScrollState()
    val favoriteAlbumsRowState = rememberScrollState()
    val resumableAudiobooksRowState = rememberScrollState()
    val homeVerticalScrollState = rememberScrollState()
    val libraryVerticalScrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    val oneDrive = remember { OneDriveClient(ctx) }
    var status by remember { mutableStateOf("Verbinde OneDrive oder öffne einzelne Musikdateien.") }
    val offlineStorage = remember { OfflineStorage(ctx) }
    val artworkManager = remember { ArtworkManager(ctx) }
    val audiobookArtworkManager = remember { AudiobookArtworkManager(ctx) }
    var artworkBusy by remember { mutableStateOf(false) }
    var artworkProgress by remember { mutableStateOf(0 to 0) }
    var audiobookArtworkBusy by remember { mutableStateOf(false) }
    var audiobookArtworkProgress by remember { mutableStateOf(0 to 0) }
    var offlineCollections by remember { mutableStateOf(offlineStorage.collections()) }
    var offlineBusyKey by remember { mutableStateOf<String?>(null) }
    var offlineProgress by remember { mutableStateOf(0 to 0) }
    var offlineError by remember { mutableStateOf<String?>(null) }
    fun refreshOfflineCollections() { offlineCollections = offlineStorage.collections() }
    fun toggleOfflineCollection(key: String, kind: String, title: String, tracks: List<CloudTrack>) {
        if (offlineBusyKey != null) return
        scope.launch {
            offlineBusyKey = key
            offlineProgress = 0 to tracks.distinctBy { it.id }.size
            offlineError = null
            try {
                if (offlineStorage.isSaved(key)) {
                    offlineStorage.remove(key)
                    status = "Offline-Speicherung entfernt: $title"
                } else {
                    status = "Lade «$title» für die Offline-Wiedergabe …"
                    offlineStorage.download(key, kind, title, tracks) { done, total ->
                        offlineProgress = done to total
                        status = "Offline-Download «$title»: $done / $total Titel"
                    }
                    status = "«$title» ist jetzt offline verfügbar."
                }
                refreshOfflineCollections()
            } catch (e: Exception) {
                val message = e.message ?: "Unbekannter Fehler"
                status = "Offline-Download fehlgeschlagen: $message"
                offlineError = message
            } finally {
                offlineBusyKey = null
                offlineProgress = 0 to 0
            }
        }
    }
    fun offlineUri(track: CloudTrack): Uri = offlineStorage.uriFor(track.id) ?: Uri.parse(track.streamUrl)
    var songs by remember { mutableStateOf(listOf<Uri>()) }
    var names by remember { mutableStateOf(listOf<String>()) }
    var cloudTracks by remember { mutableStateOf(listOf<CloudTrack>()) }
    var folders by remember { mutableStateOf(listOf<OneDriveClient.CloudFolder>()) }
    var folderDialog by remember { mutableStateOf(false) }
    var folderStack by remember { mutableStateOf(listOf<Pair<String?, String>>()) }
    var current by remember { mutableStateOf("Noch kein Song ausgewählt") }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var busy by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var debouncedSearchQuery by remember { mutableStateOf("") }
    LaunchedEffect(searchQuery) {
        delay(250)
        debouncedSearchQuery = searchQuery
    }
    var searchType by remember { mutableStateOf("Titel") }
    var audiobookSearchType by remember { mutableStateOf("Buchtitel") }
    var playerPositionMs by remember { mutableLongStateOf(0L) }
    var playerDurationMs by remember { mutableLongStateOf(0L) }
    var isPlaying by remember { mutableStateOf(false) }
    var shuffleEnabled by remember { mutableStateOf(false) }
    var repeatMode by remember { mutableIntStateOf(0) }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    var selectedArtistAlbum by remember { mutableStateOf<String?>(null) }
    var selectedMusicFolder by remember { mutableStateOf<String?>(null) }
    var showLibraryArtists by remember { mutableStateOf(ctx.getSharedPreferences("cm_settings", 0).getBoolean("show_library_artists", true)) }
    var showArtistAlbums by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showArtworkDiagnostics by remember { mutableStateOf(false) }
    var artworkDiagnosticsText by remember { mutableStateOf("") }
    var continueArtist by remember { mutableStateOf(ctx.getSharedPreferences("cm_settings", 0).getBoolean("continue_artist", false)) }
    var audiobookMode by remember { mutableStateOf(ctx.getSharedPreferences("cm_settings", 0).getBoolean("last_audiobook_mode", false)) }
    var favoriteArtists by remember { mutableStateOf(ctx.getSharedPreferences("cm_settings", 0).getStringSet("favorite_artists", emptySet()).orEmpty()) }
    var favoriteAlbums by remember { mutableStateOf(ctx.getSharedPreferences("cm_settings", 0).getStringSet("favorite_albums", emptySet()).orEmpty()) }
    var favoriteAudiobooks by remember { mutableStateOf(ctx.getSharedPreferences("cm_audiobooks", 0).getStringSet("favorite_books", emptySet()).orEmpty()) }
    var recentTracks by remember { mutableStateOf(ctx.getSharedPreferences("cm_settings", 0).getStringSet("recent_tracks", emptySet()).orEmpty().toList()) }
    var recentArtists by remember { mutableStateOf(runCatching { val a = JSONArray(ctx.getSharedPreferences("cm_settings", 0).getString("recent_artists", "[]")); (0 until a.length()).map { a.getString(it) } }.getOrDefault(emptyList())) }
    var homeTab by remember { mutableIntStateOf(0) }
    LaunchedEffect(activityResumeVersion, homeTab) {
        folderRowState.scrollToItem(0)
        playlistRowState.scrollToItem(0)
        artistRowState.scrollToItem(0)
        recentArtistsRowState.scrollTo(0)
        favoriteArtistsRowState.scrollTo(0)
        favoriteAlbumsRowState.scrollTo(0)
        resumableAudiobooksRowState.scrollTo(0)
        homeVerticalScrollState.scrollTo(0)
        libraryVerticalScrollState.scrollTo(0)
    }
    var showExpandedPlayer by remember { mutableStateOf(false) }
    var singleTrackDisplay by remember { mutableStateOf(false) }
    var audiobookTracks by remember { mutableStateOf(listOf<CloudTrack>()) }
    var audiobookBusy by remember { mutableStateOf(false) }
    var folderTargetAudiobook by remember { mutableStateOf(false) }
    var audiobookController by remember { mutableStateOf<MediaController?>(null) }
    var audiobookMiniTitle by remember { mutableStateOf("Noch kein Hörbuch") }
    var audiobookNowBookKey by remember { mutableStateOf<String?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var showRepeatOptions by remember { mutableStateOf(false) }
    var sleepMinutes by remember { mutableIntStateOf(30) }
    var sleepRemainingMs by remember { mutableLongStateOf(0L) }
    var rewindMinutes by remember { mutableIntStateOf(5) }
    var showResumePrompt by remember { mutableStateOf(false) }
    var selectedAudiobookAlbum by remember { mutableStateOf<String?>(null) }
    var selectedAudiobookVolume by remember { mutableStateOf<String?>(null) }
    var audiobookRecent by remember { mutableStateOf(listOf<AudiobookResume>()) }
    var scanNotice by remember { mutableStateOf<String?>(null) }
    var artworkNotice by remember { mutableStateOf<String?>(null) }
    var playlists by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    var selectedTrackForPlaylist by remember { mutableStateOf<CloudTrack?>(null) }
    var selectedAlbumForPlaylist by remember { mutableStateOf<Pair<String, List<String>>?>(null) }
    var selectedTrackIds by remember { mutableStateOf(setOf<String>()) }
    var showCreatePlaylist by remember { mutableStateOf(false) }
    var playlistName by remember { mutableStateOf("") }
    var activePlaylist by remember { mutableStateOf<String?>(null) }
    var showRenamePlaylist by remember { mutableStateOf(false) }
    var playlistToDelete by remember { mutableStateOf<String?>(null) }
    var renamePlaylistName by remember { mutableStateOf("") }
    var playlistEditMode by remember { mutableStateOf(false) }
    var draftPlaylistIds by remember { mutableStateOf(listOf<String>()) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var recentArtistToRemove by remember { mutableStateOf<String?>(null) }
    var recentBookToRemove by remember { mutableStateOf<String?>(null) }

    if (recentArtistToRemove != null) {
        val artist = recentArtistToRemove!!
        AlertDialog(
            onDismissRequest = { recentArtistToRemove = null },
            title = { Text("Künstler entfernen?") },
            text = { Text("«$artist» aus «Zuletzt gehörte Künstler» entfernen?") },
            confirmButton = { TextButton(onClick = {
                recentArtists = recentArtists.filterNot { it.equals(artist, true) }
                ctx.getSharedPreferences("cm_settings", 0).edit().putString("recent_artists", JSONArray().apply { recentArtists.forEach { put(it) } }.toString()).apply()
                recentArtistToRemove = null
            }) { Text("Entfernen") } },
            dismissButton = { TextButton(onClick = { recentArtistToRemove = null }) { Text("Abbrechen") } }
        )
    }
    if (recentBookToRemove != null) {
        val bookKey = recentBookToRemove!!
        AlertDialog(
            onDismissRequest = { recentBookToRemove = null },
            title = { Text("Hörbuch entfernen?") },
            text = { Text("«${bookKey.substringAfterLast("/")}» aus «Fortsetzen» entfernen?") },
            confirmButton = { TextButton(onClick = {
                val prefs = ctx.getSharedPreferences("cm_audiobooks", 0)
                val remaining = runCatching {
                    val array = JSONArray(prefs.getString("recent_books", "[]") ?: "[]")
                    JSONArray().apply { for (i in 0 until array.length()) { val item = array.getJSONObject(i); if (item.optString("bookKey") != bookKey) put(item) } }
                }.getOrDefault(JSONArray())
                prefs.edit().putString("recent_books", remaining.toString()).apply()
                audiobookRecent = audiobookRecent.filterNot { it.bookKey == bookKey }
                recentBookToRemove = null
            }) { Text("Entfernen") } },
            dismissButton = { TextButton(onClick = { recentBookToRemove = null }) { Text("Abbrechen") } }
        )
    }

    BackHandler(enabled = showExpandedPlayer || selectedMusicFolder != null || selectedArtist != null || activePlaylist != null || selectedAudiobookAlbum != null || selectedAudiobookVolume != null || homeTab == 1) {
        when {
            showExpandedPlayer -> showExpandedPlayer = false
            selectedMusicFolder != null -> selectedMusicFolder = selectedMusicFolder!!.substringBeforeLast("/", "").ifBlank { null }
            selectedAudiobookVolume != null -> selectedAudiobookVolume = null
            selectedAudiobookAlbum != null -> selectedAudiobookAlbum = null
            selectedArtist != null && selectedArtistAlbum != null -> selectedArtistAlbum = null
            selectedArtist != null -> selectedArtist = null
            activePlaylist != null -> { activePlaylist = null; playlistEditMode = false }
            homeTab == 1 -> { searchQuery = ""; homeTab = 0 }
        }
    }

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
            val loadedTracks = withContext(Dispatchers.IO) {
                val libraryFile = ctx.getFileStreamPath("cloudmusic_tracks.json")
                if (!libraryFile.isFile) emptyList() else {
                    readTrackLibrary(ctx, "cloudmusic_tracks.json")
                }
            }
            cloudTracks = loadedTracks
            if (loadedTracks.isNotEmpty()) status = "${loadedTracks.size} Titel aus gespeicherter Bibliothek geladen."
        } catch (_: Exception) { }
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
        var startupWait = 0
        var observedRunning = false
        while (true) {
            val running = scanPrefs.getBoolean("running", false)
            val finished = scanPrefs.getBoolean("finished", false)
            val scanStatus = scanPrefs.getString("status", null)
            if (running) observedRunning = true
            // Playergetrennter Scan-Status wird direkt aus den jeweiligen Einstellungen angezeigt.
            if (finished) {
                try {
                    val loadedTracks = withContext(Dispatchers.IO) {
                        readTrackLibrary(ctx, "cloudmusic_tracks.json")
                    }
                    cloudTracks = loadedTracks
                    status = loadedTracks.size.toString() + " Titel geladen."
                    scanNotice = "OneDrive-Import abgeschlossen: ${cloudTracks.size} Musiktitel wurden geladen."
                    selectedTrackIds = emptySet()
                } catch (e: Exception) {
                    status = "Bibliothek konnte nicht geöffnet werden: " + (e.message ?: "")
                    scanNotice = "OneDrive-Import fehlgeschlagen: " + (e.message ?: "Bibliothek konnte nicht gelesen werden.")
                }
                busy = false
                break
            }
            if (!running && !finished && (observedRunning || startupWait >= 15)) {
                scanNotice = "OneDrive-Import fehlgeschlagen: " + (scanStatus ?: "Der Scan-Dienst konnte nicht gestartet werden.")
                busy = false; break
            }
            if (!running && !finished) startupWait++
            delay(1000)
        }
    }

    LaunchedEffect(Unit) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                val file = ctx.getFileStreamPath("cloudmusic_audiobooks.json")
                val tracks = if (!file.isFile) emptyList() else {
                    readTrackLibrary(ctx, "cloudmusic_audiobooks.json")
                }
                val resumeJson = ctx.getSharedPreferences("cm_audiobooks", 0).getString("recent_books", "[]") ?: "[]"
                val resumeArray = JSONArray(resumeJson)
                val recent = (0 until resumeArray.length()).map { i -> resumeArray.getJSONObject(i).let { AudiobookResume(it.getString("bookKey"), it.getString("trackId"), it.getString("volumeKey"), it.optLong("positionMs"), it.optLong("updatedAt")) } }.sortedByDescending { it.updatedAt }.take(10)
                tracks to recent
            }
            audiobookTracks = loaded.first
            audiobookRecent = loaded.second
            showResumePrompt = ctx.getSharedPreferences("cm_audiobooks", 0).getBoolean("sleep_expired", false)
        } catch (_: Exception) { }
    }

    LaunchedEffect(audiobookBusy) {
        if (!audiobookBusy) return@LaunchedEffect
        val scanPrefs = ctx.getSharedPreferences("cm_audiobook_scan", 0)
        var startupWait = 0
        var observedRunning = false
        while (true) {
            val running = scanPrefs.getBoolean("running", false)
            val finished = scanPrefs.getBoolean("finished", false)
            val scanStatus = scanPrefs.getString("status", null)
            if (running) observedRunning = true
            // Playergetrennter Scan-Status wird direkt aus den jeweiligen Einstellungen angezeigt.
            if (finished) {
                try {
                    val loadedTracks = withContext(Dispatchers.IO) {
                        readTrackLibrary(ctx, "cloudmusic_audiobooks.json")
                    }
                    audiobookTracks = loadedTracks
                    status = loadedTracks.size.toString() + " Hörbuchtitel geladen."
                    scanNotice = "Hörbuch-Import abgeschlossen: ${audiobookTracks.size} Titel wurden geladen."
                } catch (e: Exception) {
                    status = "Hörbuchbibliothek konnte nicht geöffnet werden: " + (e.message ?: "")
                    scanNotice = "Hörbuch-Import fehlgeschlagen: " + (e.message ?: "Bibliothek konnte nicht gelesen werden.")
                }
                audiobookBusy = false
                break
            }
            if (!running && !finished && (observedRunning || startupWait >= 15)) {
                scanNotice = "Hörbuch-Import fehlgeschlagen: " + (scanStatus ?: "Der Scan-Dienst konnte nicht gestartet werden.")
                audiobookBusy = false; break
            }
            if (!running && !finished) startupWait++
            delay(1000)
        }
    }

    LaunchedEffect(audiobookMode, homeTab) { ctx.getSharedPreferences("cm_settings", 0).edit().putBoolean("last_audiobook_mode", audiobookMode).putInt(if (audiobookMode) "last_audiobook_tab" else "last_music_tab", homeTab).apply() }
    LaunchedEffect(audiobookMode) {
        while (true) {
            val prefsName = if (audiobookMode) "cm_audiobooks" else "cm_sleep"
            val prefs = ctx.getSharedPreferences(prefsName, 0)
            if (prefs.getBoolean("sleep_expired", false)) showResumePrompt = true
            val deadline = prefs.getLong("sleep_deadline", 0L)
            sleepRemainingMs = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
            delay(1000)
        }
    }

    // Player status is event-driven. Polling every 300 ms used to recompose the
    // entire library screen even when the expanded player was closed.
    DisposableEffect(controller, audiobookController, audiobookMode) {
        val active = if (audiobookMode) audiobookController else controller
        if (active == null) {
            isPlaying = false
            shuffleEnabled = false
            repeatMode = Player.REPEAT_MODE_OFF
            playerPositionMs = 0L
            playerDurationMs = 0L
            if (audiobookMode) {
                audiobookMiniTitle = "Noch kein Hörbuch"
                audiobookNowBookKey = null
            }
            onDispose { }
        } else {
            fun syncMetadata() {
                val metadata = active.mediaMetadata
                if (audiobookMode) {
                    audiobookMiniTitle = metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
                        ?: metadata.title?.toString()?.takeIf { it.isNotBlank() }
                        ?: "Noch kein Hörbuch"
                    audiobookNowBookKey = metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
                } else {
                    metadata.title?.toString()?.takeIf { it.isNotBlank() }?.let { current = it }
                }
            }
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
                override fun onShuffleModeEnabledChanged(shuffleModeEnabledNow: Boolean) {
                    shuffleEnabled = shuffleModeEnabledNow
                }
                override fun onRepeatModeChanged(repeatModeNow: Int) { repeatMode = repeatModeNow }
                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) { syncMetadata() }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { syncMetadata() }
                override fun onPlaybackStateChanged(playbackState: Int) { syncMetadata() }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    status = "Wiedergabe fehlgeschlagen: ${error.errorCodeName}"
                    isPlaying = false
                }
            }
            active.addListener(listener)
            isPlaying = active.isPlaying
            shuffleEnabled = active.shuffleModeEnabled
            repeatMode = active.repeatMode
            syncMetadata()
            onDispose { active.removeListener(listener) }
        }
    }

    // Position is only refreshed while the expanded player is visible. The
    // library itself therefore stays idle between user interactions.
    LaunchedEffect(controller, audiobookController, audiobookMode, showExpandedPlayer) {
        if (!showExpandedPlayer) return@LaunchedEffect
        while (true) {
            val active = if (audiobookMode) audiobookController else controller
            playerPositionMs = active?.currentPosition?.coerceAtLeast(0L) ?: 0L
            playerDurationMs = active?.duration?.takeIf { it > 0L } ?: 0L
            val sleepPrefsName = if (audiobookMode) "cm_audiobooks" else "cm_sleep"
            val sleepDeadline = ctx.getSharedPreferences(sleepPrefsName, 0).getLong("sleep_deadline", 0L)
            sleepRemainingMs = (sleepDeadline - System.currentTimeMillis()).coerceAtLeast(0L)
            delay(500)
        }
    }

    fun openOneDriveFolderPicker(targetAudiobook: Boolean) {
        // The target is selected explicitly, independently of the currently visible player.
        folderTargetAudiobook = targetAudiobook
        scope.launch {
            if (busy || audiobookBusy) {
                status = if (busy) "Die Musikbibliothek wird noch geladen. Bitte kurz warten."
                    else "Die Hörbuchbibliothek wird noch geladen. Bitte kurz warten."
                return@launch
            }
            try {
                if (!ctx.getSharedPreferences("cm_onedrive", 0).contains("refresh_token")) {
                    status = "Microsoft-Anmeldung wird geöffnet …"
                    oneDrive.signIn()
                }
                status = "OneDrive-Ordner werden geladen …"
                folderStack = listOf(null to "OneDrive")
                folders = oneDrive.listFolders()
                folderDialog = true
                status = "Bitte den Ordner für " + (if (targetAudiobook) "Hörbücher" else "Musik") + " auswählen."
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

    fun musicFolders(track: CloudTrack): List<String> =
        track.name.substringBeforeLast(" · ", "").split("/").filter { it.isNotBlank() }
            .dropWhile { it.equals("Sound", true) }

    fun artistOf(track: CloudTrack): String {
        val parts = musicFolders(track)
        return if (parts.size >= 2) parts[parts.size - 2] else parts.firstOrNull() ?: "Unbekannter Interpret"
    }
    fun albumOf(track: CloudTrack): String = musicFolders(track).lastOrNull().orEmpty()
    // Build reusable library indexes away from the UI thread. The home screen
    // and playlist artwork must not repeatedly scan the complete library.
    data class MusicIndex(
        val artists: List<String> = emptyList(),
        val tracksById: Map<String, CloudTrack> = emptyMap(),
        val tracksByArtist: Map<String, List<CloudTrack>> = emptyMap(),
        val albumEntries: List<Pair<String, String>> = emptyList(),
        val folderPaths: List<String> = emptyList(),
        val tracksByFolder: Map<String, List<CloudTrack>> = emptyMap(),
        val tracksByFolderTree: Map<String, List<CloudTrack>> = emptyMap()
    )
    var musicIndex by remember { mutableStateOf(MusicIndex()) }
    LaunchedEffect(cloudTracks) {
        val snapshot = cloudTracks
        val built = withContext(Dispatchers.Default) {
            val byArtist = snapshot.groupBy { artistOf(it) }
            val albumPairs = byArtist.flatMap { (artist, tracks) ->
                tracks.asSequence().map { albumOf(it) }.filter { it.isNotBlank() }
                    .distinct().map { artist to it }.toList()
            }.sortedBy { it.second.lowercase() }
            val exactFolders = linkedMapOf<String, MutableList<CloudTrack>>()
            val folderTrees = linkedMapOf<String, MutableList<CloudTrack>>()
            snapshot.forEach { track ->
                val parts = musicFolders(track)
                if (parts.isNotEmpty()) {
                    val fullPath = parts.joinToString("/")
                    exactFolders.getOrPut(fullPath) { mutableListOf() }.add(track)
                    for (depth in 1..parts.size) {
                        val prefix = parts.take(depth).joinToString("/")
                        folderTrees.getOrPut(prefix) { mutableListOf() }.add(track)
                    }
                }
            }
            MusicIndex(
                artists = byArtist.keys.sortedBy { it.lowercase() },
                tracksById = snapshot.associateBy { it.id },
                tracksByArtist = byArtist,
                albumEntries = albumPairs,
                folderPaths = exactFolders.keys.sortedBy { it.lowercase() },
                tracksByFolder = exactFolders.mapValues { (_, tracks) -> tracks.sortedBy { it.name.lowercase() } },
                tracksByFolderTree = folderTrees.mapValues { (_, tracks) -> tracks.distinctBy { it.id } }
            )
        }
        musicIndex = built
    }
    // OneDrive download URLs are short-lived. Get a fresh URL for the
    // selected online track before handing it to ExoPlayer. Offline tracks
    // remain local and do not need a network request.
    suspend fun refreshSelectedTrack(track: CloudTrack): CloudTrack {
        if (offlineStorage.uriFor(track.id) != null) return track
        return runCatching {
            track.copy(streamUrl = oneDrive.refreshStreamUrl(track.id))
        }.getOrElse { track }
    }
    fun recordRecentArtist(artist: String) {
        recentArtists = (listOf(artist) + recentArtists.filterNot { it.equals(artist, true) }).take(20)
        val json = JSONArray().apply { recentArtists.forEach { put(it) } }
        ctx.getSharedPreferences("cm_settings", 0).edit().putString("recent_artists", json.toString()).apply()
    }
    fun stopOtherPlayer(forAudiobook: Boolean) {
        if (forAudiobook) controller?.pause() else audiobookController?.pause()
    }
    fun playArtistRandom(artist: String) {
        singleTrackDisplay = false
        val matches = musicIndex.tracksByArtist[artist].orEmpty().shuffled()
        val player = controller ?: return
        val media = matches.map { track -> MediaItem.Builder().setMediaId(track.id).setUri(offlineUri(track)).setMediaMetadata(MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artist).setAlbumTitle(albumOf(track)).build()).build() }
        stopOtherPlayer(false); player.setMediaItems(media); player.prepare(); player.play(); recordRecentArtist(artist); current = "Zufallswiedergabe · " + artist; selectedArtist = null
    }
    fun playArtistAlbumTrack(artist: String, album: String, selectedTrack: CloudTrack) {
        singleTrackDisplay = false
        val tracks = musicIndex.tracksByArtist[artist].orEmpty().filter { albumOf(it).equals(album, true) }.sortedBy { it.name.lowercase() }
        val start = tracks.indexOfFirst { it.id == selectedTrack.id }
        if (start < 0 || tracks.isEmpty()) { status = "Der ausgewählte Albumtitel ist nicht verfügbar."; return }
        val player = controller ?: run { status = "Player startet noch."; return }
        scope.launch {
            val ready = refreshSelectedTrack(selectedTrack)
            val queue = tracks.map { if (it.id == selectedTrack.id) ready else it }
            val media = queue.map { track -> MediaItem.Builder().setMediaId(track.id).setUri(offlineUri(track)).setMediaMetadata(MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artist).setAlbumTitle(album).build()).build() }
            if (controller !== player) return@launch
            stopOtherPlayer(false)
            player.setMediaItems(media, start, 0L)
            player.prepare()
            player.seekTo(start, 0L)
            player.playWhenReady = true
            player.play()
            recordRecentArtist(artist)
            current = selectedTrack.name.substringAfterLast(" · ")
        }
    }
    fun playPlaylistTrack(playlistName: String, selectedTrackId: String) {
        singleTrackDisplay = false
        val tracks = playlists[playlistName].orEmpty().mapNotNull { musicIndex.tracksById[it] }
        if (tracks.isEmpty()) { status = "Diese Playlist enthält keine verfügbaren Titel."; return }
        val start = tracks.indexOfFirst { it.id == selectedTrackId }.coerceAtLeast(0)
        val selected = tracks[start]
        val player = controller ?: run { status = "Player startet noch."; return }
        scope.launch {
            val ready = refreshSelectedTrack(selected)
            val queue = tracks.map { if (it.id == selected.id) ready else it }
            val media = queue.map { track ->
                MediaItem.Builder().setMediaId(track.id).setUri(offlineUri(track)).setMediaMetadata(
                    MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artistOf(track)).setAlbumTitle(albumOf(track)).build()
                ).build()
            }
            if (controller !== player) return@launch
            stopOtherPlayer(false)
            player.setMediaItems(media, start, 0L)
            player.prepare()
            player.seekTo(start, 0L)
            player.play()
            current = selected.name.substringAfterLast(" · ")
            recordRecentArtist(artistOf(selected))
        }
    }
    fun audiobookParts(track: CloudTrack): List<String> =
        track.name.substringBeforeLast(" · ").split("/").filter { it.isNotBlank() }
            .dropWhile { it.equals("Hörbücher", true) }

    // The configured audiobook layout is Buch/Bände/Titel.mp3; it does not
    // contain an author folder, so never mistake the root or book folder for an author.
    fun audiobookAuthor(track: CloudTrack): String = ""
    fun audiobookBookKey(track: CloudTrack): String = audiobookParts(track).firstOrNull() ?: track.name.substringBeforeLast(" · ")
    fun audiobookVolumeKey(track: CloudTrack): String = audiobookParts(track).take(2).joinToString("/").ifBlank { audiobookBookKey(track) }
    fun playAudiobookVolume(bookKey: String, volumeKey: String, selectedTrackId: String, positionMs: Long = 0L) {
        val group = audiobookTracks.filter { audiobookBookKey(it) == bookKey && audiobookVolumeKey(it) == volumeKey }.sortedBy { it.name.lowercase() }
        if (group.isEmpty()) { status = "Die Hörbuchkapitel konnten nicht gefunden werden."; return }
        val start = group.indexOfFirst { it.id == selectedTrackId }.coerceAtLeast(0)
        val p = audiobookController ?: run { status = "Hörbuchplayer verbindet sich noch."; return }
        scope.launch {
            // Refresh the selected chapter and the next chapters together. ExoPlayer can
            // then preload playable URLs instead of discovering an expired OneDrive URL
            // only when the next chapter is due.
            val readyGroup = coroutineScope {
                group.mapIndexed { index, item ->
                    async(Dispatchers.IO) {
                        val distance = index - start
                        if (distance in 0..3 && offlineStorage.uriFor(item.id) == null) {
                            runCatching { item.copy(streamUrl = oneDrive.refreshStreamUrl(item.id)) }.getOrDefault(item)
                        } else item
                    }
                }.awaitAll()
            }
            if (readyGroup[start].streamUrl == group[start].streamUrl && offlineStorage.uriFor(group[start].id) == null) {
                status = "OneDrive-Link konnte nicht erneuert werden. Wiedergabe wird mit dem gespeicherten Link versucht."
            }
            val media = readyGroup.map { item ->
                MediaItem.Builder().setMediaId(item.id).setUri(offlineUri(item))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(item.name.substringAfterLast(" · "))
                        .setArtist(volumeKey).setAlbumTitle(bookKey).build()).build()
            }
            if (audiobookController !== p) return@launch
            stopOtherPlayer(true)
            p.setMediaItems(media, start, positionMs.coerceAtLeast(0L))
            p.prepare()
            p.seekTo(start, positionMs.coerceAtLeast(0L))
            p.play()
            status = "Hörbuch wird fortgesetzt …"
        }
    }
    fun resumeAudiobook(bookKey: String) {
        val prefs = ctx.getSharedPreferences("cm_audiobooks", 0)
        val latest = runCatching {
            val array = JSONArray(prefs.getString("recent_books", "[]") ?: "[]")
            (0 until array.length()).map { i ->
                array.getJSONObject(i).let { AudiobookResume(it.getString("bookKey"), it.getString("trackId"), it.getString("volumeKey"), it.optLong("positionMs"), it.optLong("updatedAt")) }
            }.sortedByDescending { it.updatedAt }
        }.getOrDefault(audiobookRecent)
        audiobookRecent = latest
        val saved = latest.firstOrNull { it.bookKey == bookKey } ?: return
        if (audiobookTracks.none { it.id == saved.trackId }) {
            status = "Das Hörbuch ist noch nicht vollständig geladen. Bitte kurz warten und erneut auf Fortsetzen tippen."
            return
        }
        if (audiobookController == null) {
            status = "Hörbuchplayer verbindet sich noch. Bitte gleich erneut auf Fortsetzen tippen."
            return
        }
        playAudiobookVolume(saved.bookKey, saved.volumeKey, saved.trackId, saved.positionMs)
        status = "Setze «${saved.bookKey.substringAfterLast("/")}» an der gespeicherten Stelle fort."
    }

    LaunchedEffect(audiobookController, audiobookTracks) {
        runCatching {
            val array = JSONArray(ctx.getSharedPreferences("cm_audiobooks", 0).getString("recent_books", "[]") ?: "[]")
            audiobookRecent = (0 until array.length()).map { i ->
                array.getJSONObject(i).let { AudiobookResume(it.getString("bookKey"), it.getString("trackId"), it.getString("volumeKey"), it.optLong("positionMs"), it.optLong("updatedAt")) }
            }.sortedByDescending { it.updatedAt }.take(10)
        }
    }

    fun playCloud(index: Int) {
        singleTrackDisplay = true
        val player = controller ?: run { status = "Player startet noch."; return }
        val selectedTrack = cloudTracks[index]
        val artist = artistOf(selectedTrack)
        val queue = if (continueArtist) listOf(selectedTrack) + cloudTracks.filter { it.id != selectedTrack.id && artistOf(it).equals(artist, true) }.shuffled() else listOf(selectedTrack)
        scope.launch {
            val ready = refreshSelectedTrack(selectedTrack)
            val readyQueue = queue.map { if (it.id == selectedTrack.id) ready else it }
            val media = readyQueue.map { track ->
                val metadata = MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · ")).setArtist(artistOf(track)).setAlbumTitle(albumOf(track)).build()
                MediaItem.Builder().setMediaId(track.id).setUri(offlineUri(track)).setMediaMetadata(metadata).build()
            }
            if (controller !== player) return@launch
            stopOtherPlayer(false); player.setMediaItems(media, 0, 0L); player.prepare(); player.seekTo(0, 0L); player.play()
            current = selectedTrack.name.substringAfterLast(" · ")
            recordRecentArtist(artist)
            recentTracks = (listOf(selectedTrack.id) + recentTracks.filter { it != selectedTrack.id }).take(12)
            ctx.getSharedPreferences("cm_settings", 0).edit().putStringSet("recent_tracks", recentTracks.toSet()).apply()
        }
    }

    fun playMusicFolderTrack(folderPath: String, selectedTrack: CloudTrack) {
        singleTrackDisplay = false
        val player = controller ?: run { status = "Player startet noch."; return }
        val folderTracks = musicIndex.tracksByFolder[folderPath].orEmpty()
        if (folderTracks.isEmpty()) { status = "In diesem Ordner wurden keine Titel gefunden."; return }
        val start = folderTracks.indexOfFirst { it.id == selectedTrack.id }.coerceAtLeast(0)
        scope.launch {
            val ready = refreshSelectedTrack(selectedTrack)
            val queue = folderTracks.map { if (it.id == selectedTrack.id) ready else it }
            val media = queue.map { track ->
                MediaItem.Builder().setMediaId(track.id).setUri(offlineUri(track))
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(track.name.substringAfterLast(" · "))
                        .setArtist(artistOf(track)).setAlbumTitle(albumOf(track)).build())
                    .build()
            }
            if (controller !== player) return@launch
            stopOtherPlayer(false)
            player.setMediaItems(media, start, 0L)
            player.prepare()
            player.seekTo(start, 0L)
            player.playWhenReady = true
            player.play()
            current = selectedTrack.name.substringAfterLast(" · ")
            recordRecentArtist(artistOf(selectedTrack))
        }
    }

    if (selectedArtist != null) { /* artist dialog follows below */ }
    if (showSettings) AlertDialog(
        onDismissRequest = { showSettings = false },
        title = { Text("Einstellungen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("Interpret weiterspielen")
                        Text("Nach Album oder Titel weitere Songs dieses Interpreten zufällig abspielen.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                    Switch(checked = continueArtist, onCheckedChange = {
                        continueArtist = it
                        ctx.getSharedPreferences("cm_settings", 0).edit().putBoolean("continue_artist", it).apply()
                    })
                }
                OutlinedButton(onClick = {
                    artworkDiagnosticsText = ArtworkDiagnostics.snapshot()
                    showArtworkDiagnostics = true
                }, modifier = Modifier.fillMaxWidth()) { Text("Bild-Ladezeiten prüfen") }
            }
        },
        confirmButton = { TextButton(onClick = { showSettings = false }) { Text("Fertig") } }
    )
    if (showArtworkDiagnostics) AlertDialog(
        onDismissRequest = { showArtworkDiagnostics = false },
        title = { Text("Bilddiagnose") },
        text = {
            Column {
                Text("Öffne die Ordnerübersicht und einige Ordner. Danach hier erneut prüfen.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                Spacer(Modifier.height(8.dp))
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(artworkDiagnosticsText, style = MaterialTheme.typography.bodySmall, color = Color.White)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val clipboard = ctx.getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CloudMusic Bilddiagnose", artworkDiagnosticsText))
                android.widget.Toast.makeText(ctx, "Diagnose kopiert", android.widget.Toast.LENGTH_SHORT).show()
            }) { Text("Kopieren") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    ArtworkDiagnostics.reset()
                    artworkDiagnosticsText = ArtworkDiagnostics.snapshot()
                }) { Text("Zurücksetzen") }
                TextButton(onClick = {
                    artworkDiagnosticsText = ArtworkDiagnostics.snapshot()
                }) { Text("Aktualisieren") }
                TextButton(onClick = { showArtworkDiagnostics = false }) { Text("Schliessen") }
            }
        }
    )
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF1ED760), background = Color(0xFF101411))) {

    if (selectedAlbumForPlaylist != null) {
        val albumSelection = selectedAlbumForPlaylist!!
        AlertDialog(
            onDismissRequest = { selectedAlbumForPlaylist = null },
            title = { Text("Album zu Playlist hinzufügen") },
            text = {
                Column {
                    Text("«" + albumSelection.first + "» · " + albumSelection.second.size + " Titel", color = Color.LightGray)
                    if (playlists.isEmpty()) Text("Es gibt noch keine Playlist. Erstelle zuerst eine Playlist.")
                    else playlists.keys.sortedBy { it.lowercase() }.forEach { playlist ->
                        TextButton(onClick = {
                            val updated = playlists.toMutableMap()
                            updated[playlist] = (updated[playlist].orEmpty() + albumSelection.second).distinct()
                            playlists = updated
                            val arr = JSONArray()
                            playlists.forEach { (title, ids) -> val idArray = JSONArray(); ids.forEach { idArray.put(it) }; arr.put(org.json.JSONObject().put("name", title).put("ids", idArray)) }
                            ctx.getSharedPreferences("cm_playlists", 0).edit().putString("items", arr.toString()).apply()
                            selectedAlbumForPlaylist = null
                            status = "Album «" + albumSelection.first + "» mit " + albumSelection.second.size + " Titeln zu «" + playlist + "» hinzugefügt."
                        }, modifier = Modifier.fillMaxWidth()) { Text(playlist) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selectedAlbumForPlaylist = null }) { Text("Abbrechen") } }
        )
    }
    if (selectedTrackForPlaylist != null) {
        val track = selectedTrackForPlaylist!!
        AlertDialog(
            onDismissRequest = { selectedTrackForPlaylist = null },
            title = { Text("Zu Playlist hinzufügen") },
            text = {
                if (playlists.isEmpty()) Text("Es gibt noch keine Playlist. Erstelle zuerst eine Playlist in der Bibliothek.")
                else Column {
                    Text(track.name.substringAfterLast(" · "), color = Color.Gray)
                    playlists.keys.sortedBy { it.lowercase() }.forEach { playlist ->
                        TextButton(onClick = {
                            val updated = playlists.toMutableMap()
                            updated[playlist] = (updated[playlist].orEmpty() + track.id).distinct()
                            playlists = updated
                            val arr = JSONArray()
                            playlists.forEach { (title, ids) -> val idArray = JSONArray(); ids.forEach { idArray.put(it) }; arr.put(org.json.JSONObject().put("name", title).put("ids", idArray)) }
                            ctx.getSharedPreferences("cm_playlists", 0).edit().putString("items", arr.toString()).apply()
                            selectedTrackForPlaylist = null
                            status = "Titel zu «$playlist» hinzugefügt."
                        }, modifier = Modifier.fillMaxWidth()) { Text(playlist) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selectedTrackForPlaylist = null }) { Text("Schliessen") } }
        )
    }
    if (showCreatePlaylist) {
        AlertDialog(onDismissRequest = { showCreatePlaylist = false }, title = { Text("Neue Playlist") }, text = {
            OutlinedTextField(value = playlistName, onValueChange = { playlistName = it }, label = { Text("Playlistname") }, singleLine = true)
        }, confirmButton = { TextButton(enabled = playlistName.isNotBlank(), onClick = {
            val name = playlistName.trim()
            if (name.isNotEmpty() && !playlists.containsKey(name)) {
                playlists = playlists + (name to emptyList())
                val arr = JSONArray()
                playlists.forEach { (title, ids) -> val idArray = JSONArray(); ids.forEach { idArray.put(it) }; arr.put(org.json.JSONObject().put("name", title).put("ids", idArray)) }
                ctx.getSharedPreferences("cm_playlists", 0).edit().putString("items", arr.toString()).apply()
                selectedTrackIds = emptySet(); showCreatePlaylist = false; status = "Playlist «$name» erstellt."
            }
        }) { Text("Erstellen") } }, dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("Abbrechen") } })
    }
    if (playlistToDelete != null) {
        val deleting = playlistToDelete!!
        AlertDialog(onDismissRequest = { playlistToDelete = null }, title = { Text("Playlist löschen?") }, text = { Text("«$deleting» wird dauerhaft aus deinen Playlists entfernt.") }, confirmButton = { TextButton(onClick = {
            playlists = playlists - deleting
            val arr = JSONArray()
            playlists.forEach { (title, trackIds) -> val ids = JSONArray(); trackIds.forEach { ids.put(it) }; arr.put(org.json.JSONObject().put("name", title).put("ids", ids)) }
            ctx.getSharedPreferences("cm_playlists", 0).edit().putString("items", arr.toString()).apply()
            if (activePlaylist == deleting) { activePlaylist = null; playlistEditMode = false }
            playlistToDelete = null
            status = "Playlist gelöscht."
        }) { Text("Löschen", color = Color(0xFFFF6B6B)) } }, dismissButton = { TextButton(onClick = { playlistToDelete = null }) { Text("Abbrechen") } })
    }
    if (showRenamePlaylist && activePlaylist != null) {
        AlertDialog(onDismissRequest = { showRenamePlaylist = false }, title = { Text("Playlist umbenennen") }, text = {
            OutlinedTextField(value = renamePlaylistName, onValueChange = { renamePlaylistName = it }, label = { Text("Neuer Name") }, singleLine = true)
        }, confirmButton = { TextButton(enabled = renamePlaylistName.isNotBlank(), onClick = {
            val oldName = activePlaylist!!
            val newName = renamePlaylistName.trim()
            if (newName.isNotBlank() && (newName == oldName || !playlists.containsKey(newName))) {
                val updated = playlists.toMutableMap()
                val ids = updated.remove(oldName).orEmpty()
                updated[newName] = ids
                playlists = updated
                val arr = JSONArray()
                playlists.forEach { (title, trackIds) -> val idArray = JSONArray(); trackIds.forEach { idArray.put(it) }; arr.put(org.json.JSONObject().put("name", title).put("ids", idArray)) }
                ctx.getSharedPreferences("cm_playlists", 0).edit().putString("items", arr.toString()).apply()
                activePlaylist = newName
                showRenamePlaylist = false
                status = "Playlist umbenannt."
            }
        }) { Text("Speichern") } }, dismissButton = { TextButton(onClick = { showRenamePlaylist = false }) { Text("Abbrechen") } })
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
    if (artworkNotice != null) {
        AlertDialog(
            onDismissRequest = { artworkNotice = null },
            title = { Text(if (artworkNotice!!.contains("nicht erfolgreich")) "Bildersuche fehlgeschlagen" else "Bildersuche abgeschlossen") },
            text = { Text(artworkNotice!!) },
            confirmButton = { TextButton(onClick = { artworkNotice = null }) { Text("OK") } }
        )
    }
    if (showRepeatOptions) {
        val activePlayer = if (audiobookMode) audiobookController else controller
        AlertDialog(
            onDismissRequest = { showRepeatOptions = false },
            title = { Text("Wiederholung") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Aktuell: " + when (repeatMode) {
                        1 -> "Nur diesen Titel wiederholen"
                        2 -> "Alle Titel wiederholen"
                        else -> "Aus"
                    }, color = Color.LightGray)
                    TextButton(onClick = {
                        activePlayer?.repeatMode = 2
                        repeatMode = 2
                        showRepeatOptions = false
                    }, modifier = Modifier.fillMaxWidth()) { Text("Alle Titel wiederholen", color = Color(0xFF1ED760)) }
                    TextButton(onClick = {
                        activePlayer?.repeatMode = 1
                        repeatMode = 1
                        showRepeatOptions = false
                    }, modifier = Modifier.fillMaxWidth()) { Text("Nur diesen Titel wiederholen", color = Color(0xFF1ED760)) }
                    TextButton(onClick = {
                        activePlayer?.repeatMode = 0
                        repeatMode = 0
                        showRepeatOptions = false
                    }, modifier = Modifier.fillMaxWidth()) { Text("Wiederholung ausschalten", color = Color.White) }
                }
            },
            confirmButton = { TextButton(onClick = { showRepeatOptions = false }) { Text("Schliessen") } }
        )
    }
    if (showSleepTimer) {
        val prefsName = if (audiobookMode) "cm_audiobooks" else "cm_sleep"
        val remaining = sleepRemainingMs
        val active = remaining > 0L
        AlertDialog(
            onDismissRequest = { showSleepTimer = false },
            title = { Text("Sleeptimer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (active) {
                        Text("Restzeit: ${remaining / 60000L} min ${(remaining % 60000L) / 1000L} sec", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleMedium)
                    } else {
                        Text("Player nach $sleepMinutes Minuten anhalten")
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        listOf(10, 15, 30, 60).forEach { minutes ->
                            TextButton(onClick = { sleepMinutes = minutes }, modifier = Modifier.weight(1f)) {
                                Text(if (minutes == 60) "1h" else "$minutes min", color = if (sleepMinutes == minutes) Color(0xFF1ED760) else Color.White, maxLines = 1)
                            }
                        }
                    }
                    Text("Eigene Zeit: $sleepMinutes Minuten", color = Color.LightGray)
                    Slider(value = sleepMinutes.toFloat(), onValueChange = { sleepMinutes = it.toInt().coerceIn(1, 90) }, valueRange = 1f..90f)
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (active) TextButton(onClick = {
                        val service = if (audiobookMode) AudiobookPlaybackService::class.java else PlaybackService::class.java
                        ctx.startService(Intent(ctx, service).setAction(AudiobookPlaybackService.ACTION_CANCEL_TIMER))
                        sleepRemainingMs = 0L
                        showSleepTimer = false
                    }) { Text("Deaktivieren", color = Color(0xFFFF6B6B)) }
                    TextButton(onClick = {
                        val service = if (audiobookMode) AudiobookPlaybackService::class.java else PlaybackService::class.java
                        ctx.startService(Intent(ctx, service).setAction(AudiobookPlaybackService.ACTION_START_TIMER).putExtra(AudiobookPlaybackService.EXTRA_MINUTES, sleepMinutes))
                        showSleepTimer = false
                        status = "Sleeptimer auf $sleepMinutes Minuten gestellt."
                    }) { Text(if (active) "Neu starten" else "Starten", color = Color(0xFF1ED760)) }
                }
            },
            dismissButton = { TextButton(onClick = { showSleepTimer = false }) { Text("Schliessen") } }
        )
    }
    if (showResumePrompt) {
        val prefsName = if (audiobookMode) "cm_audiobooks" else "cm_sleep"
        AlertDialog(
            onDismissRequest = {
                ctx.getSharedPreferences(prefsName, 0).edit().putBoolean("sleep_expired", false).putLong("sleep_deadline", 0L).apply()
                showResumePrompt = false
            },
            title = { Text("Sleeptimer abgelaufen") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Möchtest du beim Fortsetzen etwas zurückspringen?")
                    Text("$rewindMinutes Minuten zurück", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleMedium)
                    Slider(value = rewindMinutes.toFloat(), onValueChange = { rewindMinutes = it.toInt().coerceIn(0, 60) }, valueRange = 0f..60f)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val active = if (audiobookMode) audiobookController else controller
                    active?.let { it.seekTo((it.currentPosition - rewindMinutes * 60_000L).coerceAtLeast(0L)) }
                    ctx.getSharedPreferences(prefsName, 0).edit().putBoolean("sleep_expired", false).putLong("sleep_deadline", 0L).apply()
                    showResumePrompt = false
                }) { Text("Bestätigen", color = Color(0xFF1ED760)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    ctx.getSharedPreferences(prefsName, 0).edit().putBoolean("sleep_expired", false).putLong("sleep_deadline", 0L).apply()
                    showResumePrompt = false
                }) { Text("Nicht zurückspringen") }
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
                                        folderStack = folderStack.dropLast(1)
                                        val parent = folderStack.last()
                                        folders = oneDrive.listFolders(parent.first)
                                    }
                                }.padding(12.dp))
                            }
                        }
                        itemsIndexed(folders) { _, folder ->
                            Text("📁  ${folder.name}", modifier = Modifier.fillMaxWidth().clickable {
                                scope.launch {
                                    try {
                                        folderStack = folderStack + (folder.id to folder.name)
                                        folders = oneDrive.listFolders(folder.id)
                                    } catch (e: Exception) { status = e.message ?: "Ordner konnten nicht geladen werden." }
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
        Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Color(0xFF101411),
            bottomBar = {
                Column {
                    val miniTitle = if (audiobookMode) audiobookMiniTitle else current
                    Surface(Modifier.fillMaxWidth().clickable { showExpandedPlayer = true }, color = Color(0xFF173F37), shape = RoundedCornerShape(18.dp)) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Surface(Modifier.size(46.dp), shape = RoundedCornerShape(10.dp), color = Color(0xFF285A4E)) {
                                Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Icon(if (audiobookMode) Icons.Default.Headphones else Icons.Default.MusicNote, null, tint = Color.White) }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(miniTitle, color = Color.White, maxLines = 1, style = MaterialTheme.typography.titleSmall)
                            }
                            IconButton(onClick = { if (audiobookMode) audiobookController?.let { if (it.isPlaying) it.pause() else { stopOtherPlayer(audiobookMode); it.play() } } else controller?.let { if (it.isPlaying) it.pause() else { stopOtherPlayer(false); it.play() } } }) {
                                Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null, tint = Color(0xFF1ED760))
                            }
                        }
                    }
                    NavigationBar(containerColor = Color(0xFF171F1A), contentColor = Color.White) {
                        NavigationBarItem(selected = homeTab == 0 && selectedArtist == null, onClick = { activePlaylist = null; playlistEditMode = false; selectedArtist = null; selectedArtistAlbum = null; selectedMusicFolder = null; selectedAudiobookAlbum = null; selectedAudiobookVolume = null; searchQuery = ""; homeTab = 0 }, icon = { Icon(Icons.Default.Home, null) }, label = { Text("Start") })
                        NavigationBarItem(selected = homeTab == 1 && selectedArtist == null, onClick = { activePlaylist = null; playlistEditMode = false; selectedArtist = null; selectedArtistAlbum = null; selectedMusicFolder = null; homeTab = 1 }, icon = { Icon(Icons.Default.Search, null) }, label = { Text("Suchen") })
                        NavigationBarItem(selected = homeTab == 2 && selectedArtist == null, onClick = { activePlaylist = null; playlistEditMode = false; selectedArtist = null; selectedArtistAlbum = null; selectedMusicFolder = null; selectedAudiobookAlbum = null; selectedAudiobookVolume = null; searchQuery = ""; homeTab = 2 }, icon = { Icon(Icons.Default.LibraryMusic, null) }, label = { Text("Bibliothek") })
                    }
                }
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column {
                        Text("Tothify", style = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp), color = Color(0xFF17F96D))
                        Text(if (audiobookMode) "Deine Hörbücher. Deine Cloud." else "Deine Musik. Deine Cloud.", color = Color.LightGray)
                    }
                    Box {
                        IconButton(onClick = { menuExpanded = true }) { Icon(Icons.Default.Menu, contentDescription = "Menü", tint = Color.White) }
                        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                            DropdownMenuItem(text = { Text("Musikordner festlegen") }, onClick = { menuExpanded = false; openOneDriveFolderPicker(false) })
                            DropdownMenuItem(text = { Text("Hörbuchordner festlegen") }, onClick = { menuExpanded = false; openOneDriveFolderPicker(true) })
                            DropdownMenuItem(text = { Text("Datenbank aktualisieren") }, onClick = { menuExpanded = false; rescanSavedLibrary(audiobookMode) })
                            if (audiobookMode) {
                                DropdownMenuItem(
                                    text = { Text(if (audiobookArtworkBusy) "Hörbuchcover werden ergänzt …" else "Hörbuchbilder und Cover ergänzen") },
                                    enabled = !audiobookArtworkBusy && audiobookTracks.isNotEmpty(),
                                    onClick = {
                                        menuExpanded = false
                                        if (!audiobookArtworkBusy) scope.launch {
                                            audiobookArtworkBusy = true
                                            status = "Suche Hörbuchcover neu – Storytel und BookBeat zuerst …"
                                            try {
                                                val books = audiobookTracks.groupBy { audiobookBookKey(it) }.map { (bookKey, tracksForBook) ->
                                                    AudiobookArtworkManager.Book(
                                                        title = bookKey.substringAfterLast("/"),
                                                        author = tracksForBook.firstOrNull()?.let { audiobookAuthor(it) }.orEmpty(),
                                                        volumeTitles = tracksForBook.map { audiobookVolumeKey(it).substringAfterLast("/") }.distinct()
                                                    )
                                                }
                                                val result = audiobookArtworkManager.fillMissing(books, forceRefresh = true) { done, total ->
                                                    audiobookArtworkProgress = done to total
                                                }
                                                status = "Hörbuchcover neu gefunden/ersetzt: ${result.added}. Ohne passenden Treffer unverändert: ${result.skipped}."
                                                artworkNotice = "Die Hörbuch-Bildersuche ist vollständig abgeschlossen. ${result.added} Cover wurden gespeichert oder ersetzt; ${result.skipped} blieben mangels passendem Treffer unverändert."
                                            } catch (e: Exception) {
                                                status = "Hörbuchcover konnten nicht vollständig ergänzt werden: ${e.message ?: "Unbekannter Fehler"}"
                                                artworkNotice = "Die Hörbuch-Bildersuche war nicht erfolgreich abgeschlossen: ${e.message ?: "Unbekannter Fehler"}"
                                            } finally { audiobookArtworkBusy = false }
                                        }
                                    }
                                )
                            } else {
                                DropdownMenuItem(text = { Text(if (artworkBusy) "Bilder werden neu gesucht …" else "Bilder und Cover neu suchen") }, enabled = !artworkBusy && cloudTracks.isNotEmpty(), onClick = {
                                    menuExpanded = false
                                    if (!artworkBusy) scope.launch {
                                        artworkBusy = true
                                        status = "Vorhandene Künstlerbilder und Album-Cover werden ersetzt und neu gesucht …"
                                        try {
                                            val result = artworkManager.fillMissing(cloudTracks, forceRefresh = true) { done, total ->
                                                // Show the total immediately, then refresh the counter at the scan's throttled intervals.
                                                // ArtworkManager reports the initial (0, total), every 8 items, and the final count.
                                                artworkProgress = done to total
                                            }
                                            status = "Neusuche abgeschlossen: ${result.artistsAdded} Künstlerbilder, ${result.albumsAdded} Album-Cover neu gespeichert. Nicht gefundene Bilder bleiben leer."
                                            artworkNotice = "Die Bildersuche ist vollständig abgeschlossen. ${result.artistsAdded} Künstlerbilder und ${result.albumsAdded} Album-Cover wurden gespeichert oder ersetzt. Nicht gefundene Bilder blieben leer."
                                        } catch (e: Exception) {
                                            status = "Bilder konnten nicht vollständig ergänzt werden: ${e.message ?: "Unbekannter Fehler"}"
                                            artworkNotice = "Die Bildersuche war nicht erfolgreich abgeschlossen: ${e.message ?: "Unbekannter Fehler"}"
                                        } finally { artworkBusy = false }
                                    }
                                })
                            }
                            if (!audiobookMode) DropdownMenuItem(text = { Text("Einstellungen") }, onClick = { menuExpanded = false; showSettings = true })
                            DropdownMenuItem(text = { Text("Bibliothek zurücksetzen") }, onClick = { menuExpanded = false; showResetConfirm = true })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(bottom = 14.dp).height(48.dp).background(Color(0xFF202923), RoundedCornerShape(16.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(Modifier.weight(1f).fillMaxHeight().clickable { activePlaylist = null; playlistEditMode = false; audiobookMode = false; selectedArtist = null; selectedArtistAlbum = null; selectedMusicFolder = null; homeTab = 0 }, shape = RoundedCornerShape(12.dp), color = if (!audiobookMode) Color(0xFF1ED760) else Color.Transparent) {
                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text("♫  Musikplayer", color = if (!audiobookMode) Color(0xFF07140B) else Color.White) }
                    }
                    Surface(Modifier.weight(1f).fillMaxHeight().clickable { activePlaylist = null; playlistEditMode = false; audiobookMode = true; selectedArtist = null; selectedArtistAlbum = null; selectedMusicFolder = null; homeTab = 0 }, shape = RoundedCornerShape(12.dp), color = if (audiobookMode) Color(0xFF1ED760) else Color.Transparent) {
                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text("▣  Hörbuchplayer", color = if (audiobookMode) Color(0xFF07140B) else Color.White) }
                    }
                }
                if (selectedMusicFolder != null && !audiobookMode) {
                    val selectedPath = selectedMusicFolder!!
                    val folderName = selectedPath.substringAfterLast("/")
                    val folderPaths = musicIndex.folderPaths
                    val prefix = "$selectedPath/"
                    val childFolders = remember(folderPaths, selectedPath) {
                        folderPaths.filter { it.startsWith(prefix) }
                            .mapNotNull { path -> path.removePrefix(prefix).substringBefore("/").takeIf { it.isNotBlank() } }
                            .distinct().sortedBy { it.lowercase() }
                    }
                    val tracksInFolder = musicIndex.tracksByFolder[selectedPath].orEmpty().sortedBy { it.name.lowercase() }
                    val descendantTracks = musicIndex.tracksByFolderTree[selectedPath].orEmpty()
                    val folderOfflineKey = "music_folder:" + selectedPath
                    val hasSubfolders = childFolders.isNotEmpty()
                    Column(Modifier.weight(1f).fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(if (hasSubfolders) "Ordner" else "Album", color = Color.LightGray)
                        }
                        if (hasSubfolders) {
                            // Ordner mit Unterordnern verwenden exakt die Künstlerseiten-Struktur.
                            Column(
                                Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 112.dp),
                                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                            ) {
                                val folderHeaderImage by produceState<java.io.File?>(null, selectedPath, musicIndex.artists, musicIndex.albumEntries) {
                                    value = withContext(Dispatchers.Default) {
                                        val pathParts = selectedPath.split('/').filter { it.isNotBlank() }
                                        val streetrockIndex = pathParts.indexOfFirst { it.equals("Streetrock", ignoreCase = true) }
                                        val isStreetrockRoot = streetrockIndex == pathParts.lastIndex
                                        val isStreetrockArtistFolder = streetrockIndex >= 0 && streetrockIndex < pathParts.lastIndex
                                        val parentArtistName = selectedPath.substringBeforeLast('/', "").substringAfterLast('/')
                                        val artist = artworkManager.matchingArtist(folderName, musicIndex.artists)
                                        val parentArtist = artworkManager.matchingArtist(parentArtistName, musicIndex.artists)
                                        val album = artworkManager.matchingAlbum(folderName, musicIndex.albumEntries, parentArtist)
                                        when {
                                            isStreetrockRoot -> artist?.let { artworkManager.artistFile(it) }
                                            isStreetrockArtistFolder -> album?.let { artworkManager.albumFile(it.first, it.second) }
                                            else -> artist?.let { artworkManager.artistFile(it) }
                                                ?: album?.let { artworkManager.albumFile(it.first, it.second) }
                                        }
                                    }
                                }
                                val readyHeaderImage = folderHeaderImage
                                if (readyHeaderImage != null && readyHeaderImage.exists() && readyHeaderImage.length() > 0L) {
                                    ArtworkImage(readyHeaderImage, Modifier.size(150.dp), CircleShape, folderName.take(1).uppercase())
                                } else {
                                    Surface(Modifier.size(150.dp), shape = CircleShape, color = Color(0xFF1B2922)) {
                                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            Icon(Icons.Default.Folder, contentDescription = "Ordner", tint = Color(0xFF1ED760), modifier = Modifier.size(76.dp))
                                        }
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                                Text(folderName, color = Color.White, style = MaterialTheme.typography.headlineLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                Text("${childFolders.size} Ordner · ${descendantTracks.size} Titel", color = Color.LightGray)
                                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Spacer(Modifier.weight(1f))
                                    OfflineDownloadButton(
                                        enabled = offlineBusyKey == null && descendantTracks.isNotEmpty(),
                                        busy = offlineBusyKey == folderOfflineKey,
                                        progress = offlineProgress,
                                        contentDescription = "Ordner offline speichern",
                                        onClick = { toggleOfflineCollection(folderOfflineKey, "music_folder", folderName, descendantTracks) }
                                    )
                                }
                                Spacer(Modifier.height(18.dp))
                                Button(
                                    onClick = { playMusicFolderTrack(selectedPath, descendantTracks.firstOrNull() ?: return@Button) },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = descendantTracks.isNotEmpty()
                                ) {
                                    Icon(Icons.Default.Shuffle, null)
                                    Text("  Alle Titel zufällig abspielen")
                                }
                                Spacer(Modifier.height(14.dp))
                                val folderPathParts = remember(selectedPath) { selectedPath.split('/').filter { it.isNotBlank() } }
                                val streetrockIndex = remember(folderPathParts) { folderPathParts.indexOfFirst { it.equals("Streetrock", ignoreCase = true) } }
                                val isStreetrockRoot = streetrockIndex == folderPathParts.lastIndex
                                val isStreetrockArtistFolder = streetrockIndex >= 0 && streetrockIndex < folderPathParts.lastIndex
                                LazyRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    contentPadding = PaddingValues(horizontal = 2.dp)
                                ) {
                                    itemsIndexed(childFolders, key = { _, folder -> folder }) { _, folder ->
                                        val childPath = "$selectedPath/$folder"
                                        val folderImage by produceState<java.io.File?>(null, folder, musicIndex.artists, musicIndex.albumEntries, isStreetrockRoot, isStreetrockArtistFolder) {
                                            value = withContext(Dispatchers.Default) {
                                                val artist = artworkManager.matchingArtist(folder, musicIndex.artists)
                                                val parentArtistName = selectedPath.substringAfterLast('/')
                                                val parentArtist = artworkManager.matchingArtist(parentArtistName, musicIndex.artists)
                                                val album = artworkManager.matchingAlbum(folder, musicIndex.albumEntries, parentArtist)
                                                when {
                                                    isStreetrockRoot -> artist?.let { artworkManager.artistFile(it) }
                                                    isStreetrockArtistFolder -> album?.let { artworkManager.albumFile(it.first, it.second) }
                                                    else -> artist?.let { artworkManager.artistFile(it) }
                                                        ?: album?.let { artworkManager.albumFile(it.first, it.second) }
                                                }
                                            }
                                        }
                                        Column(
                                            Modifier.width(112.dp).combinedClickable(onClick = { selectedMusicFolder = childPath }, onLongClick = { selectedAlbumForPlaylist = folder to musicIndex.tracksByFolderTree[childPath].orEmpty().map { it.id } }),
                                            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
                                        ) {
                                            val readyFolderImage = folderImage
                                            if (readyFolderImage != null && readyFolderImage.exists() && readyFolderImage.length() > 0L) {
                                                ArtworkImage(readyFolderImage, Modifier.size(94.dp), CircleShape, folder.take(1).uppercase())
                                            } else {
                                                Surface(Modifier.size(94.dp), shape = CircleShape, color = Color(0xFF1B2922)) {
                                                    Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                                        Icon(Icons.Default.Folder, contentDescription = "Ordner $folder", tint = Color(0xFF1ED760), modifier = Modifier.size(42.dp))
                                                    }
                                                }
                                            }
                                            Spacer(Modifier.height(7.dp))
                                            Text(
                                                folder, color = Color.White, modifier = Modifier.height(54.dp),
                                                maxLines = 3, minLines = 3,
                                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                                style = MaterialTheme.typography.bodySmall,
                                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            // Ordner mit Titeln verwenden exakt die Albumseiten-Struktur.
                            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                                item {
                                    Column(Modifier.fillMaxWidth(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                        Spacer(Modifier.height(10.dp))
                                        val firstTrack = tracksInFolder.firstOrNull()
                                        val folderArtist = firstTrack?.let { artistOf(it) }.orEmpty()
                                        val folderAlbum = firstTrack?.let { albumOf(it) }.orEmpty()
                                        val folderArtwork = if (folderArtist.isNotBlank() && folderAlbum.isNotBlank()) artworkManager.albumFile(folderArtist, folderAlbum) else null
                                        if (folderArtwork != null && folderArtwork.exists() && folderArtwork.length() > 0L) {
                                            ArtworkImage(folderArtwork, Modifier.size(176.dp), CircleShape, "♪")
                                        } else {
                                            Surface(Modifier.size(176.dp), shape = CircleShape, color = Color(0xFF1B2922)) {
                                                Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                                    Icon(Icons.Default.Folder, contentDescription = "Ordner", tint = Color(0xFF1ED760), modifier = Modifier.size(88.dp))
                                                }
                                            }
                                        }
                                        Spacer(Modifier.height(14.dp))
                                        Text(folderName, color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        Spacer(Modifier.height(4.dp))
                                        Text("${tracksInFolder.size} Titel", color = Color.LightGray, style = MaterialTheme.typography.titleMedium)
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Spacer(Modifier.weight(1f))
                                            OfflineDownloadButton(
                                                enabled = offlineBusyKey == null && descendantTracks.isNotEmpty(),
                                                busy = offlineBusyKey == folderOfflineKey,
                                                progress = offlineProgress,
                                                contentDescription = "Ordner offline speichern",
                                                onClick = { toggleOfflineCollection(folderOfflineKey, "music_folder", folderName, descendantTracks) }
                                            )
                                        }
                                    }
                                }
                                itemsIndexed(tracksInFolder) { _, track ->
                                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Row(
                                            Modifier.weight(1f).clickable { playMusicFolderTrack(selectedPath, track) }.padding(10.dp),
                                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                        ) {
                                            Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760))
                                            Spacer(Modifier.width(12.dp))
                                            Text(track.name.substringAfterLast(" · "), color = Color.White, maxLines = 2)
                                        }
                                        Box {
                                            var expanded by remember(track.id) { mutableStateOf(false) }
                                            IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Weitere Optionen", tint = Color.White) }
                                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                                DropdownMenuItem(text = { Text("Zu Playlist hinzufügen") }, onClick = { expanded = false; selectedTrackForPlaylist = track })
                                            }
                                        }
                                    }
                                }
                                if (tracksInFolder.isEmpty()) {
                                    item { Text("In diesem Ordner wurden keine Titel gefunden.", color = Color.LightGray, modifier = Modifier.padding(12.dp)) }
                                }
                            }
                        }
                    }
                } else if (selectedArtist != null && !audiobookMode) {
                    val artist = selectedArtist!!
                    val artistTracks = musicIndex.tracksByArtist[artist].orEmpty()
                    val albums = musicIndex.albumEntries.asSequence().filter { it.first.equals(artist, true) }
                        .map { it.second }.distinct().sortedByDescending { artworkManager.releaseDate(artist, it) ?: "" }.toList()
                    val selectedAlbumTracks = selectedArtistAlbum?.let { album ->
                        cloudTracks.filter { artistOf(it).equals(artist, true) && albumOf(it).equals(album, true) }.sortedBy { it.name.lowercase() }
                    }.orEmpty()
                    Column(Modifier.weight(1f).fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(if (selectedArtistAlbum == null) "Künstler" else "Album", color = Color.LightGray)
                            Spacer(Modifier.weight(1f))
                            if (selectedArtistAlbum == null) {
                                IconButton(onClick = {
                                    favoriteArtists = if (favoriteArtists.any { it.equals(artist, true) }) favoriteArtists.filterNot { it.equals(artist, true) }.toSet() else favoriteArtists + artist
                                    ctx.getSharedPreferences("cm_settings", 0).edit().putStringSet("favorite_artists", favoriteArtists).apply()
                                }) { Icon(if (favoriteArtists.any { it.equals(artist, true) }) Icons.Default.Star else Icons.Default.StarBorder, "Künstlerfavorit", tint = Color(0xFFFFD54F)) }
                            } else {
                                val albumKey = artist + "|||" + selectedArtistAlbum.orEmpty()
                                IconButton(onClick = {
                                    favoriteAlbums = if (favoriteAlbums.contains(albumKey)) favoriteAlbums - albumKey else favoriteAlbums + albumKey
                                    ctx.getSharedPreferences("cm_settings", 0).edit().putStringSet("favorite_albums", favoriteAlbums).apply()
                                }) { Icon(if (favoriteAlbums.contains(albumKey)) Icons.Default.Star else Icons.Default.StarBorder, "Albumfavorit", tint = Color(0xFFFFD54F)) }
                            }
                        }
                        if (selectedArtistAlbum == null) {
                            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 112.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                ArtworkImage(artworkManager.artistFile(artist), Modifier.size(150.dp), CircleShape, artist.take(1).uppercase())
                                Spacer(Modifier.height(14.dp))
                                Text(artist, color = Color.White, style = MaterialTheme.typography.headlineLarge)
                                Text("${albums.size} Alben · ${artistTracks.size} Titel", color = Color.LightGray)
                                Spacer(Modifier.height(18.dp))
                                Button(onClick = { playArtistRandom(artist) }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Shuffle, null); Text("  Alle Titel zufällig abspielen") }
                                Spacer(Modifier.height(14.dp))
                                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    albums.forEach { album ->
                                        Column(Modifier.width(112.dp).combinedClickable(onClick = { selectedArtistAlbum = album }, onLongClick = { selectedAlbumForPlaylist = album to artistTracks.filter { albumOf(it) == album }.map { it.id } }), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                            ArtworkImage(artworkManager.albumFile(artist, album), Modifier.size(94.dp), CircleShape, "♪")
                                            Spacer(Modifier.height(7.dp))
                                            Text(album, color = Color.White, modifier = Modifier.height(54.dp), maxLines = 3, minLines = 3, textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodySmall, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        } else {
                            val album = selectedArtistAlbum!!
                            val tracks = selectedAlbumTracks
                            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                                item {
                                    Column(Modifier.fillMaxWidth(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                        Spacer(Modifier.height(10.dp))
                                        ArtworkImage(artworkManager.albumFile(artist, album), Modifier.size(176.dp), CircleShape, "♪")
                                        Spacer(Modifier.height(14.dp))
                                        Text(album, color = Color.White, style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        Spacer(Modifier.height(4.dp))
                                        Text(artist, color = Color.LightGray, style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Spacer(Modifier.weight(1f))
                                        val offlineKey = "music_album:" + artist + "|||" + album
                                        OfflineDownloadButton(
                                            enabled = offlineBusyKey == null,
                                            busy = offlineBusyKey == offlineKey,
                                            progress = offlineProgress,
                                            contentDescription = "Album offline speichern",
                                            onClick = { toggleOfflineCollection(offlineKey, "music_album", artist + " · " + album, tracks) }
                                        )
                                    }
                                }
                                itemsIndexed(tracks) { _, track ->
                                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Row(Modifier.weight(1f).clickable { playArtistAlbumTrack(artist, album, track) }.padding(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760))
                                            Spacer(Modifier.width(12.dp))
                                            Text(track.name.substringAfterLast(" · "), color = Color.White, maxLines = 2)
                                        }
                                        Box {
                                            var expanded by remember(track.id) { mutableStateOf(false) }
                                            IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Weitere Optionen", tint = Color.White) }
                                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                                DropdownMenuItem(text = { Text("Zu Playlist hinzufügen") }, onClick = { expanded = false; selectedTrackForPlaylist = track })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else when (homeTab) {
                    0 -> {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(homeVerticalScrollState), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            if (!audiobookMode) {
                                Text("ZULETZT GEHÖRTE KÜNSTLER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                if (recentArtists.isEmpty()) Text("Hier erscheinen Künstler, sobald du einen Titel startest.", color = Color.LightGray)
                                Row(Modifier.fillMaxWidth().horizontalScroll(recentArtistsRowState), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    recentArtists.take(20).forEach { artist ->
                                        Column(Modifier.width(88.dp).combinedClickable(onClick = { selectedArtist = artist; selectedArtistAlbum = null }, onLongClick = { recentArtistToRemove = artist }), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                            ArtworkImage(artworkManager.artistFile(artist), Modifier.size(76.dp), CircleShape, artist.take(1).uppercase())
                                            Spacer(Modifier.height(6.dp)); Text(artist, color = Color.White, modifier = Modifier.height(54.dp), maxLines = 3, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        }
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Text("FAVORITEN KÜNSTLER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                Row(Modifier.fillMaxWidth().horizontalScroll(favoriteArtistsRowState), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    favoriteArtists.sortedBy { it.lowercase() }.forEach { artist ->
                                        Column(Modifier.width(82.dp).clickable { selectedArtist = artist; selectedArtistAlbum = null }, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                            ArtworkImage(artworkManager.artistFile(artist), Modifier.size(76.dp), CircleShape, artist.take(1).uppercase())
                                            Spacer(Modifier.height(5.dp)); Text(artist, color = Color.White, modifier = Modifier.height(54.dp), maxLines = 3, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        }
                                    }
                                }
                                Text("FAVORITEN ALBEN", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                Row(Modifier.fillMaxWidth().horizontalScroll(favoriteAlbumsRowState), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    favoriteAlbums.sortedBy { it.substringAfter("|||").lowercase() }.forEach { key ->
                                        val artistName = key.substringBefore("|||")
                                        val albumName = key.substringAfter("|||", "")
                                        Column(Modifier.width(82.dp).clickable { selectedArtist = artistName; selectedArtistAlbum = albumName; homeTab = 2 }, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                            ArtworkImage(artworkManager.albumFile(artistName, albumName), Modifier.size(76.dp), CircleShape, "♪")
                                            Spacer(Modifier.height(5.dp)); Text(albumName, color = Color.White, modifier = Modifier.height(54.dp), maxLines = 3, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                        }
                                    }
                                }


                            } else {
                                Text("FORTSETZEN", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val resumable = (
                                    audiobookRecent.filter { it.bookKey == audiobookNowBookKey }.sortedByDescending { it.updatedAt } +
                                    audiobookRecent.filterNot { it.bookKey == audiobookNowBookKey }.sortedByDescending { it.updatedAt }
                                ).take(10)
                                if (resumable.isEmpty()) Text("Hier erscheinen deine begonnenen Hörbücher.", color = Color.LightGray)
                                Row(Modifier.fillMaxWidth().horizontalScroll(resumableAudiobooksRowState), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    resumable.forEach { saved ->
                                        Column(Modifier.width(100.dp).combinedClickable(onClick = { resumeAudiobook(saved.bookKey) }, onLongClick = { recentBookToRemove = saved.bookKey }), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                            ArtworkImage(
                                                audiobookArtworkManager.bookFile(saved.bookKey.substringAfterLast("/"), ""),
                                                Modifier.size(88.dp), RoundedCornerShape(12.dp), "♫"
                                            )
                                            Spacer(Modifier.height(6.dp))
                                            Text(saved.bookKey.substringAfterLast("/"), color = Color.White, modifier = Modifier.height(54.dp), maxLines = 3, textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                                Text("FAVORITEN", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                if (favoriteAudiobooks.isEmpty()) Text("Noch keine Hörbuch-Favoriten markiert.", color = Color.LightGray)
                                favoriteAudiobooks.sortedBy { it.lowercase() }.forEach { book ->
                                    Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { selectedAudiobookAlbum = book; selectedAudiobookVolume = null; homeTab = 2 }, color = Color(0xFF1B241E), shape = RoundedCornerShape(14.dp)) {
                                        Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Icon(Icons.Default.Headphones, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(10.dp)); Text(book.substringAfterLast("/"), color = Color.White, modifier = Modifier.weight(1f)); Icon(Icons.Default.Star, null, tint = Color(0xFFFFD54F)) }
                                    }
                                }
                                if (audiobookBusy) {
                                    val p = ctx.getSharedPreferences("cm_audiobook_scan", 0)
                                    Text(p.getInt("count", 0).toString() + " Hörbuchtitel gefunden", color = Color.LightGray)
                                }
                            }
                            val visibleOffline = offlineCollections.filter { if (audiobookMode) it.kind == "audiobook" else it.kind == "music_album" || it.kind == "music_playlist" || it.kind == "music_folder" }
                            Text("OFFLINE VERFÜGBAR", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                            if (visibleOffline.isEmpty()) Text("Noch keine Downloads gespeichert.", color = Color.LightGray)
                            visibleOffline.forEach { saved ->
                                Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp), color = Color(0xFF1B241E), shape = RoundedCornerShape(24.dp)) {
                                    Row(Modifier.padding(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f).clickable {
                                            when (saved.kind) {
                                                "audiobook" -> { selectedAudiobookAlbum = saved.key.removePrefix("audiobook:"); selectedAudiobookVolume = null; homeTab = 2 }
                                                "music_playlist" -> { activePlaylist = saved.title; homeTab = 2 }
                                                "music_album" -> { val pair = saved.key.removePrefix("music_album:"); selectedArtist = pair.substringBefore("|||"); selectedArtistAlbum = pair.substringAfter("|||"); homeTab = 2 }
                                            }
                                        }) {
                                            Text(saved.title, color = Color.White)
                                            Text(if (saved.kind == "music_playlist") "Playlist" else if (saved.kind == "audiobook") "Hörbuch" else if (saved.kind == "music_folder") "Ordner" else "Album", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                        }
                                        OfflineDownloadButton(
                                            enabled = offlineBusyKey == null,
                                            busy = offlineBusyKey == saved.key,
                                            progress = offlineProgress,
                                            contentDescription = "Offline-Speicherung entfernen",
                                            onClick = {
                                                val sourceTracks = if (saved.kind == "audiobook") audiobookTracks else cloudTracks
                                                val savedTracks = saved.trackIds.mapNotNull { id -> sourceTracks.firstOrNull { it.id == id } }
                                                toggleOfflineCollection(saved.key, saved.kind, saved.title, savedTracks)
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    1 -> {
                        Column(Modifier.weight(1f).fillMaxWidth()) {
                            OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(18.dp), placeholder = { Text(if (audiobookMode) "Hörbuch suchen" else "Suchen …") }, leadingIcon = { Icon(Icons.Default.Search, null) })
                            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                (if (audiobookMode) listOf("Buchtitel", "Autor") else listOf("Künstler", "Album", "Titel", "Ordner")).forEach { type ->
                                    val selected = if (audiobookMode) audiobookSearchType == type else searchType == type
                                    Surface(Modifier.weight(1f).height(38.dp).clickable {
                                        if (audiobookMode) audiobookSearchType = type else searchType = type
                                    }, shape = RoundedCornerShape(12.dp), color = if (selected) Color(0xFF1ED760) else Color(0xFF202923)) {
                                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text(type, color = if (selected) Color(0xFF07140B) else Color.White) }
                                    }
                                }
                            }
                            LazyColumn(Modifier.weight(1f)) {
                                if (debouncedSearchQuery.isNotBlank()) {
                                    if (audiobookMode) {
                                        val filtered = audiobookTracks.filter { track ->
                                            if (audiobookSearchType == "Autor") audiobookAuthor(track).contains(debouncedSearchQuery, true)
                                            else audiobookBookKey(track).contains(debouncedSearchQuery, true)
                                        }
                                        itemsIndexed(filtered) { _, track ->
                                            Row(Modifier.fillMaxWidth().clickable {
                                                val group = filtered.filter { it.name.substringBeforeLast(" · ") == track.name.substringBeforeLast(" · ") }
                                                val pos = group.indexOf(track)
                                                audiobookController?.let { p ->
                                                    val media = group.map { item -> MediaItem.Builder().setMediaId(item.id).setUri(offlineUri(item)).setMediaMetadata(MediaMetadata.Builder().setTitle(item.name.substringAfterLast(" · ")).build()).build() }
                                                    stopOtherPlayer(true); p.setMediaItems(media, pos.coerceAtLeast(0), 0); p.prepare(); p.play()
                                                }
                                            }.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                Icon(Icons.Default.Headphones, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp))
                                                Column {
                                                    Text(audiobookBookKey(track), color = Color.White)
                                                    Text(if (audiobookSearchType == "Autor") audiobookAuthor(track) else audiobookVolumeKey(track).substringAfter("/", audiobookVolumeKey(track)), color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                                }
                                            }
                                        }
                                    } else when (searchType) {
                                        "Künstler" -> {
                                            val results = musicIndex.artists.filter { it.contains(debouncedSearchQuery, true) }
                                            itemsIndexed(results) { _, artist ->
                                                Row(Modifier.fillMaxWidth().clickable { selectedArtist = artist; selectedArtistAlbum = null }.padding(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                    Surface(Modifier.size(44.dp), shape = CircleShape, color = Color(0xFF294B36)) { Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Text(artist.take(1).uppercase(), color = Color(0xFF1ED760)) } }
                                                    Spacer(Modifier.width(12.dp)); Text(artist, color = Color.White)
                                                }
                                            }
                                        }
                                        "Ordner" -> {
                                            val results = cloudTracks.flatMap { track -> musicFolders(track).indices.map { index -> musicFolders(track).take(index + 1).joinToString("/") } }
                                                .distinct().filter { it.substringAfterLast("/").contains(debouncedSearchQuery, true) }.sortedBy { it.lowercase() }
                                            itemsIndexed(results) { _, folderPath ->
                                                Row(Modifier.fillMaxWidth().clickable { selectedMusicFolder = folderPath; homeTab = 2 }.padding(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                    Icon(Icons.Default.Folder, null, tint = Color(0xFF1ED760), modifier = Modifier.size(38.dp))
                                                    Spacer(Modifier.width(12.dp))
                                                    Column {
                                                        Text(folderPath.substringAfterLast("/"), color = Color.White)
                                                        Text(folderPath, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                                    }
                                                }
                                            }
                                        }
                                        "Album" -> {
                                            val results = musicIndex.albumEntries.filter { it.second.contains(debouncedSearchQuery, true) }.groupBy { it.first to it.second }.toList()
                                            itemsIndexed(results) { _, entry ->
                                                val artist = entry.first.first; val album = entry.first.second
                                                Row(Modifier.fillMaxWidth().clickable { selectedArtist = artist; selectedArtistAlbum = album }.padding(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                    Surface(Modifier.size(44.dp), shape = CircleShape, color = Color(0xFF294B36)) { Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Icon(Icons.Default.Album, null, tint = Color(0xFF1ED760)) } }
                                                    Spacer(Modifier.width(12.dp)); Column { Text(album, color = Color.White); Text(artist, color = Color.LightGray, style = MaterialTheme.typography.bodySmall) }
                                                }
                                            }
                                        }
                                        else -> {
                                            val filtered = cloudTracks.filter { it.name.substringAfterLast(" · ").contains(debouncedSearchQuery, true) || it.name.contains(debouncedSearchQuery, true) }
                                            itemsIndexed(filtered) { _, track ->
                                                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                    Row(Modifier.weight(1f).clickable { playCloud(cloudTracks.indexOf(track)) }.padding(10.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                        Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp))
                                                        Column { Text(track.name.substringAfterLast(" · "), color = Color.White); Text(artistOf(track) + " · " + albumOf(track), color = Color.LightGray, style = MaterialTheme.typography.bodySmall) }
                                                    }
                                                    Box {
                                                        var expanded by remember(track.id) { mutableStateOf(false) }
                                                        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Weitere Optionen", tint = Color.White) }
                                                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                                            DropdownMenuItem(text = { Text("Zu Playlist hinzufügen") }, onClick = { expanded = false; selectedTrackForPlaylist = track })
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    item { Text("Suchbegriff eingeben, um Künstler, Alben oder Titel zu finden.", color = Color.LightGray, modifier = Modifier.padding(12.dp)) }
                                }
                            }
                        }
                    }
                    else -> {
                        Column(Modifier.weight(1f).fillMaxWidth().then(if (audiobookMode) Modifier else Modifier.verticalScroll(libraryVerticalScrollState)), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if ((!audiobookMode && busy) || (audiobookMode && audiobookBusy)) {
                                val prefs = ctx.getSharedPreferences(if (audiobookMode) "cm_audiobook_scan" else "cm_scan", 0)
                                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2922)), shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                                        Text("OneDrive-Scan läuft …", color = Color.White)
                                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xFF1ED760))
                                        Text(prefs.getInt("count", 0).toString() + " Titel gefunden", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            if (artworkBusy && !audiobookMode) {
                                val (done, total) = artworkProgress
                                val percent = if (total > 0) (done * 100 / total) else 0
                                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2922)), shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("Künstlerbilder und Album-Cover", color = Color.White)
                                            Text("$percent%", color = Color(0xFF1ED760), fontWeight = FontWeight.Bold)
                                        }
                                        LinearProgressIndicator(progress = if (total > 0) done.toFloat() / total else 0f, modifier = Modifier.fillMaxWidth(), color = Color(0xFF1ED760))
                                        Text("$done von $total Bildern/Covern geprüft", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            if (audiobookArtworkBusy && audiobookMode) {
                                val (done, total) = audiobookArtworkProgress
                                val percent = if (total > 0) (done * 100 / total) else 0
                                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1B2922)), shape = RoundedCornerShape(18.dp)) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("Hörbuchcover", color = Color.White)
                                            Text("$percent%", color = Color(0xFF1ED760), fontWeight = FontWeight.Bold)
                                        }
                                        LinearProgressIndicator(progress = if (total > 0) done.toFloat() / total else 0f, modifier = Modifier.fillMaxWidth(), color = Color(0xFF1ED760))
                                        Text("$done von $total Covern geprüft", color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                            if (activePlaylist != null && !audiobookMode) {
                                val playlist = activePlaylist!!
                                val ids = if (playlistEditMode) draftPlaylistIds else playlists[playlist].orEmpty()
                                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    PlaylistArtwork(
                                        trackIds = playlists[playlist].orEmpty(),
                                        tracksById = musicIndex.tracksById,
                                        artworkManager = artworkManager,
                                        modifier = Modifier.size(42.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(playlist, color = Color.White, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                                    val playlistOfflineKey = "music_playlist:" + playlist
                                    val playlistTracks = playlists[playlist].orEmpty().mapNotNull { musicIndex.tracksById[it] }
                                    OfflineDownloadButton(
                                        enabled = offlineBusyKey == null,
                                        busy = offlineBusyKey == playlistOfflineKey,
                                        progress = offlineProgress,
                                        contentDescription = "Playlist offline speichern",
                                        onClick = { toggleOfflineCollection(playlistOfflineKey, "music_playlist", playlist, playlistTracks) }
                                    )
                                    IconButton(onClick = { renamePlaylistName = playlist; showRenamePlaylist = true }) { Icon(Icons.Default.Edit, "Umbenennen", tint = Color.White) }
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    TextButton(onClick = {
                                        if (playlistEditMode) {
                                            playlists = playlists + (playlist to draftPlaylistIds)
                                            val arr = JSONArray()
                                            playlists.forEach { (title, trackIds) -> val idArray = JSONArray(); trackIds.forEach { idArray.put(it) }; arr.put(org.json.JSONObject().put("name", title).put("ids", idArray)) }
                                            ctx.getSharedPreferences("cm_playlists", 0).edit().putString("items", arr.toString()).apply()
                                            playlistEditMode = false
                                            status = "Reihenfolge gespeichert."
                                        } else {
                                            draftPlaylistIds = playlists[playlist].orEmpty()
                                            playlistEditMode = true
                                        }
                                    }) { Text(if (playlistEditMode) "Speichern" else "Bearbeiten", color = Color(0xFF1ED760)) }
                                }
                                if (ids.isEmpty()) Text("Diese Playlist ist noch leer.", color = Color.LightGray)
                                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    itemsIndexed(ids, key = { _, trackId -> trackId }) { index, trackId ->
                                        val track = musicIndex.tracksById[trackId]
                                        if (track != null) {
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                Column(Modifier.weight(1f).clickable { if (!playlistEditMode) playPlaylistTrack(playlist, track.id) }.padding(10.dp)) {
                                                    Text(track.name.substringAfterLast(" · "), color = Color.White)
                                                    Text(artistOf(track) + " · " + albumOf(track), color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                                }
                                                if (playlistEditMode) {
                                                    IconButton(enabled = index > 0, onClick = { val list = draftPlaylistIds.toMutableList(); val item = list.removeAt(index); list.add(index - 1, item); draftPlaylistIds = list }) { Icon(Icons.Default.ArrowUpward, "Nach oben", tint = if (index > 0) Color.White else Color.DarkGray) }
                                                    IconButton(enabled = index < ids.lastIndex, onClick = { val list = draftPlaylistIds.toMutableList(); val item = list.removeAt(index); list.add(index + 1, item); draftPlaylistIds = list }) { Icon(Icons.Default.ArrowDownward, "Nach unten", tint = if (index < ids.lastIndex) Color.White else Color.DarkGray) }
                                                }
                                            }
                                        }
                                    }
                                }
                            } else if (!audiobookMode) {
                                // Browse the actual OneDrive folder hierarchy using the relative paths
                                // already stored on each scanned CloudTrack.
                                val selectedPath = selectedMusicFolder.orEmpty()
                                val folderPaths = musicIndex.folderPaths
                                val prefix = if (selectedPath.isBlank()) "" else "$selectedPath/"
                                val childFolders = remember(folderPaths, selectedPath) {
                                    folderPaths.filter { it.startsWith(prefix) && it != selectedPath }
                                        .mapNotNull { path -> path.removePrefix(prefix).substringBefore("/").takeIf { it.isNotBlank() } }
                                        .distinct().sortedBy { it.lowercase() }
                                }
                                val tracksInFolder = musicIndex.tracksByFolder[selectedPath].orEmpty()
                                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text(if (selectedPath.isBlank()) "ORDNER" else selectedPath.substringAfterLast("/").uppercase(),
                                        color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    if (selectedPath.isNotBlank()) {
                                    }
                                }
                                if (childFolders.isNotEmpty()) {
                                    LazyRow(Modifier.fillMaxWidth(), state = folderRowState, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                        itemsIndexed(childFolders, key = { _, folder -> folder }) { _, folder ->
                                            Column(Modifier.width(116.dp).clickable {
                                                selectedMusicFolder = if (selectedPath.isBlank()) folder else "$selectedPath/$folder"
                                            }.padding(vertical = 4.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                                val pathParts = remember(selectedPath) { selectedPath.split('/').filter { it.isNotBlank() } }
                                                val streetrockIndex = remember(pathParts) { pathParts.indexOfFirst { it.equals("Streetrock", ignoreCase = true) } }
                                                val isStreetrockRoot = streetrockIndex == pathParts.lastIndex
                                                val isStreetrockArtistFolder = streetrockIndex >= 0 && streetrockIndex < pathParts.lastIndex
                                                val folderImage by produceState<java.io.File?>(null, folder, musicIndex.artists, musicIndex.albumEntries, isStreetrockRoot, isStreetrockArtistFolder) {
                                                    value = withContext(Dispatchers.Default) {
                                                        val artist = artworkManager.matchingArtist(folder, musicIndex.artists)
                                                        val parentArtistName = selectedPath.substringAfterLast('/')
                                                        val parentArtist = artworkManager.matchingArtist(parentArtistName, musicIndex.artists)
                                                        val album = artworkManager.matchingAlbum(folder, musicIndex.albumEntries, parentArtist)
                                                        when {
                                                            isStreetrockRoot -> artist?.let { artworkManager.artistFile(it) }
                                                            isStreetrockArtistFolder -> album?.let { artworkManager.albumFile(it.first, it.second) }
                                                            else -> artist?.let { artworkManager.artistFile(it) }
                                                                ?: album?.let { artworkManager.albumFile(it.first, it.second) }
                                                        }
                                                    }
                                                }
                                                val readyFolderImage = folderImage
                                                if (readyFolderImage != null && readyFolderImage.exists() && readyFolderImage.length() > 0L) {
                                                    ArtworkImage(readyFolderImage, Modifier.size(76.dp), CircleShape, folder.take(1).uppercase())
                                                } else {
                                                    Surface(Modifier.size(76.dp), color = Color(0xFF1B2922), shape = CircleShape) {
                                                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
                                                            Icon(Icons.Default.Folder, contentDescription = "Ordner $folder", tint = Color(0xFF1ED760), modifier = Modifier.size(42.dp))
                                                        }
                                                    }
                                                }
                                                Spacer(Modifier.height(8.dp))
                                                Text(folder, color = Color.White, modifier = Modifier.height(54.dp),
                                                    maxLines = 3, minLines = 3,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                            }
                                        }
                                    }
                                } else if (selectedPath.isNotBlank()) {
                                    val firstTrack = tracksInFolder.firstOrNull()
                                    if (firstTrack != null) {
                                        val artist = artistOf(firstTrack)
                                        val album = albumOf(firstTrack)
                                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            ArtworkImage(artworkManager.albumFile(artist, album), Modifier.size(88.dp), CircleShape, "♫")
                                            Spacer(Modifier.width(12.dp))
                                            Column {
                                                Text(album, color = Color.White, style = MaterialTheme.typography.titleMedium)
                                                Text(artist, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            itemsIndexed(tracksInFolder, key = { _, track -> track.id }) { _, track ->
                                                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                    Row(Modifier.weight(1f).clickable { playMusicFolderTrack(selectedPath, track) }.padding(vertical = 10.dp),
                                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                        Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760))
                                                        Spacer(Modifier.width(12.dp))
                                                        Text(track.name.substringAfterLast(" · "), color = Color.White, maxLines = 2)
                                                    }
                                                    Box {
                                                        var expanded by remember(track.id) { mutableStateOf(false) }
                                                        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Weitere Optionen", tint = Color.White) }
                                                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                                            DropdownMenuItem(text = { Text("Zu Playlist hinzufügen") }, onClick = { expanded = false; selectedTrackForPlaylist = track })
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else Text("In diesem Ordner wurden keine Titel gefunden.", color = Color.LightGray)
                                } else if (folderPaths.isEmpty()) {
                                    Text("Noch keine Musikordner – verbinde OneDrive über das Menü.", color = Color.LightGray)
                                }
                                Text("PLAYLISTS", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val lists = playlists.entries.sortedBy { it.key.lowercase() }
                                LazyRow(Modifier.fillMaxWidth(), state = playlistRowState, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    item(key = "create_playlist") {
                                        FilledIconButton(onClick = { playlistName = ""; showCreatePlaylist = true }, modifier = Modifier.size(76.dp), shape = CircleShape, colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF1ED760), contentColor = Color(0xFF07140B))) { Icon(Icons.Default.Add, "Playlist erstellen", modifier = Modifier.size(30.dp)) }
                                    }
                                    itemsIndexed(lists, key = { _, entry -> entry.key }) { _, entry ->
                                        val name = entry.key
                                        val trackIds = entry.value
                                        Column(Modifier.width(82.dp).clickable { activePlaylist = name }, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                            PlaylistArtwork(trackIds = trackIds, tracksById = musicIndex.tracksById, artworkManager = artworkManager, modifier = Modifier.size(76.dp))
                                            Spacer(Modifier.height(5.dp))
                                            Text(name, color = Color.White, modifier = Modifier.height(54.dp), maxLines = 3, textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                                            IconButton(onClick = { playlistToDelete = name }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Delete, "Playlist löschen", tint = Color(0xFFFF6B6B), modifier = Modifier.size(18.dp)) }
                                        }
                                    }
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Text("KÜNSTLER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                    Switch(checked = showLibraryArtists, onCheckedChange = {
                                        showLibraryArtists = it
                                        ctx.getSharedPreferences("cm_settings", 0).edit().putBoolean("show_library_artists", it).apply()
                                    })
                                }
                                if (showLibraryArtists) {
                                    if (musicIndex.artists.isEmpty()) Text("Noch keine Künstler – verbinde OneDrive über das Menü.", color = Color.LightGray)
                                    LazyRow(Modifier.fillMaxWidth(), state = artistRowState, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        itemsIndexed(musicIndex.artists, key = { _, artist -> artist }) { _, artist ->
                                            Column(Modifier.width(88.dp).clickable { selectedArtist = artist }, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                                ArtworkImage(artworkManager.artistFile(artist), Modifier.size(76.dp), CircleShape, artist.take(1).uppercase())
                                                Spacer(Modifier.height(6.dp)); Text(artist, color = Color.White, modifier = Modifier.height(54.dp), maxLines = 3, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                                            } else {
                                Text("HÖRBÜCHER", color = Color(0xFF1ED760), style = MaterialTheme.typography.titleSmall)
                                val audiobookGroups = remember(audiobookTracks) {
                                    audiobookTracks.groupBy { audiobookBookKey(it) }
                                }
                                if (selectedAudiobookAlbum == null) {
                                    val books = remember(audiobookGroups) { audiobookGroups.keys.sortedBy { it.lowercase() } }
                                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        itemsIndexed(books, key = { _, book -> book }) { _, book ->
                                            val bookTracks = audiobookGroups[book].orEmpty()
                                            val author = bookTracks.firstOrNull()?.let { audiobookAuthor(it) }.orEmpty()
                                            Surface(Modifier.fillMaxWidth(), color = Color(0xFF1B241E), shape = RoundedCornerShape(16.dp)) {
                                                Row(Modifier.padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                    Row(Modifier.weight(1f).clickable { selectedAudiobookAlbum = book; selectedAudiobookVolume = null }, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                        ArtworkImage(
                                                            audiobookArtworkManager.bookFile(book.substringAfterLast("/"), author),
                                                            Modifier.size(48.dp),
                                                            RoundedCornerShape(8.dp),
                                                            "♫"
                                                        )
                                                        Spacer(Modifier.width(12.dp))
                                                        Text(book.substringAfterLast("/"), color = Color.White)
                                                    }
                                                    val bookOfflineKey = "audiobook:" + book
                                                    OfflineDownloadButton(
                                                        enabled = offlineBusyKey == null,
                                                        busy = offlineBusyKey == bookOfflineKey,
                                                        progress = offlineProgress,
                                                        contentDescription = "Hörbuch offline speichern",
                                                        onClick = { toggleOfflineCollection(bookOfflineKey, "audiobook", book.substringAfterLast("/"), bookTracks) }
                                                    )
                                                    IconButton(onClick = { favoriteAudiobooks = if (favoriteAudiobooks.contains(book)) favoriteAudiobooks - book else favoriteAudiobooks + book; ctx.getSharedPreferences("cm_audiobooks", 0).edit().putStringSet("favorite_books", favoriteAudiobooks).apply() }) { Icon(if (favoriteAudiobooks.contains(book)) Icons.Default.Star else Icons.Default.StarBorder, "Hörbuchfavorit", tint = Color(0xFFFFD54F)) }
                                                }
                                            }
                                        }
                                        if (books.isEmpty()) item { Text("Noch keine Hörbücher – verbinde OneDrive über das Menü.", color = Color.LightGray) }
                                    }
                                } else if (selectedAudiobookVolume == null) {
                                    Text(selectedAudiobookAlbum!!.substringAfterLast("/"), color = Color.White, style = MaterialTheme.typography.titleMedium)
                                    val volumes = audiobookTracks.filter { audiobookBookKey(it) == selectedAudiobookAlbum }.map { audiobookVolumeKey(it) }.distinct().sortedBy { it.lowercase() }
                                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        itemsIndexed(volumes, key = { _, volume -> volume }) { _, volume ->
                                            Surface(Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable { selectedAudiobookVolume = volume }, color = Color(0xFF1B241E), shape = RoundedCornerShape(16.dp)) {
                                                Row(Modifier.padding(14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Icon(Icons.Default.Album, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(volume.substringAfterLast("/"), color = Color.White) }
                                            }
                                        }
                                        if (volumes.isEmpty()) item { Text("Keine Bände gefunden.", color = Color.LightGray) }
                                    }
                                } else {
                                    Text(selectedAudiobookVolume!!.substringAfterLast("/"), color = Color.White, style = MaterialTheme.typography.titleMedium)
                                    val volumeTracks = audiobookTracks.filter { audiobookBookKey(it) == selectedAudiobookAlbum && audiobookVolumeKey(it) == selectedAudiobookVolume }.sortedBy { it.name.lowercase() }
                                    LazyColumn(Modifier.weight(1f)) {
                                        itemsIndexed(volumeTracks) { _, track ->
                                            Row(Modifier.fillMaxWidth().clickable { playAudiobookVolume(selectedAudiobookAlbum!!, selectedAudiobookVolume!!, track.id) }.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                Icon(Icons.Default.Headphones, null, tint = Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(track.name.substringAfterLast(" · "), color = Color.White)
                                            }
                                        }
                                    }
                                }
                            }
                            Text(status, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
    if (showExpandedPlayer) {
        Surface(Modifier.fillMaxSize().navigationBarsPadding().background(Color.Black), color = Color(0xFF101411)) {            
                            Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                                Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, modifier = Modifier.weight(1f, fill = true), verticalArrangement = Arrangement.Center) {
                                    Surface(Modifier.size(118.dp).padding(6.dp), shape = RoundedCornerShape(24.dp), color = Color(0xFF1B3028)) {
                                        Box(contentAlignment = androidx.compose.ui.Alignment.Center) { Icon(if (audiobookMode) Icons.Default.Headphones else Icons.Default.MusicNote, null, tint = Color(0xFF1ED760), modifier = Modifier.size(110.dp)) }
                                    }
                                    Spacer(Modifier.height(18.dp))
                                    Text(
                                        if (audiobookMode) audiobookController?.mediaMetadata?.title?.toString() ?: "Noch kein Hörbuch"
                                        else controller?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() } ?: current,
                                        color = Color.White, style = MaterialTheme.typography.headlineSmall,
                                        maxLines = 2, modifier = Modifier.fillMaxWidth()
                                    )
                                    val queuePlayer = if (audiobookMode) audiobookController else controller
                                    val queueCount = queuePlayer?.currentTimeline?.windowCount ?: 0
                                    val queueIndices = if (!audiobookMode && singleTrackDisplay) listOf(queuePlayer?.currentMediaItemIndex ?: 0) else (0 until queueCount).toList()
                                    Spacer(Modifier.height(8.dp))
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Text(formatPlaybackTime(playerPositionMs), color = Color.LightGray, fontSize = 12.sp)
                                        Spacer(Modifier.width(10.dp))
                                        Slider(
                                            value = if (playerDurationMs > 0L) playerPositionMs.coerceIn(0L, playerDurationMs).toFloat() else 0f,
                                            onValueChange = { value ->
                                                playerPositionMs = value.toLong()
                                                (if (audiobookMode) audiobookController else controller)?.seekTo(value.toLong())
                                            },
                                            valueRange = 0f..(playerDurationMs.coerceAtLeast(1L).toFloat()),
                                            enabled = playerDurationMs > 0L,
                                            modifier = Modifier.weight(1f),
                                            colors = SliderDefaults.colors(thumbColor = Color(0xFF1ED760), activeTrackColor = Color(0xFF1ED760), inactiveTrackColor = Color(0xFF46534A))
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(formatPlaybackTime(playerDurationMs), color = Color.LightGray, fontSize = 12.sp)
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Box(Modifier.weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            IconButton(onClick = { val p = if (audiobookMode) audiobookController else controller; p?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled; shuffleEnabled = it.shuffleModeEnabled } }) {
                                                Icon(Icons.Default.Shuffle, null, tint = if (shuffleEnabled) Color(0xFF1ED760) else Color.LightGray)
                                            }
                                        }
                                        Box(Modifier.weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            IconButton(onClick = { if (audiobookMode) audiobookController?.seekToPrevious() else controller?.seekToPrevious() }) {
                                                Icon(Icons.Default.SkipPrevious, null, tint = Color.White, modifier = Modifier.size(34.dp))
                                            }
                                        }
                                        Box(Modifier.weight(1.2f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            FilledIconButton(onClick = {
                                                if (audiobookMode) audiobookController?.let { if (it.isPlaying) it.pause() else { stopOtherPlayer(true); it.play() } }
                                                else controller?.let { if (it.isPlaying) it.pause() else { stopOtherPlayer(false); it.play() } }
                                            }, modifier = Modifier.size(72.dp), shape = CircleShape, colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color(0xFF1ED760), contentColor = Color(0xFF07140B))) {
                                                val playing = if (audiobookMode) audiobookController?.isPlaying == true else isPlaying
                                                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = if (playing) "Pause" else "Play", tint = Color(0xFF07140B), modifier = Modifier.size(38.dp))
                                            }
                                        }
                                        Box(Modifier.weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            IconButton(onClick = { if (audiobookMode) audiobookController?.seekToNext() else controller?.seekToNext() }) {
                                                Icon(Icons.Default.SkipNext, null, tint = Color.White, modifier = Modifier.size(34.dp))
                                            }
                                        }
                                        Box(Modifier.weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            Box {
                                                IconButton(onClick = {
                                                    val p = if (audiobookMode) audiobookController else controller
                                                    p?.let {
                                                        val nextMode = when (it.repeatMode) {
                                                            androidx.media3.common.Player.REPEAT_MODE_OFF -> androidx.media3.common.Player.REPEAT_MODE_ALL
                                                            androidx.media3.common.Player.REPEAT_MODE_ALL -> androidx.media3.common.Player.REPEAT_MODE_ONE
                                                            else -> androidx.media3.common.Player.REPEAT_MODE_OFF
                                                        }
                                                        it.repeatMode = nextMode
                                                        repeatMode = nextMode
                                                    }
                                                }) {
                                                    Icon(Icons.Default.Repeat, contentDescription = "Wiederholung umschalten", tint = if (repeatMode != 0) Color(0xFF1ED760) else Color.LightGray)
                                                }
                                                if (repeatMode != 0) {
                                                    Text(if (repeatMode == 1) "1" else "All", color = Color(0xFF1ED760), fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomEnd).padding(end = 3.dp, bottom = 3.dp))
                                                }
                                            }
                                        }
                                    }
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Spacer(Modifier.weight(1f))
                                        Box(Modifier.weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                                IconButton(onClick = {
                                                    (if (audiobookMode) audiobookController else controller)?.let { p ->
                                                        p.seekTo((p.currentPosition - 15_000L).coerceAtLeast(0L))
                                                    }
                                                }) {
                                                    Icon(Icons.Default.FastRewind, contentDescription = "15 Sekunden zurück", tint = Color.White, modifier = Modifier.size(27.dp))
                                                }
                                                Text("15 sec", color = Color.LightGray, fontSize = 9.sp)
                                            }
                                        }
                                        Box(Modifier.weight(1.2f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                                IconButton(onClick = { showSleepTimer = true }) {
                                                    Icon(Icons.Default.AccessTime, contentDescription = "Sleeptimer", tint = Color.White, modifier = Modifier.size(25.dp))
                                                }
                                                if (sleepRemainingMs > 0L) {
                                                    Text(
                                                        formatPlaybackTime((sleepRemainingMs + 999L) / 1000L * 1000L),
                                                        color = Color.White,
                                                        style = MaterialTheme.typography.bodyLarge,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                        Box(Modifier.weight(1f), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                            Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                                IconButton(onClick = {
                                                    (if (audiobookMode) audiobookController else controller)?.let { p ->
                                                        val end = p.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                                        p.seekTo((p.currentPosition + 15_000L).coerceAtMost(end))
                                                    }
                                                }) {
                                                    Icon(Icons.Default.FastForward, contentDescription = "15 Sekunden vor", tint = Color.White, modifier = Modifier.size(27.dp))
                                                }
                                                Text("15 sec", color = Color.LightGray, fontSize = 9.sp)
                                            }
                                        }
                                        Spacer(Modifier.weight(1f))
                                    }
                                    if (queueIndices.isNotEmpty()) {
                                        LazyColumn(
                                            Modifier.fillMaxWidth().weight(1f).padding(top = 10.dp),
                                            contentPadding = PaddingValues(bottom = 18.dp)
                                        ) {
                                            itemsIndexed(queueIndices) { _, mediaIndex ->
                                                val window = queuePlayer!!.currentTimeline.getWindow(mediaIndex, androidx.media3.common.Timeline.Window())
                                                val metadata = window.mediaItem.mediaMetadata
                                                val title = metadata.title?.toString() ?: "Titel ${mediaIndex + 1}"
                                                val subtitle = listOfNotNull(metadata.artist?.toString(), metadata.albumTitle?.toString()).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                                                val selected = mediaIndex == queuePlayer.currentMediaItemIndex
                                                Row(
                                                    Modifier.fillMaxWidth()
                                                        .background(if (selected) Color(0xFF203C2B) else Color(0xFF171F1A), RoundedCornerShape(12.dp))
                                                        .padding(start = 14.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                                                ) {
                                                    Row(Modifier.weight(1f).clickable {
                                                            if (queuePlayer.playbackState == Player.STATE_IDLE) queuePlayer.prepare()
                                                            queuePlayer.seekTo(mediaIndex, 0L)
                                                            queuePlayer.play()
                                                        }.padding(vertical = 6.dp),
                                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                                        Icon(if (selected) Icons.Default.PlayArrow else if (audiobookMode) Icons.Default.Headphones else Icons.Default.MusicNote, null, tint = if (selected) Color(0xFF1ED760) else Color.LightGray, modifier = Modifier.size(20.dp))
                                                        Spacer(Modifier.width(12.dp))
                                                        Column(Modifier.weight(1f)) {
                                                            Text(title, color = if (selected) Color(0xFF1ED760) else Color.White, maxLines = 1, style = MaterialTheme.typography.bodyLarge)
                                                            if (subtitle.isNotBlank()) Text(subtitle, color = Color.LightGray, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                                                        }
                                                    }
                                                    if (!audiobookMode) {
                                                        val playlistTrack = musicIndex.tracksById[window.mediaItem.mediaId]
                                                        if (playlistTrack != null) {
                                                            IconButton(onClick = { selectedTrackForPlaylist = playlistTrack }) {
                                                                Icon(Icons.Default.QueueMusic, contentDescription = "Titel zu Playlist hinzufügen", tint = Color(0xFF1ED760))
                                                            }
                                                        }
                                                    }
                                                }
                                                Spacer(Modifier.height(5.dp))
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                    }
    }
        }
    if (offlineError != null) {
        AlertDialog(
            onDismissRequest = { offlineError = null },
            title = { Text("Offline-Download fehlgeschlagen") },
            text = { Text(offlineError ?: "") },
            confirmButton = { TextButton(onClick = { offlineError = null }) { Text("OK") } },
            containerColor = Color(0xFF1B241E),
            titleContentColor = Color.White,
            textContentColor = Color.LightGray
        )
    }
}

fun formatPlaybackTime(milliseconds: Long): String {
    if (milliseconds <= 0L) return "0:00"
    val totalSeconds = milliseconds / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}

@Composable
fun OfflineDownloadButton(
    enabled: Boolean,
    busy: Boolean,
    progress: Pair<Int, Int>,
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(40.dp),
        shape = CircleShape,
        color = Color(0xFF1ED760)
    ) {
        Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp,
                    color = Color(0xFF101411)
                )
            } else {
                Icon(
                    Icons.Default.Download,
                    contentDescription = contentDescription,
                    tint = Color(0xFF101411),
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
fun CrashReportScreen(crashText: String, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF1ED760), background = Color(0xFF101411))) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Tothify – Absturzdiagnose", style = MaterialTheme.typography.headlineSmall, color = Color.White)
            Text("Der letzte App-Start ist abgestürzt. Kopiere bitte diesen Fehlertext und sende ihn hier im Chat.", color = Color.LightGray)
            Button(onClick = {
                val clipboard = ctx.getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Tothify Absturzdiagnose", crashText))
                android.widget.Toast.makeText(ctx, "Fehlertext kopiert", android.widget.Toast.LENGTH_SHORT).show()
            }, modifier = Modifier.fillMaxWidth()) {
                Text("Fehlertext kopieren")
            }
            Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                Text("Schliessen und App öffnen")
            }
            Text("Fehlerprotokoll:", color = Color(0xFF1ED760))
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(crashText, color = Color.White, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
