package life.xchange.modloader.update

import java.io.File

/** Local, user-controlled update staging; never downloads or installs untrusted updates silently. */
class GameUpdateManager(private val stagingDir: File) {
    fun stage(source: File, label: String = source.name): File {
        require(source.isFile && source.canRead()) { "Update source is not readable: $label" }
        stagingDir.mkdirs()
        val target = File(stagingDir, "${System.currentTimeMillis()}_${label.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        source.inputStream().buffered().use { input -> target.outputStream().buffered().use { output -> input.copyTo(output, 64 * 1024) } }
        return target
    }
}
