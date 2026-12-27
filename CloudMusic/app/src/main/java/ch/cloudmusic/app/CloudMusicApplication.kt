package ch.cloudmusic.app

import android.app.Application
import java.io.File
import java.io.FileOutputStream

class CloudMusicApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val log = File(filesDir, "cloudmusic_crashlog.txt")
                FileOutputStream(log, false).bufferedWriter().use { writer ->
                    writer.write("CloudMusic Absturzdiagnose")
                    writer.newLine()
                    writer.write("Zeit: " + java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date()))
                    writer.newLine()
                    writer.write("Thread: " + thread.name)
                    writer.newLine()
                    error.printStackTrace(java.io.PrintWriter(writer))
                    var cause = error.cause
                    var depth = 0
                    while (cause != null && depth < 8) {
                        writer.newLine()
                        writer.write("Verursacht durch:")
                        writer.newLine()
                        cause.printStackTrace(java.io.PrintWriter(writer))
                        cause = cause.cause
                        depth++
                    }
                }
            } catch (_: Throwable) { }
            previous?.uncaughtException(thread, error)
        }
    }
}
