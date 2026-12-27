package ch.cloudmusic.app

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.documentfile.provider.DocumentFile
import com.google.common.util.concurrent.MoreExecutors

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { PlayerScreen() }
    }
}

@Composable
fun PlayerScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var songs by remember { mutableStateOf(listOf<Uri>()) }
    var names by remember { mutableStateOf(listOf<String>()) }
    var status by remember { mutableStateOf("Wähle Musik direkt aus OneDrive oder Eigene Dateien.") }
    var current by remember { mutableStateOf("Noch kein Song ausgewählt") }
    var controller by remember { mutableStateOf<MediaController?>(null) }

    DisposableEffect(Unit) {
        val token = SessionToken(ctx, ComponentName(ctx, PlaybackService::class.java))
        val future = MediaController.Builder(ctx, token).buildAsync()
        future.addListener({
            try { controller = future.get() } catch (_: Exception) { status = "Player-Dienst konnte nicht gestartet werden." }
        }, MoreExecutors.directExecutor())
        onDispose { controller?.release() }
    }

    fun addUris(uris: List<Uri>) {
        val prefs = ctx.getSharedPreferences("cm", 0)
        val old = prefs.getStringSet("song_uris", emptySet())?.toMutableSet() ?: mutableSetOf()
        val merged = songs.zip(names).toMutableList()
        var added = 0
        uris.forEach { uri ->
            try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            if (merged.none { it.first == uri }) {
                val name = DocumentFile.fromSingleUri(ctx, uri)?.name ?: uri.lastPathSegment ?: "Musikdatei"
                merged.add(uri to name)
                old.add(uri.toString())
                added++
            }
        }
        songs = merged.map { it.first }
        names = merged.map { it.second }
        prefs.edit().putStringSet("song_uris", old).apply()
        status = if (added > 0) added.toString() + " Titel hinzugefügt · " + merged.size + " insgesamt" else "Diese Titel sind bereits in der Liste."
    }

    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) addUris(uris) }

    val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            try { ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            val found = mutableListOf<Uri>()
            val root = DocumentFile.fromTreeUri(ctx, it)
            fun walk(dir: DocumentFile) {
                dir.listFiles().forEach { file ->
                    if (file.isDirectory) walk(file)
                    else if ((file.name ?: "").substringAfterLast('.', "").lowercase() in listOf("mp3", "m4a", "flac", "ogg", "wav", "aac", "opus")) found.add(file.uri)
                }
            }
            if (root != null) {
                try { walk(root); addUris(found) }
                catch (_: Exception) { status = "Ordner kann nicht gelesen werden. Bitte einzelne Titel auswählen." }
            } else status = "Ordner konnte nicht geöffnet werden."
        }
    }

    LaunchedEffect(Unit) {
        val saved = ctx.getSharedPreferences("cm", 0).getStringSet("song_uris", emptySet()).orEmpty()
        val restored = saved.mapNotNull { raw ->
            try {
                val uri = Uri.parse(raw)
                val name = DocumentFile.fromSingleUri(ctx, uri)?.name ?: uri.lastPathSegment ?: "Musikdatei"
                uri to name
            } catch (_: Exception) { null }
        }
        songs = restored.map { it.first }
        names = restored.map { it.second }
        if (restored.isNotEmpty()) status = restored.size.toString() + " gespeicherte Titel geladen."
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF1ED760), background = Color(0xFF101411))) {
        Scaffold(containerColor = Color(0xFF101411)) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(18.dp)) {
                Text("CloudMusic", style = MaterialTheme.typography.headlineLarge, color = Color(0xFF1ED760))
                Text("Deine Musik. Deine Cloud.", color = Color.LightGray)
                Spacer(Modifier.height(18.dp))
                Button(onClick = { filePicker.launch(arrayOf("audio/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Cloud, contentDescription = null)
                    Text("  Musikdateien aus OneDrive öffnen")
                }
                OutlinedButton(onClick = { folderPicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Ganzen Musikordner auswählen")
                }
                Spacer(Modifier.height(8.dp))
                Text(status, color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(14.dp))
                Text(current, color = Color.White)
                Row {
                    IconButton(onClick = { controller?.seekToPrevious() }) { Icon(Icons.Default.SkipPrevious, null) }
                    IconButton(onClick = { controller?.let { if (it.isPlaying) it.pause() else it.play() } }) {
                        Icon(if (controller?.isPlaying == true) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                    }
                    IconButton(onClick = { controller?.seekToNext() }) { Icon(Icons.Default.SkipNext, null) }
                }
                LazyColumn {
                    itemsIndexed(names) { index, name ->
                        Row(Modifier.fillMaxWidth().clickable {
                            controller?.let { player ->
                                player.setMediaItems(songs.map { MediaItem.fromUri(it) }, index, 0)
                                player.prepare()
                                player.play()
                                current = name
                            } ?: run { status = "Player startet noch. Bitte gleich nochmals versuchen." }
                        }.padding(12.dp)) {
                            Icon(Icons.Default.MusicNote, null, tint = Color(0xFF1ED760))
                            Spacer(Modifier.width(12.dp))
                            Text(name, color = Color.White)
                        }
                    }
                }
            }
        }
    }
}
