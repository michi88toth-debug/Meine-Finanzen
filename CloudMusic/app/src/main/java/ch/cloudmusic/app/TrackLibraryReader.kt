package ch.cloudmusic.app

import android.content.Context
import android.util.JsonReader
import java.io.File
import java.io.InputStreamReader

/**
 * Reads the persisted OneDrive library as a JSON stream.
 * Unlike readText()+JSONArray this does not allocate a second copy of the
 * entire (potentially very large) library as one UTF-16 String.
 */
internal fun readTrackLibrary(context: Context, fileName: String): List<CloudTrack> {
    val file: File = context.getFileStreamPath(fileName)
    if (!file.isFile) return emptyList()

    val result = ArrayList<CloudTrack>()
    file.inputStream().buffered().use { input ->
        JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
            reader.isLenient = false
            reader.beginArray()
            while (reader.hasNext()) {
                var id = ""
                var name = ""
                var url = ""
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "id" -> id = reader.nextString()
                        "name" -> name = reader.nextString()
                        "url" -> url = reader.nextString()
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                if (id.isNotBlank() && name.isNotBlank() && url.isNotBlank()) {
                    result.add(CloudTrack(id, name, url))
                }
            }
            reader.endArray()
        }
    }
    return result
}
