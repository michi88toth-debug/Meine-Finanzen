package ch.cloudmusic.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    suspend fun listFolders(folderId: String? = null): List<CloudFolder> = withContext(Dispatchers.IO) {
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
        result.sortedBy { it.name.lowercase() }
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


    suspend fun updateMp3Metadata(track: CloudTrack, artist: String, albumArtist: String) = withContext(Dispatchers.IO) {
        val response = httpClient.newCall(Request.Builder().url(track.streamUrl).get().build()).execute()
        val bytes = response.use {
            if (!it.isSuccessful) throw IllegalStateException("MP3-Download fehlgeschlagen (HTTP ${it.code}).")
            it.body?.bytes() ?: throw IllegalStateException("MP3-Datei ist leer.")
        }
        val source = java.io.File(context.cacheDir, "edit_${track.id}.mp3")
        val target = java.io.File(context.cacheDir, "edited_${track.id}.mp3")
        try {
            source.writeBytes(bytes)
            val mp3 = com.mpatric.mp3agic.Mp3File(source.absolutePath)
            val tag = mp3.id3v2Tag ?: com.mpatric.mp3agic.ID3v24Tag().also { mp3.id3v2Tag = it }
            tag.artist = artist
            tag.albumArtist = albumArtist
            mp3.save(target.absolutePath)
            val access = validAccessToken()
            val request = Request.Builder()
                .url("https://graph.microsoft.com/v1.0/me/drive/items/${track.id}/content")
                .put(target.readBytes().toRequestBody("audio/mpeg".toMediaType()))
                .header("Authorization", "Bearer $access")
                .build()
            httpClient.newCall(request).execute().use {
                if (!it.isSuccessful) throw IllegalStateException("Speichern auf OneDrive fehlgeschlagen (HTTP ${it.code}).")
            }
        } finally {
            source.delete()
            target.delete()
        }
    }

    private suspend fun validAccessToken(): String {
        var access = prefs.getString("access_token", null) ?: throw IllegalStateException("Bitte zuerst OneDrive verbinden.")
        if (System.currentTimeMillis() > prefs.getLong("expires_at", 0L) - 60_000) {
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

    private fun graphGet(url: String, access: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $access")
            .header("Accept", "application/json")
            .build()
        httpClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("OneDrive-Fehler ${response.code}: ${runCatching { JSONObject(text).optString("error_description", text) }.getOrDefault(text).take(250)}")
            }
            return JSONObject(text)
        }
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
