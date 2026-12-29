package ch.cloudmusic.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLEncoder
import java.net.URL
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.dnsoverhttps.DnsOverHttps
import java.util.concurrent.TimeUnit

data class CloudTrack(val id: String, val name: String, val streamUrl: String)

class OneDriveClient(private val context: Context) {
    companion object {
        private const val CLIENT_ID = "b15665d9-eda6-4092-8539-0eec376afd59"
        // Public shared rclone OAuth client; kept in sync with rclone's published OneDrive backend.
        private const val CLIENT_SECRET = "qtyfaBBYA403=unZUP40~_#"
        private const val REDIRECT = "http://localhost:53682/"
        private const val TOKEN_URL = "https://login.microsoftonline.com/common/oauth2/v2.0/token"
        private const val AUTH_URL = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize"
        private const val SCOPES = "Files.Read Files.ReadWrite Files.Read.All Files.ReadWrite.All Sites.Read.All offline_access"
    }

    private val prefs = context.getSharedPreferences("cm_onedrive", Context.MODE_PRIVATE)

    // Use DNS-over-HTTPS as a fallback because some Android/network DNS resolvers
    // fail to resolve Microsoft hosts even when the browser can reach them.
    internal fun playbackHttpClient(): OkHttpClient = httpClient

    private val httpClient: OkHttpClient by lazy {
        val bootstrapClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val dohDns = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url("https://cloudflare-dns.com/dns-query".toHttpUrl())
            .bootstrapDnsHosts(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("1.0.0.1"))
            .build()
        OkHttpClient.Builder()
            .dns(dohDns)
            .retryOnConnectionFailure(false)
            .connectTimeout(45, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    suspend fun signIn(): String = withContext(Dispatchers.IO) {
        val state = java.util.UUID.randomUUID().toString()
        val query = "client_id=${enc(CLIENT_ID)}&response_type=code&redirect_uri=${enc(REDIRECT)}&response_mode=query&scope=${enc(SCOPES)}&state=${enc(state)}&prompt=select_account"
        val authUri = Uri.parse("$AUTH_URL?$query")
        val server = ServerSocket(53682, 1, InetAddress.getByName("127.0.0.1"))
        server.soTimeout = 180_000
        try {
            withContext(Dispatchers.Main) {
                context.startActivity(Intent(Intent.ACTION_VIEW, authUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            val socket = server.accept()
            val request = socket.getInputStream().bufferedReader().readLine().orEmpty()
            val target = request.split(" ").getOrNull(1).orEmpty()
            val params = Uri.parse("http://localhost$target").queryParameterNames.associateWith { Uri.parse("http://localhost$target").getQueryParameter(it).orEmpty() }
            val code = params["code"].orEmpty()
            val returnedState = params["state"].orEmpty()
            val error = params["error_description"] ?: params["error"]
            val body = if (code.isNotBlank()) "CloudMusic: Anmeldung erhalten. Du kannst zu CloudMusic zurückkehren." else "Anmeldung fehlgeschlagen: ${error ?: "Kein Anmeldecode erhalten."}"
            val bytes = """<html><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><body style="font-family:sans-serif;padding:30px"><h2>$body</h2><p>CloudMusic wird geöffnet …</p><p><a href="intent://oauth#Intent;scheme=cloudmusic;package=ch.cloudmusic.app;end">Zurück zu CloudMusic</a></p><script>setTimeout(function(){ window.location.href="intent://oauth#Intent;scheme=cloudmusic;package=ch.cloudmusic.app;end"; },700);</script></body></html>""".toByteArray()
            socket.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes); flush()
            }
            socket.close()
            if (code.isBlank()) throw IllegalStateException(error ?: "Microsoft hat keinen Code zurückgegeben.")
            if (returnedState != state) throw IllegalStateException("Sicherheitsprüfung der Anmeldung fehlgeschlagen.")
            val token = postForm(TOKEN_URL, mapOf(
                "client_id" to CLIENT_ID, "client_secret" to CLIENT_SECRET,
                "grant_type" to "authorization_code", "code" to code,
                "redirect_uri" to REDIRECT
            ))
            saveToken(token)
            token.getString("access_token")
        } finally { server.close() }
    }

    data class CloudFolder(val id: String, val name: String)

    private val folderCachePrefs = context.getSharedPreferences("cm_folder_cache", Context.MODE_PRIVATE)
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val folderCacheTtlMs = 15 * 60 * 1000L

    private fun folderCacheKey(folderId: String?) = folderId ?: "root"

    private fun readCachedFolders(folderId: String?): List<CloudFolder>? {
        val key = folderCacheKey(folderId)
        val updated = folderCachePrefs.getLong("updated_$key", 0L)
        if (updated == 0L || System.currentTimeMillis() - updated > folderCacheTtlMs) return null
        return try {
            val array = org.json.JSONArray(folderCachePrefs.getString("folders_$key", "[]") ?: "[]")
            (0 until array.length()).map { i ->
                val item = array.getJSONObject(i)
                CloudFolder(item.getString("id"), item.getString("name"))
            }
        } catch (_: Exception) { null }
    }

    private fun saveCachedFolders(folderId: String?, folders: List<CloudFolder>) {
        val array = org.json.JSONArray()
        folders.forEach { array.put(org.json.JSONObject().put("id", it.id).put("name", it.name)) }
        folderCachePrefs.edit()
            .putString("folders_${folderCacheKey(folderId)}", array.toString())
            .putLong("updated_${folderCacheKey(folderId)}", System.currentTimeMillis())
            .apply()
    }

    suspend fun listFolders(folderId: String? = null, forceRefresh: Boolean = false, prefetchChildren: Boolean = true): List<CloudFolder> = withContext(Dispatchers.IO) {
        if (!forceRefresh) readCachedFolders(folderId)?.let { return@withContext it }
        val access = validAccessToken()
        val url = if (folderId == null) "https://graph.microsoft.com/v1.0/me/drive/root/children?%24top=200"
                  else "https://graph.microsoft.com/v1.0/me/drive/items/$folderId/children?%24top=200"
        val result = mutableListOf<CloudFolder>()
        var next: String? = url
        while (next != null) {
            val page = graphGet(next, access)
            val values = page.optJSONArray("value")
            if (values != null) for (i in 0 until values.length()) {
                val item = values.getJSONObject(i)
                if (item.has("folder")) result.add(CloudFolder(item.optString("id"), item.optString("name")))
            }
            next = page.optString("@odata.nextLink").takeIf { it.isNotBlank() && it != "null" }
        }
        result.sortedBy { it.name.lowercase() }.also {
            saveCachedFolders(folderId, it)
            if (prefetchChildren) prefetchFolderChildren(it)
        }
    }

    // Warm the next level in the background so opening a subfolder can use local metadata.
    fun prefetchFolderChildren(folders: List<CloudFolder>) {
        folders.take(16).forEach { folder ->
            prefetchScope.launch { runCatching { listFolders(folder.id, prefetchChildren = false) } }
        }
    }

    suspend fun loadTracks(folderId: String, folderName: String, onProgress: (Int) -> Unit = {}): List<CloudTrack> = withContext(Dispatchers.IO) {
        val access = validAccessToken()
        val tracks = mutableListOf<CloudTrack>()
        val pending = ArrayDeque<Pair<String, String>>()
        pending.add("https://graph.microsoft.com/v1.0/me/drive/items/$folderId/children?%24top=200" to folderName)
        val seen = mutableSetOf<String>()
        while (pending.isNotEmpty()) {
            val (firstUrl, folderPath) = pending.removeFirst()
            var next: String? = firstUrl
            while (next != null) {
                val page = graphGet(next, access)
                val values = page.optJSONArray("value")
                if (values != null) for (i in 0 until values.length()) {
                    val item = values.getJSONObject(i)
                    val id = item.optString("id")
                    val name = item.optString("name")
                    onProgress(tracks.size)
                    if (id.isBlank() || !seen.add(id)) continue
                    if (item.has("folder")) {
                        pending.add("https://graph.microsoft.com/v1.0/me/drive/items/$id/children?%24top=200" to "$folderPath/$name")
                    } else if (name.substringAfterLast('.', "").lowercase() in setOf("mp3","m4a","flac","ogg","wav","aac","opus","wma")) {
                        val stream = item.optString("@microsoft.graph.downloadUrl")
                        if (stream.isNotBlank()) tracks.add(CloudTrack(id, "$folderPath · $name", stream))
                        onProgress(tracks.size)
                    }
                }
                next = page.optString("@odata.nextLink").takeIf { it.isNotBlank() && it != "null" }
            }
        }
        tracks.sortedBy { it.name.lowercase() }
    }


    suspend fun refreshStreamUrl(itemId: String): String = withContext(Dispatchers.IO) {
        require(itemId.isNotBlank()) { "OneDrive-Datei-ID fehlt." }
        val access = validAccessToken()
        val item = graphGet("https://graph.microsoft.com/v1.0/me/drive/items/$itemId", access)
        item.optString("@microsoft.graph.downloadUrl").takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("OneDrive hat keine neue Wiedergabeadresse geliefert.")
    }


    // Download through the authenticated Graph /content endpoint. Microsoft redirects
    // this request to a short-lived download URL; OkHttp follows that redirect.
    suspend fun downloadItemToFile(itemId: String, target: java.io.File) = withContext(Dispatchers.IO) {
        require(itemId.isNotBlank()) { "OneDrive-Datei-ID fehlt." }
        val access = validAccessToken()
        target.parentFile?.mkdirs()
        val temp = java.io.File(target.parentFile, target.name + ".part")
        val request = Request.Builder()
            .url("https://graph.microsoft.com/v1.0/me/drive/items/$itemId/content")
            .header("Authorization", "Bearer $access")
            .header("Accept", "*/*")
            .get()
            .build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val detail = response.body?.string().orEmpty().take(250)
                    throw IllegalStateException("OneDrive-Download fehlgeschlagen (HTTP ${response.code}) ${detail}")
                }
                val body = response.body ?: throw IllegalStateException("OneDrive lieferte keine Audiodaten.")
                body.byteStream().use { input ->
                    temp.outputStream().buffered().use { output -> input.copyTo(output) }
                }
            }
            if (!temp.isFile || temp.length() == 0L) throw IllegalStateException("Die heruntergeladene Audiodatei ist leer.")
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) throw IllegalStateException("Offline-Datei konnte nicht gespeichert werden.")
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    suspend fun downloadUrlToFile(downloadUrl: String, target: java.io.File) = withContext(Dispatchers.IO) {
        target.parentFile?.mkdirs()
        val temp = java.io.File(target.parentFile, target.name + ".part")
        val request = Request.Builder().url(downloadUrl).get().build()
        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException("Download fehlgeschlagen (HTTP ${response.code}).")
                val body = response.body ?: throw IllegalStateException("OneDrive lieferte keine Audiodaten.")
                body.byteStream().use { input ->
                    temp.outputStream().buffered().use { output -> input.copyTo(output) }
                }
            }
            if (!temp.isFile || temp.length() == 0L) throw IllegalStateException("Die heruntergeladene Audiodatei ist leer.")
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) throw IllegalStateException("Offline-Datei konnte nicht gespeichert werden.")
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
    }

    private suspend fun validAccessToken(forceRefresh: Boolean = false): String {
        var access = prefs.getString("access_token", null) ?: throw IllegalStateException("Bitte zuerst OneDrive verbinden.")
        if (forceRefresh || System.currentTimeMillis() > prefs.getLong("expires_at", 0L) - 60_000) {
            val refresh = prefs.getString("refresh_token", null) ?: throw IllegalStateException("Bitte OneDrive erneut verbinden.")
            val token = postForm(TOKEN_URL, mapOf(
                "client_id" to CLIENT_ID, "client_secret" to CLIENT_SECRET,
                "grant_type" to "refresh_token", "refresh_token" to refresh, "redirect_uri" to REDIRECT, "scope" to SCOPES
            ))
            saveToken(token)
            access = token.getString("access_token")
        }
        return access
    }

    private fun saveToken(token: JSONObject) {
        val now = System.currentTimeMillis()
        val editor = prefs.edit().putString("access_token", token.getString("access_token"))
            .putLong("expires_at", now + token.optLong("expires_in", 3600) * 1000L)
        if (token.has("refresh_token")) editor.putString("refresh_token", token.getString("refresh_token"))
        editor.apply()
    }

    private suspend fun graphGet(url: String, access: String): JSONObject {
        fun execute(token: String): Pair<Int, String> {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .build()
            httpClient.newCall(request).execute().use { response ->
                return response.code to response.body?.string().orEmpty()
            }
        }

        var (status, text) = execute(access)
        // A cached token can be rejected by Microsoft before its locally stored
        // expiry time. Refresh once on 401, then retry the exact Graph request.
        if (status == 401) {
            val refreshed = validAccessToken(forceRefresh = true)
            val retry = execute(refreshed)
            status = retry.first
            text = retry.second
        }
        if (status !in 200..299) {
            throw IllegalStateException("OneDrive-Fehler $status: ${runCatching { JSONObject(text).optString("error_description", text) }.getOrDefault(text).take(250)}")
        }
        return JSONObject(text)
    }

    private fun postForm(url: String, fields: Map<String, String>): JSONObject {
        val body = fields.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
            .toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType())
        val request = Request.Builder()
            .url(url)
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", "CloudMusic-Android/0.3")
            .build()
        try {
            httpClient.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val json = try { JSONObject(text) } catch (_: Exception) {
                    throw IllegalStateException("Microsoft hat eine ungültige Antwort gesendet (HTTP ${response.code}): ${text.take(250)}")
                }
                if (!response.isSuccessful) {
                    throw IllegalStateException("Microsoft-Anmeldung ${response.code}: ${json.optString("error_description", text).take(300)}")
                }
                return json
            }
        } catch (e: Exception) {
            if (e is IllegalStateException && (e.message ?: "").startsWith("Microsoft")) throw e
            throw IllegalStateException(
                "Microsoft-Verbindung mit sicherem DNS fehlgeschlagen: ${e.javaClass.simpleName}: ${e.message ?: "keine Details"}",
                e
            )
        }
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
}
