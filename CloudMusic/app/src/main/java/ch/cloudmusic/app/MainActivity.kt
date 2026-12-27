package ch.cloudmusic.app
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
 override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { PlayerScreen() } }
}
@Composable fun PlayerScreen() {
 val ctx = androidx.compose.ui.platform.LocalContext.current
 var songs by remember { mutableStateOf(listOf<Uri>()) }; var names by remember { mutableStateOf(listOf<String>()) }; var status by remember { mutableStateOf("Wähle deinen OneDrive-Musikordner aus") }; var current by remember { mutableStateOf("Noch kein Song ausgewählt") }; var controller by remember { mutableStateOf<MediaController?>(null) }
 DisposableEffect(Unit) { val token = SessionToken(ctx, android.content.ComponentName(ctx, PlaybackService::class.java)); val future = MediaController.Builder(ctx, token).buildAsync(); future.addListener({ try { controller = future.get() } catch (_: Exception) {} }, MoreExecutors.directExecutor()); onDispose { controller?.release() } }
 fun scan(uri: Uri) { try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}; ctx.getSharedPreferences("cm",0).edit().putString("tree",uri.toString()).apply(); val root = DocumentFile.fromTreeUri(ctx,uri); val found = mutableListOf<Pair<Uri,String>>(); fun walk(d: DocumentFile) { d.listFiles().forEach { x -> if (x.isDirectory) walk(x) else { val n=x.name ?: ""; if (n.substringAfterLast('.',"").lowercase() in listOf("mp3","m4a","flac","ogg","wav","aac","opus")) found.add(x.uri to n) } } }; if(root!=null) walk(root); songs=found.map{it.first}; names=found.map{it.second}; status=found.size.toString()+" Songs gefunden" }
 val picker = androidx.activity.compose.rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let { scan(it) } }
 LaunchedEffect(Unit) { ctx.getSharedPreferences("cm",0).getString("tree",null)?.let { scan(Uri.parse(it)) } }
 MaterialTheme(colorScheme=darkColorScheme(primary=Color(0xFF1ED760),background=Color(0xFF101411))) { Scaffold(containerColor=Color(0xFF101411)) { p -> Column(Modifier.fillMaxSize().padding(p).padding(18.dp)) { Text("CloudMusic", style=MaterialTheme.typography.headlineLarge, color=Color(0xFF1ED760)); Text("Deine Musik. Deine Cloud.", color=Color.LightGray); Spacer(Modifier.height(18.dp)); Button(onClick={picker.launch(null)}) { Icon(Icons.Default.Cloud,null); Text(" OneDrive-Musikordner auswählen") }; Text(status,color=Color.LightGray); Spacer(Modifier.height(14.dp)); Text(current,color=Color.White); Row { IconButton(onClick={controller?.seekToPrevious()}) { Icon(Icons.Default.SkipPrevious,null) }; IconButton(onClick={controller?.let { if(it.isPlaying) it.pause() else it.play() }}) { Icon(Icons.Default.PlayArrow,null) }; IconButton(onClick={controller?.seekToNext()}) { Icon(Icons.Default.SkipNext,null) } }; LazyColumn { items(names.indices.toList()) { i -> Row(Modifier.fillMaxWidth().clickable { val c=controller; if(c!=null) { val list=songs.map { MediaItem.fromUri(it) }; c.setMediaItems(list,i,0); c.prepare(); c.play(); current=names[i] } }.padding(12.dp)) { Icon(Icons.Default.MusicNote,null,tint=Color(0xFF1ED760)); Spacer(Modifier.width(12.dp)); Text(names[i],color=Color.White) } } } } } }
}
