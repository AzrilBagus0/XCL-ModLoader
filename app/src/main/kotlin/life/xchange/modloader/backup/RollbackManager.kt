package life.xchange.modloader.backup

import android.content.ContentResolver
import androidx.documentfile.provider.DocumentFile

/** Restores a previously backed-up file to its original relative path. */
class RollbackManager(private val resolver: ContentResolver) {
    fun restore(backup: DocumentFile, gameRoot: DocumentFile, relativePath: String) {
        require(backup.isFile) { "Backup entry is not a file" }
        val parts = relativePath.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "." && it != ".." }
        require(parts.isNotEmpty()) { "Invalid restore path" }
        var dir = gameRoot
        for (part in parts.dropLast(1)) dir = dir.findFile(part)?.takeIf { it.isDirectory } ?: dir.createDirectory(part) ?: error("Cannot create folder $part")
        dir.findFile(parts.last())?.delete()
        val target = dir.createFile("application/octet-stream", parts.last()) ?: error("Cannot create restore target")
        resolver.openInputStream(backup.uri)?.use { input -> resolver.openOutputStream(target.uri, "w")?.use { input.copyTo(it, 64 * 1024) } ?: error("Cannot write restore target") } ?: error("Cannot read backup")
    }
}
