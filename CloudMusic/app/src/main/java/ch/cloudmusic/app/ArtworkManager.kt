package ch.cloudmusic.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    data class Result(val artistsAdded: Int, val albumsAdded: Int, val skipped: Int)

    fun artistFile(artist: String): File = File(File(root, "artists"), "${key(artist)}.webp")
    fun albumFile(artist: String, album: String): File = File(File(root, "albums"), "${key(artist + "|||" + album)}.webp")

    suspend fun fillMissing(tracks: List<CloudTrack>): Result = withContext(Dispatchers.IO) {
        val groups = tracks.groupBy { artistOf(it) to albumOf(it) }
        val artists = groups.keys.map { it.first }.filter { it.isNotBlank() }.distinct()
        val albums = groups.keys.filter { it.first.isNotBlank() && it.second.isNotBlank() }.distinct()
        var artistsAdded = 0
        var albumsAdded = 0
        var skipped = 0
        for (artist in artists) {
            val target = artistFile(artist)
            if (target.exists() && target.length() > 0L) { skipped++; continue }
            val imageUrl = searchArtistImage(artist)
            if (imageUrl != null && saveSmallWebp(imageUrl, target)) artistsAdded++
        }
        for ((artist, album) in albums) {
            val target = albumFile(artist, album)
            if (target.exists() && target.length() > 0L) { skipped++; continue }
            val imageUrl = searchAlbumImage(artist, album)
            if (imageUrl != null && saveSmallWebp(imageUrl, target)) albumsAdded++
        }
        Result(artistsAdded, albumsAdded, skipped)
    }

    private fun searchArtistImage(name: String): String? {
        val json = getJson("https://api.deezer.com/search/artist?q=" + enc(name)) ?: return null
        val data = json.optJSONArray("data") ?: return null
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            if (normal(item.optString("name")) == normal(name)) {
                return item.optString("picture_medium").takeIf { it.startsWith("https://") }
                    ?: item.optString("picture_small").takeIf { it.startsWith("https://") }
            }
        }
        return null
    }

    private fun searchAlbumImage(artist: String, album: String): String? {
        val query = "artist:\"$artist\" album:\"$album\""
        val json = getJson("https://api.deezer.com/search/album?q=" + enc(query)) ?: return null
        val data = json.optJSONArray("data") ?: return null
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val titleMatches = normal(item.optString("title")) == normal(album)
            val artistMatches = normal(item.optJSONObject("artist")?.optString("name").orEmpty()) == normal(artist)
            if (titleMatches && artistMatches) {
                return item.optString("cover_medium").takeIf { it.startsWith("https://") }
                    ?: item.optString("cover_small").takeIf { it.startsWith("https://") }
            }
        }
        return null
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

    private fun artistOf(track: CloudTrack): String {
        val folders = track.name.substringBeforeLast(" · ", "").split("/")
        return if (folders.size >= 2) folders[folders.size - 2] else folders.firstOrNull().orEmpty()
    }
    private fun albumOf(track: CloudTrack): String = track.name.substringBeforeLast(" · ", "").substringAfterLast("/")
    private fun key(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.trim().lowercase().toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun normal(value: String): String = value.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}

@Composable
fun ArtworkImage(file: File, modifier: Modifier, shape: Shape, fallback: String) {
    val bitmap = remember(file.absolutePath, file.lastModified()) {
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
    }
    Surface(modifier = modifier, shape = shape, color = Color(0xFF294B36)) {
        if (bitmap != null) Image(bitmap = bitmap, contentDescription = null, contentScale = ContentScale.Crop)
        else Box(contentAlignment = Alignment.Center) {
            Text(fallback, color = Color(0xFF1ED760), style = MaterialTheme.typography.headlineMedium)
        }
    }
}
