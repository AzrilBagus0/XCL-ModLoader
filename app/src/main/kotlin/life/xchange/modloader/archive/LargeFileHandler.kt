package life.xchange.modloader.archive

import java.io.File

object LargeFileHandler {
    const val DEFAULT_BUFFER_BYTES = 64 * 1024
    const val MAX_SUPPORTED_ARCHIVE_BYTES = 16L * 1024 * 1024 * 1024
    fun validate(file: File) {
        require(file.isFile && file.canRead()) { "Archive is not readable: ${file.name}" }
        require(file.length() <= MAX_SUPPORTED_ARCHIVE_BYTES) { "Archive exceeds configured 16 GiB safety limit" }
    }
}
