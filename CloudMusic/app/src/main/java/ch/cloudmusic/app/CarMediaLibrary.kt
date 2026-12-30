package ch.cloudmusic.app

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.Executors
import org.json.JSONArray

private data class CarTrack(val id: String, val name: String, val url: String) {
    val path: String get() = name.substringBeforeLast(" · ", name)
    val title: String get() = name.substringAfterLast(" · ", name).substringAfterLast("/")
    val artist: String get() {
        val parts = path.split("/")
        return if (parts.size >= 2) parts[parts.size - 2] else parts.firstOrNull().orEmpty().ifBlank { "Unbekannter Interpret" }
    }
    val album: String get() = path.substringAfterLast("/")
}

@OptIn(UnstableApi::class)
internal class TothifyCarLibrary(private val context: Context, private val audiobooks: Boolean) :
    MediaLibraryService.MediaLibrarySession.Callback {

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val tracks: List<CarTrack> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { loadTracks() }

    private fun loadTracks(): List<CarTrack> {
        val fileName = if (audiobooks) "cloudmusic_audiobooks.json" else "cloudmusic_tracks.json"
        return try {
            val file = context.getFileStreamPath(fileName)
            if (!file.exists()) return emptyList()
            readTrackLibrary(context, fileName).map { CarTrack(it.id, it.name, it.streamUrl) }
        } catch (_: Exception) { emptyList() }
    }

    private fun key(value: String): String = Uri.encode(value)
    private fun folder(id: String, title: String): MediaItem =
        MediaItem.Builder().setMediaId(id).setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).build()
        ).build()

    private fun playable(track: CarTrack): MediaItem =
        MediaItem.Builder().setMediaId(track.id).setUri(Uri.parse(track.url)).setMediaMetadata(
            MediaMetadata.Builder().setTitle(track.title).setArtist(track.artist).setAlbumTitle(track.album)
                .setIsBrowsable(false).setIsPlayable(true).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).build()
        ).build()

    private fun root(): MediaItem = folder(ROOT, "Tothify")

    private fun children(parentId: String): List<MediaItem> {
        val all = tracks
        if (audiobooks) {
            if (parentId == ROOT) return listOf(folder("books", "Hörbücher"), folder("folders", "Ordner"), folder("all_books", "Alle Kapitel"))
            if (parentId == "folders") return directoryChildren("", all)
            if (parentId.startsWith("dir:")) return directoryChildren(Uri.decode(parentId.removePrefix("dir:")), all)
            if (parentId == "books") {
                return all.map { it.album }.distinct().sortedBy { it.lowercase() }
                    .map { folder("book:${key(it)}", it) }
            }
            if (parentId == "all_books") return all.sortedBy { it.name.lowercase() }.map(::playable)
            if (parentId.startsWith("book:")) {
                val name = Uri.decode(parentId.removePrefix("book:"))
                return all.filter { it.album == name }.sortedBy { it.name.lowercase() }.map(::playable)
            }
            return emptyList()
        }

        if (parentId == ROOT) return listOf(
            folder("artists", "Künstler"),
            folder("albums", "Alben"),
            folder("playlists", "Playlists"),
            folder("folders", "Ordner"),
            folder("all_tracks", "Alle Titel")
        )
        if (parentId == "artists") return all.map { it.artist }.distinct().sortedBy { it.lowercase() }
            .map { folder("artist:${key(it)}", it) }
        if (parentId == "albums") return all.map { it.artist to it.album }.distinct()
            .sortedWith(compareBy({ it.second.lowercase() }, { it.first.lowercase() }))
            .map { (artist, album) -> folder("album:${key(artist)}:${key(album)}", "$album · $artist") }
        if (parentId == "folders") return directoryChildren("", all)
        if (parentId.startsWith("dir:")) return directoryChildren(Uri.decode(parentId.removePrefix("dir:")), all)
        if (parentId == "playlists") {
            val raw = context.getSharedPreferences("cm_playlists", Context.MODE_PRIVATE).getString("items", "[]") ?: "[]"
            return try {
                val array = JSONArray(raw)
                (0 until array.length()).mapNotNull { i ->
                    val name = array.optJSONObject(i)?.optString("name").orEmpty()
                    if (name.isBlank()) null else folder("playlist:${key(name)}", name)
                }
            } catch (_: Exception) { emptyList() }
        }
        if (parentId == "all_tracks") return all.sortedBy { it.name.lowercase() }.map(::playable)
        if (parentId.startsWith("artist:")) {
            val artist = Uri.decode(parentId.removePrefix("artist:"))
            return all.filter { it.artist == artist }.map { it.album }.distinct().sortedBy { it.lowercase() }
                .map { folder("album:${key(artist)}:${key(it)}", it) }
        }
        if (parentId.startsWith("album:")) {
            val parts = parentId.removePrefix("album:").split(":", limit = 2)
            if (parts.size != 2) return emptyList()
            val artist = Uri.decode(parts[0]); val album = Uri.decode(parts[1])
            return all.filter { it.artist == artist && it.album == album }.sortedBy { it.name.lowercase() }.map(::playable)
        }
        if (parentId.startsWith("playlist:")) {
            val name = Uri.decode(parentId.removePrefix("playlist:"))
            val raw = context.getSharedPreferences("cm_playlists", Context.MODE_PRIVATE).getString("items", "[]") ?: "[]"
            val ids = try {
                val array = JSONArray(raw)
                (0 until array.length()).mapNotNull { i ->
                    val item = array.optJSONObject(i) ?: return@mapNotNull null
                    if (item.optString("name") != name) return@mapNotNull null
                    val list = item.optJSONArray("ids") ?: return@mapNotNull null
                    (0 until list.length()).map { list.optString(it) }
                }.flatten()
            } catch (_: Exception) { emptyList() }
            val byId = all.associateBy { it.id }
            return ids.mapNotNull { byId[it] }.map(::playable)
        }
        return emptyList()
    }

    private fun directoryChildren(parentPath: String, all: List<CarTrack>): List<MediaItem> {
        val prefix = if (parentPath.isBlank()) "" else parentPath + "/"
        val directories = all.mapNotNull { track ->
            if (parentPath.isNotBlank() && !track.path.startsWith(prefix)) null else {
                val relative = track.path.removePrefix(prefix)
                relative.substringBefore("/", "").takeIf { it.isNotBlank() && relative.contains("/") }
            }
        }.distinct().sortedBy { it.lowercase() }
        val items = directories.map { name ->
            val fullPath = if (parentPath.isBlank()) name else parentPath + "/" + name
            folder("dir:" + key(fullPath), name)
        }.toMutableList()
        all.filter { it.path == parentPath }.sortedBy { it.name.lowercase() }.mapTo(items, ::playable)
        return items
    }

    private fun findItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT) return root()
        val all = tracks
        val staticNames = mapOf("artists" to "Künstler", "albums" to "Alben", "folders" to "Ordner", "playlists" to "Playlists", "all_tracks" to "Alle Titel", "books" to "Hörbücher", "all_books" to "Alle Kapitel")
        staticNames[mediaId]?.let { return folder(mediaId, it) }
        if (mediaId.startsWith("dir:")) return folder(mediaId, Uri.decode(mediaId.removePrefix("dir:")).substringAfterLast("/"))
        if (mediaId.startsWith("artist:")) {
            val name = Uri.decode(mediaId.removePrefix("artist:"))
            return if (all.any { it.artist == name }) folder(mediaId, name) else null
        }
        if (mediaId.startsWith("album:")) {
            val parts = mediaId.removePrefix("album:").split(":", limit = 2)
            if (parts.size != 2) return null
            val artist = Uri.decode(parts[0]); val album = Uri.decode(parts[1])
            return if (all.any { it.artist == artist && it.album == album }) folder(mediaId, album) else null
        }
        if (mediaId.startsWith("book:")) {
            val name = Uri.decode(mediaId.removePrefix("book:"))
            return if (all.any { it.album == name }) folder(mediaId, name) else null
        }
        if (mediaId.startsWith("playlist:")) return folder(mediaId, Uri.decode(mediaId.removePrefix("playlist:")))
        return all.firstOrNull { it.id == mediaId }?.let(::playable)
    }

    // Android Auto may send back media IDs without stream URIs when a user
    // selects a chapter. Resolve those IDs against the local OneDrive index.
    override fun onAddMediaItems(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>
    ): ListenableFuture<List<MediaItem>> {
        val future = SettableFuture.create<List<MediaItem>>()
        ioExecutor.execute {
            try {
                future.set(mediaItems.map { requested ->
                    if (requested.localConfiguration != null) requested
                    else findItem(requested.mediaId) ?: requested
                })
            } catch (_: Exception) {
                future.set(mediaItems)
            }
        }
        return future
    }

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(LibraryResult.ofItem(root(), params))

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
        ioExecutor.execute {
            try {
                val list = children(parentId)
                val size = pageSize.coerceAtLeast(1)
                val start = (page.coerceAtLeast(0) * size).coerceAtMost(list.size)
                val end = (start + size).coerceAtMost(list.size)
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(list.subList(start, end)), params))
            } catch (_: Exception) {
                future.set(LibraryResult.ofItemList(ImmutableList.of(), params))
            }
        }
        return future
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String
    ): ListenableFuture<LibraryResult<MediaItem>> {
        val future = SettableFuture.create<LibraryResult<MediaItem>>()
        ioExecutor.execute {
            try {
                val item = findItem(mediaId)
                future.set(if (item != null) LibraryResult.ofItem(item, null)
                    else LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE))
            } catch (_: Exception) {
                future.set(LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    companion object { private const val ROOT = "tothify_root" }
}
