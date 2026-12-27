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
            val bytes = "<html><meta charset='utf-8'><body style='font-family:sans-serif;padding:30px'><h2>$body</h2><p>Dieses Fenster kann geschlossen werden.</p></body></html>".toByteArray()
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
                "redirect_uri" to REDIRECT, "scope" to SCOPES
            ))
            saveToken(token)
            token.getString("access_token")
        } finally { server.close() }
    }

    suspend fun loadTracks(): List<CloudTrack> = withContext(Dispatchers.IO) {
        var access = prefs.getString("access_token", null) ?: throw IllegalStateException("Bitte zuerst OneDrive verbinden.")
        val expiry = prefs.getLong("expires_at", 0L)
        if (System.currentTimeMillis() > expiry - 60_000) {
            val refresh = prefs.getString("refresh_token", null) ?: throw IllegalStateException("Bitte OneDrive erneut verbinden.")
            val token = postForm(TOKEN_URL, mapOf(
                "client_id" to CLIENT_ID, "client_secret" to CLIENT_SECRET,
                "grant_type" to "refresh_token", "refresh_token" to refresh, "redirect_uri" to REDIRECT, "scope" to SCOPES
            ))
            saveToken(token)
            access = token.getString("access_token")
        }
        val tracks = mutableListOf<CloudTrack>()
        val pending = ArrayDeque<Pair<String, String>>()
        pending.add("https://graph.microsoft.com/v1.0/me/drive/root/children?%24top=200" to "")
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
                    if (id.isBlank() || !seen.add(id)) continue
                    if (item.has("folder")) {
                        pending.add("https://graph.microsoft.com/v1.0/me/drive/items/$id/children?%24top=200" to (if (folderPath.isBlank()) name else "$folderPath/$name"))
                    } else if (name.substringAfterLast('.', "").lowercase() in setOf("mp3","m4a","flac","ogg","wav","aac","opus","wma")) {
                        var stream = item.optString("@microsoft.graph.downloadUrl")
                        if (stream.isBlank()) {
                            val detail = graphGet("https://graph.microsoft.com/v1.0/me/drive/items/$id?%24select=id,name,%40microsoft.graph.downloadUrl", access)
                            stream = detail.optString("@microsoft.graph.downloadUrl")
                        }
                        if (stream.isNotBlank()) tracks.add(CloudTrack(id, if (folderPath.isBlank()) name else "$folderPath · $name", stream))
                    }
                }
                next = page.optString("@odata.nextLink").takeIf { it.isNotBlank() && it != "null" }
            }
        }
        tracks.sortedBy { it.name.lowercase() }
    }

    private fun saveToken(token: JSONObject) {
        val now = System.currentTimeMillis()
        val editor = prefs.edit().putString("access_token", token.getString("access_token"))
            .putLong("expires_at", now + token.optLong("expires_in", 3600) * 1000L)
        if (token.has("refresh_token")) editor.putString("refresh_token", token.getString("refresh_token"))
        editor.apply()
    }

    private fun graphGet(url: String, access: String): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.setRequestProperty("Authorization", "Bearer $access")
        conn.setRequestProperty("Accept", "application/json")
        conn.connectTimeout = 30_000; conn.readTimeout = 60_000
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream).bufferedReader().use { it.readText() }
        conn.disconnect()
        if (code !in 200..299) throw IllegalStateException("OneDrive-Fehler $code: ${JSONObject(text).optString("error_description", text).take(250)}")
        return JSONObject(text)
    }

    private fun postForm(url: String, fields: Map<String, String>): JSONObject {
        val conn = URL(url).openConnection() as HttpURLConnection
        var stage = "Verbindung vorbereiten"
        try {
            val body = fields.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
                .toByteArray(Charsets.UTF_8)
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.doInput = true
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 45_000
            conn.readTimeout = 90_000
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "rclone/v1.68.2 (CloudMusic Android)")
            conn.setFixedLengthStreamingMode(body.size)
            stage = "HTTPS-Verbindung aufbauen"
            conn.connect()
            stage = "Anmeldedaten an Microsoft senden"
            conn.outputStream.use { it.write(body); it.flush() }
            stage = "Antwort von Microsoft abwarten"
            val code = conn.responseCode
            stage = "Antwort von Microsoft lesen (HTTP $code)"
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                ?: throw IllegalStateException("Microsoft hat die Verbindung ohne HTTP-Antwort beendet (HTTP $code).")
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = try { JSONObject(text) } catch (_: Exception) {
                throw IllegalStateException("Microsoft hat eine ungültige Antwort gesendet (HTTP $code): ${text.take(250)}")
            }
            if (code !in 200..299) {
                throw IllegalStateException("Microsoft-Anmeldung $code: ${json.optString("error_description", text).take(300)}")
            }
            return json
        } catch (e: Exception) {
            if (e is IllegalStateException && ((e.message ?: "").startsWith("Microsoft") || (e.message ?: "").startsWith("Microsoft-Anmeldung"))) throw e
            val cause = e.cause?.let { " Ursache: ${it.javaClass.simpleName}: ${it.message}" }.orEmpty()
            throw IllegalStateException(
                "$stage fehlgeschlagen: ${e.javaClass.simpleName}: ${e.message ?: "keine Details"}$cause",
                e
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
}
