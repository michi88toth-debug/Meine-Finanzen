package ch.cloudmusic.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class ArtworkManager(context: Context) {
    private val root = File(context.filesDir, "artwork").apply { mkdirs() }
    private val releaseDateFile = File(context.filesDir, "album_release_dates.json")
    private val releaseDates = mutableMapOf<String, String>().apply {
        try {
            val saved = JSONObject(releaseDateFile.readText())
            val keys = saved.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = saved.optString(key)
                if (value.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) put(key, value)
            }
        } catch (_: Exception) { }
    }

    fun releaseDate(artist: String, album: String): String? =
        releaseDates[key(artist + "|||" + album)]

    private fun saveReleaseDates() {
        try {
            val json = JSONObject()
            releaseDates.forEach { (k, v) -> json.put(k, v) }
            val temp = File(releaseDateFile.parentFile, releaseDateFile.name + ".tmp")
            temp.writeText(json.toString())
            if (temp.length() > 0L) {
                if (releaseDateFile.exists()) releaseDateFile.delete()
                temp.renameTo(releaseDateFile)
            }
        } catch (_: Exception) { }
    }
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Result(val artistsAdded: Int, val albumsAdded: Int, val skipped: Int)

    fun artistFile(artist: String): File = File(File(root, "artists"), "${key(artist)}.webp")
    fun albumFile(artist: String, album: String): File = File(File(root, "albums"), "${key(artist + "|||" + album)}.webp")
    fun artistName(track: CloudTrack): String = artistOf(track)
    fun albumName(track: CloudTrack): String = albumOf(track)

    suspend fun fillMissing(
        tracks: List<CloudTrack>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Result = withContext(Dispatchers.IO) {
        // Build compact unique sets instead of allocating a second map of every track.
        val artists = LinkedHashSet<String>()
        val albums = LinkedHashSet<Pair<String, String>>()
        tracks.forEach { track ->
            val artist = artistOf(track)
            val album = albumOf(track)
            if (artist.isNotBlank()) artists.add(artist)
            if (artist.isNotBlank() && album.isNotBlank()) albums.add(artist to album)
        }
        val total = artists.size + albums.size
        var completed = 0
        var artistsAdded = 0
        var albumsAdded = 0
        var skipped = 0
        withContext(Dispatchers.Main) { onProgress(0, total) }
        suspend fun reportProgress() {
            completed++
            // Avoid forcing a full Compose recomposition for every single image.
            if (completed % 8 == 0 || completed == total) {
                withContext(Dispatchers.Main) { onProgress(completed, total) }
            }
        }
        for (artist in artists) {
            try {
                val target = artistFile(artist)
                if (target.exists() && target.length() > 0L) skipped++
                else {
                    val imageUrl = searchArtistImage(artist)
                    if (imageUrl != null && saveSmallWebp(imageUrl, target)) artistsAdded++
                }
            } finally {
                reportProgress()
            }
        }
        var releaseDatesChanged = false
        for ((artist, album) in albums) {
            try {
                val target = albumFile(artist, album)
                val cached = target.exists() && target.length() > 0L
                val dateMissing = releaseDate(artist, album) == null
                // Existing covers are never downloaded or looked up again.
                // Only fetch metadata for a cached cover if its release date is still unknown.
                if (cached && !dateMissing) {
                    skipped++
                } else {
                    val metadata = searchAlbumMetadata(artist, album)
                    metadata.second?.let { date ->
                        releaseDates[key(artist + "|||" + album)] = date
                        releaseDatesChanged = true
                    }
                    if (cached) {
                        skipped++
                    } else {
                        val imageUrl = metadata.first
                        if (imageUrl != null && saveSmallWebp(imageUrl, target)) albumsAdded++
                        else skipped++
                    }
                }
            } finally {
                reportProgress()
            }
        }
        if (releaseDatesChanged) saveReleaseDates()
        Result(artistsAdded, albumsAdded, skipped)
    }

    private fun searchArtistImage(name: String): String? {
        // First choice: exact artist match on Deezer.
        val deezer = getJson("https://api.deezer.com/search/artist?q=" + enc(name))
        val data = deezer?.optJSONArray("data")
        if (data != null) {
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                if (normal(item.optString("name")) == normal(name)) {
                    val image = item.optString("picture_medium").takeIf { it.startsWith("https://") }
                        ?: item.optString("picture_small").takeIf { it.startsWith("https://") }
                    if (image != null) return image
                }
            }
        }

        // Fallback: Wikipedia page image for artists not listed by Deezer.
        // Require an exact page-title match to avoid assigning another artist's photo.
        val search = getJson(
            "https://en.wikipedia.org/w/api.php?action=query&list=search&srnamespace=0&srsearch=" +
                enc(name) + "&srlimit=8&format=json"
        ) ?: return null
        val results = search.optJSONObject("query")?.optJSONArray("search") ?: return null
        val exactTitle = (0 until results.length()).asSequence()
            .mapNotNull { results.optJSONObject(it)?.optString("title") }
            .firstOrNull { normal(it) == normal(name) } ?: return null
        val page = getJson(
            "https://en.wikipedia.org/w/api.php?action=query&prop=pageimages&piprop=thumbnail&pithumbsize=256&titles=" +
                enc(exactTitle) + "&format=json"
        ) ?: return null
        val pages = page.optJSONObject("query")?.optJSONObject("pages") ?: return null
        val iterator = pages.keys()
        while (iterator.hasNext()) {
            val item = pages.optJSONObject(iterator.next()) ?: continue
            val image = item.optJSONObject("thumbnail")?.optString("source").orEmpty()
            if (image.startsWith("https://")) return image
        }
        return null
    }

    private fun searchAlbumMetadata(artist: String, album: String): Pair<String?, String?> {
        // Deezer's fielded search can miss valid releases for punctuation, accents,
        // or differences in how the catalogue indexes artist/album names. Try
        // broader searches, but still require an exact normalized title AND artist
        // before accepting a cover so that unrelated albums are never assigned.
        val queries = listOf(
            "artist:\"$artist\" album:\"$album\"",
            "album:\"$album\"",
            album,
            "$artist $album"
        ).distinct()
        for (query in queries) {
            val json = getJson("https://api.deezer.com/search/album?q=" + enc(query)) ?: continue
            val data = json.optJSONArray("data") ?: continue
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val titleMatches = normal(item.optString("title")) == normal(album)
                val artistMatches = normal(item.optJSONObject("artist")?.optString("name").orEmpty()) == normal(artist)
                if (titleMatches && artistMatches) {
                    val image = item.optString("cover_medium").takeIf { it.startsWith("https://") }
                        ?: item.optString("cover_small").takeIf { it.startsWith("https://") }
                    val date = item.optString("release_date").takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
                    if (image != null || date != null) return image to date
                }
            }
        }
        return null to null
    }

    private fun getJson(url: String): JSONObject? = try {
        val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else JSONObject(response.body?.string().orEmpty())
        }
    } catch (_: Exception) { null }

    private fun saveSmallWebp(url: String, target: File): Boolean = try {
        val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return false
            val bytes = response.body?.bytes() ?: return false
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
            val scaled = Bitmap.createScaledBitmap(decoded, 112, 112, true)
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.outputStream().use { out ->
                @Suppress("DEPRECATION")
                scaled.compress(Bitmap.CompressFormat.WEBP, 48, out)
            }
            if (decoded !== scaled) scaled.recycle()
            decoded.recycle()
            if (temp.length() <= 0L) { temp.delete(); false }
            else { if (target.exists()) target.delete(); temp.renameTo(target) }
        }
    } catch (_: Exception) { false }

    private fun musicFolders(track: CloudTrack): List<String> =
        track.name.substringBeforeLast(" · ", "").split("/").filter { it.isNotBlank() }
            .dropWhile { it.equals("Sound", true) }

    private fun artistOf(track: CloudTrack): String {
        val folders = musicFolders(track)
        return if (folders.size >= 2) folders[folders.size - 2] else folders.firstOrNull().orEmpty()
    }
    private fun albumOf(track: CloudTrack): String = musicFolders(track).lastOrNull().orEmpty()
    private fun key(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.trim().lowercase().toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun normal(value: String): String = value.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}

@Composable
fun ArtworkImage(file: File, modifier: Modifier, shape: Shape, fallback: String) {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null,
        file.absolutePath,
        file.lastModified()
    ) {
        value = withContext(Dispatchers.IO) {
            if (file.isFile && file.length() > 0L) {
                BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
            } else null
        }
    }
    val currentBitmap = bitmap
    Surface(modifier = modifier, shape = shape, color = Color(0xFF294B36)) {
        if (currentBitmap != null) Image(bitmap = currentBitmap, contentDescription = null, contentScale = ContentScale.Crop)
        else Box(contentAlignment = Alignment.Center) {
            Text(fallback, color = Color(0xFF1ED760), style = MaterialTheme.typography.headlineMedium)
        }
    }
}


@Composable
fun PlaylistArtwork(
    trackIds: List<String>,
    tracks: List<CloudTrack>,
    artworkManager: ArtworkManager,
    modifier: Modifier = Modifier
) {
    val files = trackIds.mapNotNull { id -> tracks.firstOrNull { it.id == id } }
        .distinctBy { artworkManager.albumFile(artworkManager.artistName(it), artworkManager.albumName(it)).absolutePath }
        .map { artworkManager.albumFile(artworkManager.artistName(it), artworkManager.albumName(it)) }
        .filter { it.exists() && it.length() > 0L }
        .take(4)

    Surface(modifier = modifier, shape = CircleShape, color = Color(0xFF1B3028)) {
        when (files.size) {
            0 -> Box(contentAlignment = Alignment.Center) {
                androidx.compose.material3.Icon(
                    imageVector = androidx.compose.material.icons.Icons.Default.QueueMusic,
                    contentDescription = null,
                    tint = Color(0xFF1ED760),
                    modifier = Modifier.size(30.dp)
                )
            }
            1 -> ArtworkImage(files[0], Modifier.fillMaxSize(), RoundedCornerShape(0.dp), "♫")
            2 -> Row(Modifier.fillMaxSize()) {
                ArtworkImage(files[0], Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp), "♫")
                ArtworkImage(files[1], Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp), "♫")
            }
            else -> Column(Modifier.fillMaxSize()) {
                Row(Modifier.weight(1f)) {
                    ArtworkImage(files[0], Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp), "♫")
                    ArtworkImage(files[1], Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp), "♫")
                }
                Row(Modifier.weight(1f)) {
                    ArtworkImage(files[2], Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp), "♫")
                    if (files.size > 3) ArtworkImage(files[3], Modifier.weight(1f).fillMaxHeight(), RoundedCornerShape(0.dp), "♫")
                    else Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF1B3028)))
                }
            }
        }
    }
}


/** Separate, compact artwork cache and public catalogue lookup for audiobooks. */
class AudiobookArtworkManager(context: Context) {
    private val root = File(context.filesDir, "audiobook_artwork").apply { mkdirs() }
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Book(val title: String, val author: String)
    data class Result(val added: Int, val skipped: Int)

    fun bookFile(title: String, author: String): File =
        File(root, "${key(author + "|||" + title)}.webp")

    suspend fun fillMissing(
        books: List<Book>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Result = withContext(Dispatchers.IO) {
        val uniqueBooks = books.distinctBy { key(it.author + "|||" + it.title) }.filter { it.title.isNotBlank() }
        val total = uniqueBooks.size
        var completed = 0
        var added = 0
        var skipped = 0
        withContext(Dispatchers.Main) { onProgress(0, total) }
        for (book in uniqueBooks) {
            try {
                val target = bookFile(book.title, book.author)
                if (target.exists() && target.length() > 0L) skipped++
                else {
                    val image = searchGoogleBooks(book) ?: searchOpenLibrary(book)
                    if (image != null && saveSmallWebp(image, target)) added++
                }
            } finally {
                completed++
                withContext(Dispatchers.Main) { onProgress(completed, total) }
            }
        }
        Result(added, skipped)
    }

    // Google Books is a public catalogue search, not an Audible/BookBeat account scraper.
    private fun searchGoogleBooks(book: Book): String? {
        val q = "intitle:${book.title}" + if (book.author.isNotBlank()) " inauthor:${book.author}" else ""
        val json = getJson("https://www.googleapis.com/books/v1/volumes?q=" + enc(q) + "&maxResults=10")
            ?: return null
        val items = json.optJSONArray("items") ?: return null
        for (i in 0 until items.length()) {
            val info = items.optJSONObject(i)?.optJSONObject("volumeInfo") ?: continue
            if (normal(info.optString("title")) != normal(book.title)) continue
            val authors = info.optJSONArray("authors")
            if (book.author.isNotBlank() && (authors == null ||
                (0 until authors.length()).none { normal(authors.optString(it)) == normal(book.author) })) continue
            val links = info.optJSONObject("imageLinks") ?: continue
            val url = links.optString("thumbnail").ifBlank { links.optString("smallThumbnail") }
                .replace("http://", "https://")
            if (url.startsWith("https://")) return url
        }
        return null
    }

    private fun searchOpenLibrary(book: Book): String? {
        val query = "https://openlibrary.org/search.json?title=" + enc(book.title) +
            if (book.author.isNotBlank()) "&author=" + enc(book.author) + "&limit=10" else "&limit=10"
        val json = getJson(query) ?: return null
        val docs = json.optJSONArray("docs") ?: return null
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            if (normal(doc.optString("title")) != normal(book.title)) continue
            val authors = doc.optJSONArray("author_name")
            if (book.author.isNotBlank() && (authors == null ||
                (0 until authors.length()).none { normal(authors.optString(it)) == normal(book.author) })) continue
            val coverId = doc.optInt("cover_i", 0)
            if (coverId > 0) return "https://covers.openlibrary.org/b/id/$coverId-M.jpg"
        }
        return null
    }

    private fun getJson(url: String): JSONObject? = try {
        val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4 (audiobook artwork)").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else JSONObject(response.body?.string().orEmpty())
        }
    } catch (_: Exception) { null }

    private fun saveSmallWebp(url: String, target: File): Boolean = try {
        val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return false
            val bytes = response.body?.bytes() ?: return false
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return false
            val scaled = Bitmap.createScaledBitmap(decoded, 112, 112, true)
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.outputStream().use { out ->
                @Suppress("DEPRECATION")
                scaled.compress(Bitmap.CompressFormat.WEBP, 48, out)
            }
            if (decoded !== scaled) scaled.recycle()
            decoded.recycle()
            if (temp.length() <= 0L) { temp.delete(); false }
            else { if (target.exists()) target.delete(); temp.renameTo(target) }
        }
    } catch (_: Exception) { false }

    private fun key(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.trim().lowercase().toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun normal(value: String): String = value.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}
