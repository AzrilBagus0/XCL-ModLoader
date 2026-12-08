package life.xchange.modloader.backup

import android.content.ContentResolver
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File

/** SAF-based backup helpers. All copies are streamed; no whole-file buffering. */
class BackupManager(private val resolver: ContentResolver) {
    fun backupFile(source: DocumentFile, backupRoot: DocumentFile, relativePath: String): DocumentFile {
        require(source.isFile) { "Backup source is not a file" }
        val parts = relativePath.replace('\\', '/').split('/').filter { it.isNotBlank() && it != "." && it != ".." }
        require(parts.isNotEmpty()) { "Invalid backup path" }
        var dir = backupRoot
        for (part in parts.dropLast(1)) dir = dir.findFile(part)?.takeIf { it.isDirectory } ?: dir.createDirectory(part) ?: error("Cannot create backup folder $part")
        val dest = dir.createFile("application/octet-stream", parts.last()) ?: error("Cannot create backup file")
        resolver.openInputStream(source.uri)?.use { input -> resolver.openOutputStream(dest.uri, "w")?.use { output -> input.copyTo(output, 64 * 1024) } ?: error("Cannot open backup output") } ?: error("Cannot read original file")
        return dest
    }
}
