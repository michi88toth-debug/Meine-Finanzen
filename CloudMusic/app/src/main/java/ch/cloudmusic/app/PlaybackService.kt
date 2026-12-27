package ch.cloudmusic.app
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
class PlaybackService : MediaLibraryService() {
 private var player: ExoPlayer? = null
 private var session: MediaLibrarySession? = null
 override fun onCreate() { super.onCreate(); val p = ExoPlayer.Builder(this).build(); player = p; session = MediaLibrarySession.Builder(this, p, object: MediaLibrarySession.Callback {}).build() }
 override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session
 override fun onDestroy() { session?.release(); player?.release(); session = null; player = null; super.onDestroy() }
}
