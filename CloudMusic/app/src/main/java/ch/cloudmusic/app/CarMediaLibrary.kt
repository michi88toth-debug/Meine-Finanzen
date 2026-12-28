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

    private val tracks: List<CarTrack>
        get() = loadTracks()

    private fun loadTracks(): List<CarTrack> {
        val fileName = if (audiobooks) "cloudmusic_audiobooks.json" else "cloudmusic_tracks.json"
        return try {
            val file = context.getFileStreamPath(fileName)
            if (!file.exists()) return emptyList()
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("id")
                val name = item.optString("name")
                val url = item.optString("url")
                if (id.isBlank() || name.isBlank() || url.isBlank()) null else CarTrack(id, name, url)
            }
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
            if (parentId == ROOT) return listOf(folder("books", "Hörbücher"), folder("all_books", "Alle Kapitel"))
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
            folder("all_tracks", "Alle Titel")
        )
        if (parentId == "artists") return all.map { it.artist }.distinct().sortedBy { it.lowercase() }
            .map { folder("artist:${key(it)}", it) }
        if (parentId == "albums") return all.map { it.artist to it.album }.distinct()
            .sortedWith(compareBy({ it.second.lowercase() }, { it.first.lowercase() }))
            .map { (artist, album) -> folder("album:${key(artist)}:${key(album)}", "$album · $artist") }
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

    private fun findItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT) return root()
        val knownParents = if (audiobooks) listOf(ROOT, "books", "all_books") else
            listOf(ROOT, "artists", "albums", "playlists", "all_tracks") +
                children("artists").map { it.mediaId } + children("albums").map { it.mediaId } +
                children("playlists").map { it.mediaId } +
                children("artists").flatMap { children(it.mediaId) }.map { it.mediaId }
        for (parent in knownParents) {
            children(parent).firstOrNull { it.mediaId == mediaId }?.let { return it }
        }
        tracks.firstOrNull { it.id == mediaId }?.let { return playable(it) }
        if (audiobooks) children("books").firstOrNull { it.mediaId == mediaId }?.let { return it }
        return null
    }

    override fun onGetLibraryRoot(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<LibraryResult<MediaItem>> =
        Futures.immediateFuture(MediaLibraryService.LibraryResult.ofItem(root(), params))

    override fun onGetChildren(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?
    ): ListenableFuture<MediaLibraryService.LibraryResult<ImmutableList<MediaItem>>> {
        val list = children(parentId)
        val start = (page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)).coerceAtMost(list.size)
        val end = (start + pageSize.coerceAtLeast(1)).coerceAtMost(list.size)
        return Futures.immediateFuture(MediaLibraryService.LibraryResult.ofItemList(ImmutableList.copyOf(list.subList(start, end)), params))
    }

    override fun onGetItem(
        session: MediaLibraryService.MediaLibrarySession,
        browser: MediaSession.ControllerInfo,
        mediaId: String
    ): ListenableFuture<MediaLibraryService.LibraryResult<MediaItem>> {
        val item = findItem(mediaId)
        val result = if (item != null) MediaLibraryService.LibraryResult.ofItem(item, null)
            else MediaLibraryService.LibraryResult.ofError(androidx.media3.session.SessionError.ERROR_BAD_VALUE)
        return Futures.immediateFuture(result)
    }

    companion object { private const val ROOT = "tothify_root" }
}
