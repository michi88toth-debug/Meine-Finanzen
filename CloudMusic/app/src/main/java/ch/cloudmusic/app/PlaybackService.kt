package ch.cloudmusic.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject


private class OneDriveUrlRefreshHandler(context: android.content.Context, private val player: ExoPlayer) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // A failed signed OneDrive URL must be refreshable again when the user
    // selects the same track later. A permanent itemId -> URL blacklist made
    // every subsequent manual retry fail immediately in both players.
    private val refreshingIds = mutableSetOf<String>()
    private val lastRefreshAttemptAt = mutableMapOf<String, Long>()
    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val item = player.currentMediaItem ?: return
            val itemId = item.mediaId.takeIf { it.isNotBlank() } ?: return
            val index = player.currentMediaItemIndex
            val position = player.currentPosition.coerceAtLeast(0L)
            val wasPlaying = player.playWhenReady
            val now = android.os.SystemClock.elapsedRealtime()
            if (!refreshingIds.add(itemId)) return
            val lastAttempt = lastRefreshAttemptAt[itemId]
            // Avoid subtracting Long.MIN_VALUE: that overflows and blocks the
            // very first refresh attempt for every track.
            if (lastAttempt != null && now - lastAttempt < 2_000L) {
                refreshingIds.remove(itemId)
                return
            }
            lastRefreshAttemptAt[itemId] = now
            scope.launch {
                try {
                    val freshUrl = withContext(Dispatchers.IO) {
                        OneDriveClient(appContext).refreshStreamUrl(itemId)
                    }
                    if (player.currentMediaItem?.mediaId != itemId || player.currentMediaItemIndex != index) return@launch
                    val refreshedItem = item.buildUpon().setUri(Uri.parse(freshUrl)).build()
                    player.replaceMediaItem(index, refreshedItem)
                    player.seekTo(index, position)
                    player.prepare()
                    player.playWhenReady = wasPlaying
                    if (wasPlaying) player.play() else player.pause()
                } catch (_: Exception) {
                    // Keep the queue and position intact; a later user retry may refresh again.
                } finally {
                    refreshingIds.remove(itemId)
                }
            }
        }
    }
    init { player.addListener(listener) }
    fun release() { player.removeListener(listener); scope.cancel() }
}

private class PersistentPlayerState(context: android.content.Context, prefsName: String, private val player: ExoPlayer) {
    private val prefs = context.getSharedPreferences(prefsName, android.content.Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private val task = object : Runnable { override fun run() { save(); handler.postDelayed(this, 1000L) } }
    init {
        restore()
        player.addListener(object : Player.Listener { override fun onEvents(player: Player, events: Player.Events) { save() } })
        handler.post(task)
    }
    private fun save() {
        if (player.mediaItemCount <= 0) return
        try {
            val queue = JSONArray()
            for (i in 0 until player.mediaItemCount) {
                val item = player.getMediaItemAt(i)
                val uri = item.localConfiguration?.uri ?: continue
                val m = item.mediaMetadata
                queue.put(JSONObject().put("id", item.mediaId).put("uri", uri.toString()).put("title", m.title?.toString() ?: "").put("artist", m.artist?.toString() ?: "").put("album", m.albumTitle?.toString() ?: ""))
            }
            prefs.edit().putString("saved_queue", queue.toString()).putInt("saved_index", player.currentMediaItemIndex.coerceAtLeast(0)).putLong("saved_position", player.currentPosition.coerceAtLeast(0L)).putBoolean("saved_shuffle", player.shuffleModeEnabled).putInt("saved_repeat", player.repeatMode).apply()
        } catch (_: Exception) { }
    }
    private fun restore() {
        if (player.mediaItemCount > 0) return
        try {
            val queue = JSONArray(prefs.getString("saved_queue", "[]") ?: "[]")
            if (queue.length() == 0) return
            val items = (0 until queue.length()).mapNotNull { i ->
                val item = queue.getJSONObject(i)
                val rawUri = item.optString("uri").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val metadata = MediaMetadata.Builder().setTitle(item.optString("title")).setArtist(item.optString("artist")).setAlbumTitle(item.optString("album")).build()
                MediaItem.Builder().setMediaId(item.optString("id")).setUri(Uri.parse(rawUri)).setMediaMetadata(metadata).build()
            }
            if (items.isEmpty()) return
            val index = prefs.getInt("saved_index", 0).coerceIn(0, items.lastIndex)
            player.setMediaItems(items, index, prefs.getLong("saved_position", 0L).coerceAtLeast(0L))
            player.shuffleModeEnabled = prefs.getBoolean("saved_shuffle", false)
            player.repeatMode = prefs.getInt("saved_repeat", Player.REPEAT_MODE_OFF)
            player.prepare(); player.pause()
        } catch (_: Exception) { }
    }
    fun release() { save(); handler.removeCallbacks(task) }
}

@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    companion object {
        const val ACTION_START_TIMER = "ch.cloudmusic.app.AUDIOBOOK_SLEEP_START"
        const val ACTION_CANCEL_TIMER = "ch.cloudmusic.app.AUDIOBOOK_SLEEP_CANCEL"
        const val EXTRA_MINUTES = "minutes"
    }
    private var player: ExoPlayer? = null
    private var session: MediaLibrarySession? = null
    private var persistentState: PersistentPlayerState? = null
    private var urlRefreshHandler: OneDriveUrlRefreshHandler? = null
    private val timerHandler = Handler(Looper.getMainLooper())
    private val timerTask = Runnable {
        player?.pause()
        getSharedPreferences("cm_sleep", MODE_PRIVATE).edit().putBoolean("sleep_expired", true).putLong("sleep_deadline", 0L).apply()
    }
    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        // Reuse OneDrive's OkHttp client for streaming: connection pooling and
        // DNS-over-HTTPS avoid repeated slow DNS/TCP setup on online tracks.
        val streamDataSource = DefaultDataSource.Factory(
            this,
            OkHttpDataSource.Factory(OneDriveClient(this).playbackHttpClient())
        )
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(streamDataSource))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Keep the next playlist item ready before the current track ends.
        p.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(15_000_000L))
        player = p
        persistentState = PersistentPlayerState(this, "cm_music_player_state", p)
        urlRefreshHandler = OneDriveUrlRefreshHandler(this, p)
        session = MediaLibrarySession.Builder(this, p, TothifyCarLibrary(this, audiobooks = false))
            .setId("tothify_music_session").build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_TIMER -> {
                timerHandler.removeCallbacks(timerTask)
                val minutes = intent.getIntExtra(EXTRA_MINUTES, 30).coerceIn(1, 90)
                getSharedPreferences("cm_sleep", MODE_PRIVATE).edit()
                    .putBoolean("sleep_expired", false)
                    .putLong("sleep_deadline", System.currentTimeMillis() + minutes * 60_000L).apply()
                timerHandler.postDelayed(timerTask, minutes * 60_000L)
            }
            ACTION_CANCEL_TIMER -> {
                timerHandler.removeCallbacks(timerTask)
                getSharedPreferences("cm_sleep", MODE_PRIVATE).edit()
                    .putLong("sleep_deadline", 0L).putBoolean("sleep_expired", false).apply()
            }
        }
        return START_NOT_STICKY
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session
    override fun onDestroy() {
        timerHandler.removeCallbacks(timerTask)
        persistentState?.release(); persistentState = null
        urlRefreshHandler?.release(); urlRefreshHandler = null
        session?.release(); player?.release(); session = null; player = null
        super.onDestroy()
    }
}

class LibraryScanService : Service() {
    companion object {
        const val ACTION_SCAN = "ch.cloudmusic.app.SCAN_LIBRARY"
        const val EXTRA_FOLDER_ID = "folder_id"
        const val EXTRA_FOLDER_NAME = "folder_name"
        const val EXTRA_IS_AUDIOBOOK = "is_audiobook"
        private const val CHANNEL_ID = "library_scan"
        private const val NOTIFICATION_ID = 2401
    }
    private val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Musikbibliothek laden", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_SCAN) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val isAudiobook = intent.getBooleanExtra(EXTRA_IS_AUDIOBOOK, false)
        val prefsName = if (isAudiobook) "cm_audiobook_scan" else "cm_scan"
        val scanPrefs = getSharedPreferences(prefsName, MODE_PRIVATE)
        val folderId = intent.getStringExtra(EXTRA_FOLDER_ID)?.takeIf { it.isNotBlank() } ?: run {
            scanPrefs.edit().putBoolean("running", false).putBoolean("finished", false)
                .putString("status", "Kein OneDrive-Ordner übergeben (Ordner-ID fehlt).").apply()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val folderName = intent.getStringExtra(EXTRA_FOLDER_NAME) ?: "OneDrive"
        val outputName = if (isAudiobook) "cloudmusic_audiobooks.json" else "cloudmusic_tracks.json"
        startAsForeground(makeNotification("Verbinde mit OneDrive …"))
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CloudMusic:LibraryScan").apply {
                setReferenceCounted(false)
                acquire(4 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) { }

        jobScope.launch {
            val prefs = getSharedPreferences(prefsName, MODE_PRIVATE)
            prefs.edit().putBoolean("running", true).putBoolean("finished", false)
                .putString("status", "Bibliothek wird durchsucht …").putInt("count", 0).apply()
            try {
                val tracks = OneDriveClient(this@LibraryScanService).loadTracks(folderId, folderName) { count ->
                    prefs.edit().putInt("count", count).putString("status", count.toString() + " Titel gefunden …").apply()
                    if (count % 25 == 0) {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, makeNotification(count.toString() + " Titel gefunden …"))
                    }
                }
                // Never replace a working library with an empty result caused by selecting
                // the wrong OneDrive folder or by a temporary listing problem.
                if (tracks.isEmpty()) {
                    val kind = if (isAudiobook) "Hörbuch" else "Musik"
                    throw IllegalStateException(
                        "Keine $kind-Dateien im ausgewählten Ordner gefunden. Die bisherige Bibliothek bleibt erhalten. Bitte den richtigen übergeordneten Ordner auswählen."
                    )
                }
                // Write the JSON array incrementally. JSONArray.toString() creates a second,
                // potentially enormous copy of the complete library in memory and can crash
                // Android with OutOfMemoryError on large OneDrive folders.
                openFileOutput(outputName, MODE_PRIVATE).bufferedWriter(Charsets.UTF_8).use { writer ->
                    writer.write("[")
                    tracks.forEachIndexed { index, track ->
                        if (index > 0) writer.write(",")
                        writer.write("{\"id\":")
                        writer.write(JSONObject.quote(track.id))
                        writer.write(",\"name\":")
                        writer.write(JSONObject.quote(track.name))
                        writer.write(",\"url\":")
                        writer.write(JSONObject.quote(track.streamUrl))
                        writer.write("}")
                    }
                    writer.write("]")
                }
                prefs.edit().putBoolean("running", false).putBoolean("finished", true)
                    .putInt("count", tracks.size).putString("status", tracks.size.toString() + " Titel geladen.").apply()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, makeNotification(tracks.size.toString() + " Titel geladen"))
            } catch (e: Exception) {
                val detail = e.javaClass.simpleName + ": " + (e.message ?: "keine Fehlermeldung")
                try {
                    openFileOutput("cloudmusic_import_error.txt", MODE_PRIVATE).bufferedWriter().use { writer ->
                        writer.write(detail)
                        writer.newLine()
                        e.printStackTrace(java.io.PrintWriter(writer))
                    }
                } catch (_: Exception) { }
                prefs.edit().putBoolean("running", false).putBoolean("finished", false)
                    .putString("status", detail).apply()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, makeNotification("Laden fehlgeschlagen"))
            } finally {
                wakeLock?.let { if (it.isHeld) it.release() }
                wakeLock = null
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun makeNotification(message: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("CloudMusic")
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() {
        jobScope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}

@OptIn(UnstableApi::class)
class AudiobookPlaybackService : MediaLibraryService() {
    companion object {
        const val ACTION_START_TIMER = "ch.cloudmusic.app.AUDIOBOOK_SLEEP_START"
        const val ACTION_CANCEL_TIMER = "ch.cloudmusic.app.AUDIOBOOK_SLEEP_CANCEL"
        const val EXTRA_MINUTES = "minutes"
        private const val PREFS = "cm_audiobooks"
    }
    private var player: ExoPlayer? = null
    private var session: MediaLibrarySession? = null
    private var persistentState: PersistentPlayerState? = null
    private var urlRefreshHandler: OneDriveUrlRefreshHandler? = null
    private val handler = Handler(Looper.getMainLooper())
    private val resumeSaveTask = object : Runnable {
        override fun run() {
            saveAudiobookResume()
            handler.postDelayed(this, 1000L)
        }
    }
    private fun saveAudiobookResume() {
        val current = player?.currentMediaItem ?: return
        val position = player?.currentPosition?.coerceAtLeast(0L) ?: return
        if (position <= 0L || current.mediaId.isBlank()) return
        val bookKey = current.mediaMetadata.albumTitle?.toString().orEmpty()
        val volumeKey = current.mediaMetadata.artist?.toString().orEmpty()
        if (bookKey.isBlank() || volumeKey.isBlank()) return
        try {
            val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
            val old = JSONArray(prefs.getString("recent_books", "[]") ?: "[]")
            val entries = mutableListOf<JSONObject>()
            for (i in 0 until old.length()) {
                val item = old.optJSONObject(i) ?: continue
                if (item.optString("bookKey") != bookKey) entries.add(item)
            }
            entries.add(JSONObject().put("bookKey", bookKey).put("trackId", current.mediaId)
                .put("volumeKey", volumeKey).put("positionMs", position)
                .put("updatedAt", System.currentTimeMillis()))
            val saved = JSONArray()
            entries.sortedByDescending { it.optLong("updatedAt") }.take(10).forEach { saved.put(it) }
            prefs.edit().putString("recent_books", saved.toString()).apply()
        } catch (_: Exception) { }
    }
    private val timerTask = Runnable {
        player?.pause()
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putBoolean("sleep_expired", true).apply()
    }
    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        // Reuse OneDrive's OkHttp client for streaming: connection pooling and
        // DNS-over-HTTPS avoid repeated slow DNS/TCP setup on online tracks.
        val streamDataSource = DefaultDataSource.Factory(
            this,
            OkHttpDataSource.Factory(OneDriveClient(this).playbackHttpClient())
        )
        val p = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(streamDataSource))
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
        // Keep the next playlist item ready before the current track ends.
        p.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(30_000_000L))
        player = p
        // Attach URL recovery before restoring a queue: restore() calls prepare(), which can
        // immediately fail when a cached OneDrive download URL expired while the app was closed.
        urlRefreshHandler = OneDriveUrlRefreshHandler(this, p)
        persistentState = PersistentPlayerState(this, "cm_audiobook_player_state", p)
        handler.post(resumeSaveTask)
        session = MediaLibrarySession.Builder(this, p, TothifyCarLibrary(this, audiobooks = true))
            .setId("tothify_audiobook_session").build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_TIMER -> {
                handler.removeCallbacks(timerTask)
                val minutes = intent.getIntExtra(EXTRA_MINUTES, 30).coerceIn(1, 720)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putBoolean("sleep_expired", false)
                    .putLong("sleep_deadline", System.currentTimeMillis() + minutes * 60_000L).apply()
                handler.postDelayed(timerTask, minutes * 60_000L)
            }
            ACTION_CANCEL_TIMER -> {
                handler.removeCallbacks(timerTask)
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putLong("sleep_deadline", 0L).putBoolean("sleep_expired", false).apply()
            }
        }
        return START_NOT_STICKY
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session
    override fun onDestroy() {
        handler.removeCallbacks(timerTask)
        handler.removeCallbacks(resumeSaveTask)
        saveAudiobookResume()
        persistentState?.release(); persistentState = null
        urlRefreshHandler?.release(); urlRefreshHandler = null
        session?.release(); player?.release(); session = null; player = null
        super.onDestroy()
    }
}

