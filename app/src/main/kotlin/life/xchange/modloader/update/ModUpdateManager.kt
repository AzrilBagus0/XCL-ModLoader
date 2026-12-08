package life.xchange.modloader.update

import java.io.File

class ModUpdateManager(private val directory: File) {
    fun listStaged(): List<File> = directory.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
    fun stage(file: File): File {
        require(file.isFile && file.canRead()) { "Mod update is not readable" }
        directory.mkdirs()
        val out = File(directory, "${System.currentTimeMillis()}_${file.name.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
        file.inputStream().buffered().use { i -> out.outputStream().buffered().use { i.copyTo(it) } }
        return out
    }
}
