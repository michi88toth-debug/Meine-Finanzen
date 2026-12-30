package ch.cloudmusic.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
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

object ArtworkDiagnostics {
    private val events = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val matchCount = java.util.concurrent.atomic.AtomicLong(0)
    private val imageCount = java.util.concurrent.atomic.AtomicLong(0)
    private val slowMatchCount = java.util.concurrent.atomic.AtomicLong(0)
    private val slowImageCount = java.util.concurrent.atomic.AtomicLong(0)

    fun recordMatch(kind: String, elapsedMs: Long, detail: String) {
        matchCount.incrementAndGet()
        if (elapsedMs >= 5L) slowMatchCount.incrementAndGet()
        events.add("MATCH $kind: ${elapsedMs}ms · $detail")
        trim()
    }

    fun recordImage(elapsedMs: Long, cacheHit: Boolean, exists: Boolean, file: String) {
        imageCount.incrementAndGet()
        if (elapsedMs >= 5L) slowImageCount.incrementAndGet()
        events.add("BILD ${elapsedMs}ms · Cache: ${if (cacheHit) "Treffer" else "kein Treffer"} · Datei: ${if (exists) "vorhanden" else "fehlt"} · $file")
        trim()
    }

    @Synchronized private fun trim() {
        while (events.size > 80) events.removeAt(0)
    }

    fun snapshot(): String = buildString {
        appendLine("CloudMusic – Bilddiagnose")
        appendLine("Suchvorgänge: ${matchCount.get()} (davon ≥5 ms: ${slowMatchCount.get()})")
        appendLine("Bild-Ladevorgänge: ${imageCount.get()} (davon ≥5 ms: ${slowImageCount.get()})")
        appendLine()
        val copy = synchronized(events) { events.toList() }
        if (copy.isEmpty()) append("Noch keine Messwerte. Öffne zuerst die Ordnerübersicht und einige Ordner.")
        else copy.takeLast(50).forEach { appendLine(it) }
    }

    fun reset() {
        synchronized(events) { events.clear() }
        matchCount.set(0); imageCount.set(0); slowMatchCount.set(0); slowImageCount.set(0)
    }
}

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
        forceRefresh: Boolean = false,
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
            if (completed % 8 == 0 && completed < total) {
                withContext(Dispatchers.Main) { onProgress(completed, total) }
            }
        }
        for (artist in artists) {
            try {
                val target = artistFile(artist)
                if (!forceRefresh && target.exists() && target.length() > 0L) skipped++
                else {
                    // Keep the previous image until a replacement has downloaded successfully.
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
                // A forced refresh replaces existing artwork with the best newly found match.
                if (cached && !forceRefresh && !dateMissing) {
                    skipped++
                } else {
                    val metadata = searchAlbumMetadata(artist, album)
                    metadata.second?.let { date ->
                        releaseDates[key(artist + "|||" + album)] = date
                        releaseDatesChanged = true
                    }
                    if (cached && !forceRefresh) {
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
        // 100% is published only after all post-processing and file writes are finished.
        if (total > 0) withContext(Dispatchers.Main) { onProgress(completed, total) }
        Result(artistsAdded, albumsAdded, skipped)
    }

    private fun searchArtistImage(name: String): String? {
        // Strip episode information accidentally included in an artist folder name.
        val baseArtist = artistSearchName(name)
        // Known catalogue aliases plus the original folder name.
        val aliases = when {
            normal(baseArtist) in setOf("diedreifragezeichen", "diedreifragezeichenfolge") ->
                listOf("Die drei ???", "The Three Investigators")
            else -> emptyList()
        }
        val candidates = (listOf(baseArtist, name) + aliases).distinctBy { normal(it) }

        // Deezer: try each known spelling and accept only an exact normalized
        // match against one of the requested names.
        for (candidate in candidates) {
            val deezer = getJson("https://api.deezer.com/search/artist?q=" + enc(candidate))
            val data = deezer?.optJSONArray("data") ?: continue
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val foundName = normal(item.optString("name"))
                if (candidates.any { normal(it) == foundName }) {
                    val image = item.optString("picture_medium").takeIf { it.startsWith("https://") }
                        ?: item.optString("picture_small").takeIf { it.startsWith("https://") }
                    if (image != null) return image
                }
            }
        }

        // iTunes Search API as an additional artist-image source. Use album artwork
        // only when the returned album belongs to the requested artist.
        for (candidate in candidates) {
            val json = getJson("https://itunes.apple.com/search?term=" + enc(candidate) + "&entity=album&limit=25&country=CH")
                ?: continue
            val results = json.optJSONArray("results") ?: continue
            var bestImage: String? = null
            var bestScore = 0.0
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val artistScore = matchScore(item.optString("artistName"), candidate)
                if (artistScore < 0.78) continue
                val image = item.optString("artworkUrl100")
                    .replace("100x100bb", "600x600bb")
                    .takeIf { it.startsWith("https://") } ?: continue
                if (artistScore > bestScore) { bestScore = artistScore; bestImage = image }
            }
            if (bestImage != null) return bestImage
        }

        // Search German Wikipedia first, then English. Only exact title/alias
        // matches are accepted, preventing a vaguely similar result being used.
        for (wiki in listOf("https://de.wikipedia.org", "https://en.wikipedia.org")) {
            for (candidate in candidates) {
                val search = getJson(
                    "$wiki/w/api.php?action=query&list=search&srnamespace=0&srsearch=" +
                        enc(candidate) + "&srlimit=8&format=json"
                ) ?: continue
                val results = search.optJSONObject("query")?.optJSONArray("search") ?: continue
                val exactTitle = (0 until results.length()).asSequence()
                    .mapNotNull { results.optJSONObject(it)?.optString("title") }
                    .firstOrNull { title -> candidates.any { normal(it) == normal(title) } } ?: continue
                val page = getJson(
                    "$wiki/w/api.php?action=query&prop=pageimages&piprop=thumbnail&pithumbsize=256&titles=" +
                        enc(exactTitle) + "&format=json"
                ) ?: continue
                val pages = page.optJSONObject("query")?.optJSONObject("pages") ?: continue
                val iterator = pages.keys()
                while (iterator.hasNext()) {
                    val item = pages.optJSONObject(iterator.next()) ?: continue
                    val image = item.optJSONObject("thumbnail")?.optString("source").orEmpty()
                    if (image.startsWith("https://")) return image
                }
            }
        }
        return null
    }

    private fun searchAlbumMetadata(artist: String, album: String): Pair<String?, String?> {
        // Keep the user's original names for storage/display, but search with
        // several normalized variants so years and edition labels don't block matches.
        val artists = searchVariants(artistSearchName(artist))
        val albums = albumSearchVariants(artist, album)
        val queries = buildList {
            artists.forEach { a ->
                albums.forEach { b ->
                    add("artist:\"$a\" album:\"$b\"")
                    add("$a $b")
                }
            }
            albums.forEach { b ->
                add("album:\"$b\"")
                add(b)
            }
        }.filter { it.isNotBlank() }.distinct().take(24)

        var bestImage: String? = null
        var bestDate: String? = null
        var bestScore = 0.0
        for (query in queries) {
            val json = getJson("https://api.deezer.com/search/album?q=" + enc(query)) ?: continue
            val data = json.optJSONArray("data") ?: continue
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val foundTitle = item.optString("title")
                val foundArtist = item.optJSONObject("artist")?.optString("name").orEmpty()
                // Compare against cleaned title/artist variants as well as the raw folder names.
                // Folder names often contain years, episode numbers or edition suffixes.
                val titleScore = albums.maxOfOrNull { matchScore(foundTitle, it) } ?: matchScore(foundTitle, album)
                val artistScore = artists.maxOfOrNull { matchScore(foundArtist, it) } ?: matchScore(foundArtist, artist)
                // Relaxed thresholds recover catalogue spelling/edition variations while still
                // requiring a credible match for BOTH album and artist.
                if (titleScore < 0.62 || artistScore < 0.60) continue

                val score = titleScore * 0.68 + artistScore * 0.32
                val image = item.optString("cover_big").takeIf { it.startsWith("https://") }
                    ?: item.optString("cover_medium").takeIf { it.startsWith("https://") }
                    ?: item.optString("cover_small").takeIf { it.startsWith("https://") }
                val date = item.optString("release_date")
                    .takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }

                if (date != null && bestDate == null) bestDate = date
                if (image != null && score > bestScore) {
                    bestScore = score
                    bestImage = image
                    if (date != null) bestDate = date
                }
            }
        }
        // iTunes fallback: search both combined artist+album terms and album-only
        // terms. Album-only queries recover results when folder artist spelling differs
        // from catalogue credits (e.g. featured artists, compilations, aliases).
        val itunesTerms = buildList {
            artists.forEach { a -> albums.forEach { b -> add("$a $b") } }
            albums.forEach { add(it) }
        }.distinct().take(24)
        for (term in itunesTerms) {
            val json = getJson("https://itunes.apple.com/search?term=" + enc(term) + "&entity=album&limit=50&country=CH")
                ?: continue
            val results = json.optJSONArray("results") ?: continue
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val foundTitle = item.optString("collectionName")
                val foundArtist = item.optString("artistName")
                val titleScore = albums.maxOfOrNull { matchScore(foundTitle, it) }
                    ?: matchScore(foundTitle, album)
                val artistScore = artists.maxOfOrNull { matchScore(foundArtist, it) }
                    ?: matchScore(foundArtist, artist)
                // Album-only search can find valid titles with catalogue artist credits
                // that differ slightly from the folder name; require a strong title match.
                if (titleScore < 0.70 || artistScore < 0.48) continue
                val score = titleScore * 0.72 + artistScore * 0.28
                val image = item.optString("artworkUrl100")
                    .replace("100x100bb", "600x600bb")
                    .takeIf { it.startsWith("https://") } ?: continue
                if (score > bestScore) {
                    bestScore = score
                    bestImage = image
                    val date = item.optString("releaseDate").take(10)
                    if (date.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) bestDate = date
                }
            }
        }
        return bestImage to bestDate
    }

    // Build normalized lookup tables once per library snapshot. Folder cards then
    // resolve artwork in O(1), instead of rescanning every artist and album.
    @Volatile private var artistIndexSource: List<String>? = null
    @Volatile private var artistIndex: Map<String, String> = emptyMap()
    @Volatile private var albumIndexSource: List<Pair<String, String>>? = null
    @Volatile private var albumTitleIndex: Map<String, Pair<String, String>> = emptyMap()
    @Volatile private var albumArtistTitleIndex: Map<String, Pair<String, String>> = emptyMap()
    @Volatile private var albumsByArtist: Map<String, List<Pair<String, String>>> = emptyMap()
    @Volatile private var albumsByInitial: Map<Char, List<Pair<String, String>>> = emptyMap()

    private data class CachedArtistMatch(val value: String?)
    private data class CachedAlbumMatch(val value: Pair<String, String>?)
    private val artistMatchCache = java.util.concurrent.ConcurrentHashMap<String, CachedArtistMatch>()
    private val albumMatchCache = java.util.concurrent.ConcurrentHashMap<String, CachedAlbumMatch>()

    @Synchronized
    private fun ensureArtistIndex(artists: List<String>) {
        if (artistIndexSource === artists) return
        val index = HashMap<String, String>(artists.size * 2)
        artists.forEach { value ->
            val key = normal(value)
            if (key.isNotBlank() && !index.containsKey(key)) index[key] = value
        }
        artistIndex = index
        artistMatchCache.clear()
        artistIndexSource = artists
    }

    @Synchronized
    private fun ensureAlbumIndex(albums: List<Pair<String, String>>) {
        if (albumIndexSource === albums) return
        val byTitle = HashMap<String, Pair<String, String>>(albums.size * 2)
        val byArtistTitle = HashMap<String, Pair<String, String>>(albums.size * 2)
        val byArtist = HashMap<String, MutableList<Pair<String, String>>>()
        val byInitial = HashMap<Char, MutableList<Pair<String, String>>>()
        albums.forEach { item ->
            val title = normal(item.second)
            val artist = normal(item.first)
            if (title.isNotBlank()) {
                if (!byTitle.containsKey(title)) byTitle[title] = item
                byInitial.getOrPut(title.first()) { mutableListOf() }.add(item)
                if (artist.isNotBlank()) {
                    val key = "$artist|$title"
                    if (!byArtistTitle.containsKey(key)) byArtistTitle[key] = item
                    byArtist.getOrPut(artist) { mutableListOf() }.add(item)
                }
            }
        }
        albumTitleIndex = byTitle
        albumArtistTitleIndex = byArtistTitle
        albumsByArtist = byArtist
        albumsByInitial = byInitial
        albumMatchCache.clear()
        albumIndexSource = albums
    }

    fun matchingArtist(name: String, artists: List<String>): String? {
        val started = System.nanoTime()
        val wanted = normal(name)
        if (wanted.isBlank()) return null
        ensureArtistIndex(artists)
        val cached = artistMatchCache[wanted]
        val result = if (cached != null) cached.value else {
            val exact = artistIndex[wanted]
            val found = exact ?: artists.asSequence()
                .filter { candidate ->
                    val candidateKey = normal(candidate)
                    candidateKey.isNotBlank() &&
                        (candidateKey.first() == wanted.first() ||
                            candidateKey.startsWith(wanted.take(2)) ||
                            wanted.startsWith(candidateKey.take(2))) &&
                        kotlin.math.abs(candidateKey.length - wanted.length) <= maxOf(2, wanted.length / 5)
                }
                .firstOrNull { matchScore(it, name) >= 0.82 }
            artistMatchCache[wanted] = CachedArtistMatch(found)
            found
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        ArtworkDiagnostics.recordMatch("Interpret", elapsedMs, "Einträge: ${artists.size} · Treffer: ${result != null} · $name")
        return result
    }

    fun matchingAlbum(name: String, albums: List<Pair<String, String>>, artist: String? = null): Pair<String, String>? {
        val started = System.nanoTime()
        val wanted = normal(name)
        if (wanted.isBlank()) return null
        ensureAlbumIndex(albums)
        val artistKey = artist?.let { normal(it) }.orEmpty()
        val cacheKey = "$artistKey|$wanted"
        val cached = albumMatchCache[cacheKey]
        val result = if (cached != null) cached.value else {
            val exact = if (artist == null) albumTitleIndex[wanted]
                else albumArtistTitleIndex["$artistKey|$wanted"]
            val found = exact ?: run {
                // Search only within the selected artist when possible. Without an
                // artist, compare titles sharing the same initial and similar length.
                val candidates = if (artist != null) {
                    albumsByArtist[artistKey].orEmpty()
                } else {
                    albumsByInitial[wanted.first()].orEmpty()
                }
                candidates.asSequence()
                    .filter { item ->
                        val title = normal(item.second)
                        kotlin.math.abs(title.length - wanted.length) <= maxOf(2, wanted.length / 5)
                    }
                    .map { item -> item to matchScore(item.second, name) }
                    .filter { it.second >= 0.82 }
                    .maxByOrNull { it.second }?.first
            }
            albumMatchCache[cacheKey] = CachedAlbumMatch(found)
            found
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        ArtworkDiagnostics.recordMatch("Album", elapsedMs, "Einträge: ${albums.size} · Treffer: ${result != null} · $name")
        return result
    }

    private fun getJson(url: String): JSONObject? = try {
        val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else JSONObject(response.body?.string().orEmpty())
        }
    } catch (_: Exception) { null }

    private fun saveSmallWebp(url: String, target: File): Boolean {
        var decoded: Bitmap? = null
        var scaled: Bitmap? = null
        val temp = File(target.parentFile, target.name + ".tmp")
        return try {
            val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4").build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return false
                val body = response.body ?: return false
                if (body.contentLength() > 20L * 1024L * 1024L) return false
                val bytes = body.bytes()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 448) sample *= 2
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return false
                scaled = Bitmap.createScaledBitmap(decoded!!, 112, 112, true)
                target.parentFile?.mkdirs()
                temp.outputStream().use { out ->
                    @Suppress("DEPRECATION")
                    scaled!!.compress(Bitmap.CompressFormat.WEBP, 48, out)
                }
                if (temp.length() <= 0L) return false
                // Replace only after a complete, valid new image is on disk.
                val backup = File(target.parentFile, target.name + ".bak")
                if (backup.exists()) backup.delete()
                val hadTarget = target.exists()
                if (hadTarget && !target.renameTo(backup)) return false
                if (temp.renameTo(target)) {
                    if (backup.exists()) backup.delete()
                    true
                } else {
                    if (hadTarget && backup.exists()) backup.renameTo(target)
                    false
                }
            }
        } catch (_: Exception) {
            false
        } catch (_: OutOfMemoryError) {
            false
        } finally {
            if (scaled != null && scaled !== decoded) scaled?.recycle()
            decoded?.recycle()
            if (temp.exists()) temp.delete()
        }
    }

    private fun musicFolders(track: CloudTrack): List<String> =
        track.name.substringBeforeLast(" · ", "").split("/").filter { it.isNotBlank() }
            .dropWhile { it.equals("Sound", true) }

    private fun artistOf(track: CloudTrack): String {
        val folders = musicFolders(track)
        return if (folders.size >= 2) folders[folders.size - 2] else folders.firstOrNull().orEmpty()
    }
    private fun albumOf(track: CloudTrack): String = musicFolders(track).lastOrNull().orEmpty()
    private fun artistSearchName(value: String): String {
        val compact = value.trim()
        // Preserve the canonical series name when episode metadata is appended to it.
        val threeQuestionMarks = Regex("""(?i)^\s*die\s+drei\s+(?:fragezeichen|\?{3})(?=$|\s*[-–—|:]?\s*[\(\[]?\s*(?:folge|episode|nr\.?|nummer)\b)""")
        if (threeQuestionMarks.containsMatchIn(compact)) return "Die drei ???"
        return compact
            .replace(Regex("""^\s*\d{1,4}\s*[-–—|.:)]\s*"""), "")
            .replace(Regex("""(?i)\s*[-–—|:]?\s*(?:folge|episode|nr\.?|nummer)\s*#?\s*\d+.*$"""), "")
            .trim().trimEnd('-', '–', '—', '|', ':').trim()
            .ifBlank { compact }
    }

    private fun albumSearchVariants(artist: String, album: String): List<String> {
        val candidates = LinkedHashSet<String>()
        candidates.addAll(searchVariants(album))
        val artistNames = listOf(artist, artistSearchName(artist), "Die drei Fragezeichen", "Die drei ???")
            .distinctBy { normal(it) }
        for (name in artistNames) {
            val escaped = Regex.escape(name)
            val withoutArtist = album.replace(Regex("""(?i)^\s*$escaped\s*[-–—|:]?\s*"""), "").trim()
            if (withoutArtist.isNotBlank() && normal(withoutArtist) != normal(album)) {
                candidates.addAll(searchVariants(withoutArtist))
            }
        }
        // Remove episode number markers while keeping the actual episode title.
        val episodeClean = candidates.toList().map { candidate ->
            candidate
                .replace(Regex("""(?i)^\s*(?:folge|episode|nr\.?|nummer)\s*#?\s*\d+\s*[-–—|:]?\s*"""), "")
                .replace(Regex("""(?i)\s*[-–—|:]?\s*\((?:folge|episode|nr\.?|nummer)\s*#?\s*\d+\)\s*$"""), "")
                .trim()
        }
        episodeClean.filter { it.isNotBlank() && it.any(Char::isLetter) }.forEach { candidates.add(it) }
        return candidates.filter { it.isNotBlank() && it.any(Char::isLetter) }.distinct().take(10)
    }

    private fun key(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.trim().lowercase().toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun searchVariants(value: String): List<String> {
        val cleaned = value
            // Remove leading series/episode numbers, e.g. "006 - Title".
            .replace(Regex("""^\s*\d{1,4}\s*[-–—|.:)]\s*"""), "")
            // Remove bracketed release years, e.g. (1998), [2024].
            .replace(Regex("""\s*[\(\[\{（【]\s*(?:19|20)\d{2}\s*[\)\]\}）】]"""), " ")
            // Remove edition/remaster qualifiers when they are written in brackets.
            .replace(
                Regex("""\s*[\(\[\{（【][^)\]\}）】]*(?:remaster(?:ed)?|deluxe|expanded|anniversary|special edition|bonus tracks?|collector'?s edition|限定版)[^)\]\}）】]*[\)\]\}）】]""", RegexOption.IGNORE_CASE),
                " "
            )
            // Remove common trailing edition labels without deleting meaningful title words.
            .replace(Regex("""\s*[-–—]\s*(?:\d{4}\s+)?(?:remaster(?:ed)?|deluxe edition|expanded edition|anniversary edition|special edition)\s*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
        // Keep the untouched folder/catalogue spelling first. Then try cleaned,
        // punctuation and German transliteration variants (Frei.Wild/Frei Wild/Freiwild,
        // Müller/Mueller), without ever changing the visible library names.
        val base = listOf(value.trim(), cleaned).filter { it.isNotBlank() }.distinct()
        val variants = LinkedHashSet<String>()
        variants.addAll(base)
        base.forEach { candidate ->
            val spacedPunctuation = candidate.replace(Regex("""[._]+"""), " ")
                .replace(Regex("""\s+"""), " ").trim()
            val compactPunctuation = candidate.replace(Regex("""[._\s]+"""), "")
            val transliterated = candidate
                .replace("ä", "ae", ignoreCase = true)
                .replace("ö", "oe", ignoreCase = true)
                .replace("ü", "ue", ignoreCase = true)
                .replace("ß", "ss", ignoreCase = true)
            listOf(spacedPunctuation, compactPunctuation, transliterated).forEach {
                if (it.isNotBlank()) variants.add(it)
            }
        }
        return variants.toList().take(5)
    }

    private fun normal(value: String): String {
        val withoutEditions = searchVariants(value).lastOrNull().orEmpty()
        val decomposed = java.text.Normalizer.normalize(withoutEditions, java.text.Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{M}+"), "")
            .lowercase()
            .replace("&", "and")
            .replace(Regex("[^\\p{L}\\p{N}]"), "")
    }

    private fun matchScore(left: String, right: String): Double {
        val x = normal(left)
        val y = normal(right)
        if (x.isBlank() || y.isBlank()) return 0.0
        if (x == y) return 1.0
        if (x.startsWith(y) || y.startsWith(x) || x.contains(y) || y.contains(x)) {
            return minOf(x.length, y.length).toDouble() / maxOf(x.length, y.length)
        }
        val previous = IntArray(y.length + 1) { it }
        for (i in x.indices) {
            var diagonal = previous[0]
            previous[0] = i + 1
            for (j in y.indices) {
                val above = previous[j + 1]
                previous[j + 1] = minOf(previous[j + 1] + 1, previous[j] + 1, diagonal + if (x[i] == y[j]) 0 else 1)
                diagonal = above
            }
        }
        return 1.0 - previous[y.length].toDouble() / maxOf(x.length, y.length)
    }
    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}

private object ArtworkBitmapCache {
    // Small process-wide cache: avoid repeated disk decoding and bound bitmap memory.
    private val cache = object : android.util.LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    fun get(key: String): Bitmap? = cache.get(key)
    fun put(key: String, bitmap: Bitmap) { cache.put(key, bitmap) }
}

@Composable
fun ArtworkImage(file: File, modifier: Modifier, shape: Shape, fallback: String) {
    val path = file.absolutePath
    val modified = file.lastModified()
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null, path, modified
    ) {
        val started = System.nanoTime()
        var cacheHit = false
        value = withContext(Dispatchers.IO) {
            if (!file.isFile || file.length() <= 0L) null
            else try {
                val cacheKey = "$path|$modified|${file.length()}"
                val cached = ArtworkBitmapCache.get(cacheKey)
                if (cached != null && !cached.isRecycled) {
                    cacheHit = true
                    cached.asImageBitmap()
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null
                    else {
                        var sample = 1
                        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 112) sample *= 2
                        val options = BitmapFactory.Options().apply {
                            inSampleSize = sample.coerceAtLeast(1)
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        BitmapFactory.decodeFile(path, options)?.also { ArtworkBitmapCache.put(cacheKey, it) }?.asImageBitmap()
                    }
                }
            } catch (_: Exception) { null }
            catch (_: OutOfMemoryError) { null }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        ArtworkDiagnostics.recordImage(elapsedMs, cacheHit, file.isFile, file.name)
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
    tracksById: Map<String, CloudTrack>,
    artworkManager: ArtworkManager,
    modifier: Modifier = Modifier
) {
    val files = remember(trackIds, tracksById, artworkManager) {
        trackIds.mapNotNull { id -> tracksById[id] }
            .distinctBy { artworkManager.albumFile(artworkManager.artistName(it), artworkManager.albumName(it)).absolutePath }
            .map { artworkManager.albumFile(artworkManager.artistName(it), artworkManager.albumName(it)) }
            .filter { it.exists() && it.length() > 0L }
            .take(4)
    }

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

    data class Book(val title: String, val author: String, val volumeTitles: List<String> = emptyList())
    data class Result(val added: Int, val skipped: Int)
    private data class CatalogHit(val title: String, val author: String, val series: String, val cover: String)

    fun bookFile(title: String, author: String): File =
        File(root, "${key(author + "|||" + title)}.webp")

    suspend fun fillMissing(
        books: List<Book>,
        forceRefresh: Boolean = false,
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
                val cached = target.exists() && target.length() > 0L
                if (cached && !forceRefresh) skipped++
                else {
                    // Storytel and BookBeat are searched first. The old image is
                    // kept unless a credible replacement was downloaded successfully.
                    val image = searchStorytel(book) ?: searchBookBeat(book)
                        ?: searchGoogleBooks(book) ?: searchOpenLibrary(book)
                    if (image != null && saveSmallWebp(image, target)) added++ else skipped++
                }
            } finally {
                completed++
                if (completed % 8 == 0 && completed < total) {
                    withContext(Dispatchers.Main) { onProgress(completed, total) }
                }
            }
        }
        // Publish 100% only once every book lookup and cover write has returned.
        if (total > 0) withContext(Dispatchers.Main) { onProgress(completed, total) }
        Result(added, skipped)
    }

    // Google Books is a public catalogue search, not an Audible/BookBeat account scraper.

    private fun searchTitles(book: Book): List<String> =
        (listOf(book.title) + book.volumeTitles)
            .map { it.replace(Regex("""(?i)\s*[\(\[\{（【]\s*(?:19|20)\d{2}\s*[\)\]\}）】]"""), "").trim() }
            .filter { it.isNotBlank() && it.any(Char::isLetter) }
            .distinctBy { normal(it) }.take(3)

    private fun searchStorytel(book: Book): String? {
        for (title in searchTitles(book)) {
            val urls = listOf(
                "https://www.storytel.com/ch/search?query=" + enc(title),
                "https://www.storytel.com/de/search?query=" + enc(title),
                "https://www.storytel.de/search?query=" + enc(title),
                "https://www.storytel.com/search?query=" + enc(title),
                "https://www.storytel.com/api/search.action?q=" + enc(title)
            )
            for (url in urls) {
                val body = getBody(url) ?: continue
                val hit = bestCatalogHit(parseCatalogHits(body, "https://www.storytel.com"), book)
                if (hit != null) return hit
            }
        }
        return null
    }

    private fun searchBookBeat(book: Book): String? {
        for (title in searchTitles(book)) {
            val urls = listOf(
                "https://www.bookbeat.ch/search?q=" + enc(title),
                "https://www.bookbeat.com/ch/search?q=" + enc(title),
                "https://www.bookbeat.com/search?q=" + enc(title),
                "https://www.bookbeat.de/search?q=" + enc(title)
            )
            for (url in urls) {
                val body = getBody(url) ?: continue
                val hit = bestCatalogHit(parseCatalogHits(body, "https://www.bookbeat.ch"), book)
                if (hit != null) return hit
            }
        }
        return null
    }

    private fun bestCatalogHit(hits: List<CatalogHit>, book: Book): String? {
        var best: String? = null
        var bestScore = 0.0
        for (hit in hits) {
            if (!hit.cover.startsWith("https://")) continue
            val titleScore = matchScore(hit.title, book.title)
            val seriesScore = matchScore(hit.series, book.title)
            val volumeScore = book.volumeTitles.maxOfOrNull { matchScore(hit.title, it) } ?: 0.0
            val score = maxOf(titleScore,
                if (seriesScore >= 0.62) seriesScore * 0.30 + volumeScore * 0.70 else 0.0)
            val adjusted = if (book.author.isNotBlank() && hit.author.isNotBlank() &&
                matchScore(hit.author, book.author) >= 0.75) minOf(1.0, score + 0.04) else score
            if (adjusted >= 0.72 && adjusted > bestScore) {
                bestScore = adjusted
                best = hit.cover
            }
        }
        return best
    }

    private fun parseCatalogHits(body: String, baseUrl: String): List<CatalogHit> {
        val hits = ArrayList<CatalogHit>()
        fun parse(json: String) {
            try { collectCatalogHits(JSONObject(json), hits, 0, baseUrl) } catch (_: Exception) { }
        }
        parse(body)
        if (hits.isNotEmpty()) return hits.distinctBy { normal(it.title) + "|" + it.cover }
        val scripts = Regex("""(?is)<script[^>]*(?:id=["']__NEXT_DATA__["']|type=["']application/ld\+json["'])[^>]*>(.*?)</script>""")
        scripts.findAll(body).forEach { parse(it.groupValues[1].trim()) }
        return hits.distinctBy { normal(it.title) + "|" + it.cover }
    }

    private fun collectCatalogHits(value: Any?, hits: MutableList<CatalogHit>, depth: Int, baseUrl: String) {
        if (depth > 18) return
        when (value) {
            is JSONObject -> {
                val title = value.optString("title").ifBlank { value.optString("name") }
                val cover = catalogCover(value, baseUrl)
                if (title.isNotBlank() && cover.isNotBlank()) {
                    val author = value.optString("authorsAsString")
                        .ifBlank { value.optString("authorName") }
                        .ifBlank { value.optString("author") }
                        .ifBlank { catalogNames(value.opt("authors")) }
                    val series = value.optString("seriesName")
                        .ifBlank { value.optJSONObject("series")?.optString("name").orEmpty() }
                    hits.add(CatalogHit(title, author, series, cover))
                }
                val keys = value.keys()
                while (keys.hasNext()) {
                    val child = value.opt(keys.next())
                    if (child is JSONObject || child is org.json.JSONArray)
                        collectCatalogHits(child, hits, depth + 1, baseUrl)
                }
            }
            is org.json.JSONArray -> for (i in 0 until value.length())
                collectCatalogHits(value.opt(i), hits, depth + 1, baseUrl)
        }
    }

    private fun catalogNames(value: Any?): String = when (value) {
        is String -> value
        is JSONObject -> value.optString("name")
        is org.json.JSONArray -> (0 until value.length()).mapNotNull { i ->
            val item = value.opt(i)
            when (item) {
                is String -> item
                is JSONObject -> item.optString("name").takeIf { it.isNotBlank() }
                else -> null
            }
        }.joinToString(" ")
        else -> ""
    }

    private fun catalogCover(item: JSONObject, baseUrl: String): String {
        for (name in listOf("largeCover", "coverUrl", "coverURL", "imageUrl", "imageURL", "coverImageUrl", "thumbnail", "image")) {
            val raw = when (val value = item.opt(name)) {
                is String -> value
                is JSONObject -> value.optString("url").ifBlank { value.optString("src") }
                else -> ""
            }
            normalizeCatalogUrl(raw, baseUrl).takeIf { it.isNotBlank() }?.let { return it }
        }
        val cover = item.opt("cover")
        if (cover is String) return normalizeCatalogUrl(cover, baseUrl)
        if (cover is JSONObject) {
            val sizes = cover.optJSONArray("sizes")
            if (sizes != null) {
                var bestUrl = ""
                var bestWidth = -1
                for (i in 0 until sizes.length()) {
                    val size = sizes.optJSONObject(i) ?: continue
                    val url = normalizeCatalogUrl(size.optString("url"), baseUrl)
                    val width = size.optInt("width")
                    if (url.isNotBlank() && width >= bestWidth) { bestWidth = width; bestUrl = url }
                }
                if (bestUrl.isNotBlank()) return bestUrl
            }
            return normalizeCatalogUrl(cover.optString("url").ifBlank { cover.optString("src") }, baseUrl)
        }
        return ""
    }

    private fun normalizeCatalogUrl(raw: String, baseUrl: String): String = when {
        raw.startsWith("https://") -> raw
        raw.startsWith("//") -> "https:" + raw
        raw.startsWith("/") -> baseUrl.trimEnd('/') + raw
        else -> ""
    }

    private fun getBody(url: String): String? = try {
        val request = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/json,application/xhtml+xml")
            .header("Accept-Language", "de-CH,de;q=0.9,en;q=0.7").build()
        http.newCall(request).execute().use { response ->
            if (response.isSuccessful) response.body?.string() else null
        }
    } catch (_: Exception) { null }

    private fun searchGoogleBooks(book: Book): String? {
        val queries = listOf(
            "intitle:${book.title}" + if (book.author.isNotBlank()) " inauthor:${book.author}" else "",
            book.title,
            book.title.substringBefore(" - "),
            book.title.substringBefore(":")
        ).filter { it.isNotBlank() }.distinct()
        for (query in queries) {
            val json = getJson("https://www.googleapis.com/books/v1/volumes?q=" + enc(query) + "&maxResults=20")
                ?: continue
            val items = json.optJSONArray("items") ?: continue
            var bestUrl: String? = null
            var bestScore = 0.0
            for (i in 0 until items.length()) {
                val info = items.optJSONObject(i)?.optJSONObject("volumeInfo") ?: continue
                val titleScore = matchScore(info.optString("title"), book.title)
                if (titleScore < 0.72) continue
                val authors = info.optJSONArray("authors")
                if (book.author.isNotBlank() && (authors == null ||
                    (0 until authors.length()).none { matchScore(authors.optString(it), book.author) >= 0.78 })) continue
                val links = info.optJSONObject("imageLinks") ?: continue
                val url = links.optString("thumbnail").ifBlank { links.optString("smallThumbnail") }
                    .replace("http://", "https://")
                if (url.startsWith("https://") && titleScore > bestScore) {
                    bestScore = titleScore
                    bestUrl = url
                }
            }
            if (bestUrl != null) return bestUrl
        }
        return null
    }

    private fun searchOpenLibrary(book: Book): String? {
        val query = "https://openlibrary.org/search.json?title=" + enc(book.title) + "&limit=30"
        val json = getJson(query) ?: return null
        val docs = json.optJSONArray("docs") ?: return null
        var bestCover: String? = null
        var bestScore = 0.0
        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val titleScore = matchScore(doc.optString("title"), book.title)
            if (titleScore < 0.72) continue
            val authors = doc.optJSONArray("author_name")
            if (book.author.isNotBlank() && (authors == null ||
                (0 until authors.length()).none { matchScore(authors.optString(it), book.author) >= 0.78 })) continue
            val coverId = doc.optInt("cover_i", 0)
            if (coverId > 0 && titleScore > bestScore) {
                bestScore = titleScore
                bestCover = "https://covers.openlibrary.org/b/id/$coverId-M.jpg"
            }
        }
        return bestCover
    }

    private fun getJson(url: String): JSONObject? = try {
        val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4 (audiobook artwork)").build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) null else JSONObject(response.body?.string().orEmpty())
        }
    } catch (_: Exception) { null }

    private fun saveSmallWebp(url: String, target: File): Boolean {
        var decoded: Bitmap? = null
        var scaled: Bitmap? = null
        val temp = File(target.parentFile, target.name + ".tmp")
        return try {
            val request = Request.Builder().url(url).header("User-Agent", "CloudMusic/0.4").build()
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return false
                val body = response.body ?: return false
                if (body.contentLength() > 20L * 1024L * 1024L) return false
                val bytes = body.bytes()
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 448) sample *= 2
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return false
                scaled = Bitmap.createScaledBitmap(decoded!!, 112, 112, true)
                target.parentFile?.mkdirs()
                temp.outputStream().use { out ->
                    @Suppress("DEPRECATION")
                    scaled!!.compress(Bitmap.CompressFormat.WEBP, 48, out)
                }
                if (temp.length() <= 0L) return false
                // Replace only after a complete, valid new image is on disk.
                val backup = File(target.parentFile, target.name + ".bak")
                if (backup.exists()) backup.delete()
                val hadTarget = target.exists()
                if (hadTarget && !target.renameTo(backup)) return false
                if (temp.renameTo(target)) {
                    if (backup.exists()) backup.delete()
                    true
                } else {
                    if (hadTarget && backup.exists()) backup.renameTo(target)
                    false
                }
            }
        } catch (_: Exception) {
            false
        } catch (_: OutOfMemoryError) {
            false
        } finally {
            if (scaled != null && scaled !== decoded) scaled?.recycle()
            decoded?.recycle()
            if (temp.exists()) temp.delete()
        }
    }

    private fun key(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.trim().lowercase().toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun normal(value: String): String = value.trim().lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")
    private fun matchScore(left: String, right: String): Double {
        // Ignore a release year appended in brackets to a folder/album title,
        // e.g. "Greatest Hits (2014)" versus "Greatest Hits".
        fun withoutBracketedYear(value: String): String = value.replace(
            Regex("""\s*[\(\[\{（【]\s*(?:19|20)\d{2}\s*[\)\]\}）】]"""),
            ""
        )
        val x = normal(withoutBracketedYear(left))
        val y = normal(withoutBracketedYear(right))
        if (x.isBlank() || y.isBlank()) return 0.0
        if (x == y) return 1.0
        if (x.startsWith(y) || y.startsWith(x) || x.contains(y) || y.contains(x)) {
            return minOf(x.length, y.length).toDouble() / maxOf(x.length, y.length)
        }
        val previous = IntArray(y.length + 1) { it }
        for (i in x.indices) {
            var diagonal = previous[0]
            previous[0] = i + 1
            for (j in y.indices) {
                val above = previous[j + 1]
                previous[j + 1] = minOf(previous[j + 1] + 1, previous[j] + 1, diagonal + if (x[i] == y[j]) 0 else 1)
                diagonal = above
            }
        }
        return 1.0 - previous[y.length].toDouble() / maxOf(x.length, y.length)
    }
    private fun enc(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}
