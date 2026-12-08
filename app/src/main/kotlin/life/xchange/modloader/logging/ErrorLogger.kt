package life.xchange.modloader.logging

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ErrorLogger(context: Context) {
    private val file = File(context.filesDir, "xcl-errors.log")
    @Synchronized fun record(stage: String, error: Throwable) {
        file.parentFile?.mkdirs()
        file.appendText("\n[${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}] $stage\n${android.util.Log.getStackTraceString(error)}\n")
    }
    fun read(): String = if (file.exists()) file.readText() else "No errors recorded."
}
