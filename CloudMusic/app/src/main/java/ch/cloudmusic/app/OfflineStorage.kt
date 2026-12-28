package ch.cloudmusic.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

data class OfflineCollection(val key: String, val kind: String, val title: String, val trackIds: List<String>)

class OfflineStorage(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("cm_offline", Context.MODE_PRIVATE)
    private val root = File(appContext.filesDir, "offline_audio").apply { mkdirs() }

    fun uriFor(trackId: String): Uri? {
        val file = fileFor(trackId)
        return if (file.isFile && file.length() > 0L) Uri.fromFile(file) else null
    }

    fun isSaved(key: String): Boolean = readCollections().has(key)

    fun collections(kind: String? = null): List<OfflineCollection> =
        readCollections().let { all ->
            all.keys().asSequence().mapNotNull { key ->
                runCatching {
                    val item = all.getJSONObject(key)
                    val itemKind = item.getString("kind")
                    if (kind != null && itemKind != kind) null else {
                        val ids = item.getJSONArray("ids")
                        OfflineCollection(key, itemKind, item.optString("title", key),
                            (0 until ids.length()).map { ids.getString(it) })
                    }
                }.getOrNull()
            }.toList().sortedBy { it.title.lowercase() }
        }

    suspend fun download(key: String, kind: String, title: String, tracks: List<CloudTrack>, onProgress: (Int, Int) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            require(tracks.isNotEmpty()) { "Keine Titel zum Herunterladen vorhanden." }
            val client = OneDriveClient(appContext)
            tracks.distinctBy { it.id }.forEachIndexed { index, track ->
                val target = fileFor(track.id)
                if (!target.isFile || target.length() == 0L) {
                    val url = client.refreshStreamUrl(track.id)
                    client.downloadUrlToFile(url, target)
                }
                // Compose/UI callbacks must only be invoked from the main thread.
                withContext(Dispatchers.Main) {
                    onProgress(index + 1, tracks.distinctBy { it.id }.size)
                }
            }
            val all = readCollections()
            val ids = JSONArray()
            tracks.distinctBy { it.id }.forEach { ids.put(it.id) }
            all.put(key, JSONObject().put("kind", kind).put("title", title).put("ids", ids))
            prefs.edit().putString("collections", all.toString()).apply()
        }

    suspend fun remove(key: String) = withContext(Dispatchers.IO) {
        val all = readCollections()
        if (!all.has(key)) return@withContext
        all.remove(key)
        val stillUsed = mutableSetOf<String>()
        val keys = all.keys()
        while (keys.hasNext()) {
            val collection = all.getJSONObject(keys.next())
            val ids = collection.optJSONArray("ids") ?: continue
            for (i in 0 until ids.length()) stillUsed.add(fileFor(ids.getString(i)).nameWithoutExtension)
        }
        prefs.edit().putString("collections", all.toString()).apply()
        root.listFiles()?.forEach { file ->
            val id = file.nameWithoutExtension
            if (id !in stillUsed) file.delete()
        }
    }

    private fun readCollections(): JSONObject = try {
        JSONObject(prefs.getString("collections", "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    private fun fileFor(id: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(root, "$digest.audio")
    }
}
