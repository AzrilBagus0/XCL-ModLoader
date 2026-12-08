package life.xchange.modloader.archive

import java.io.File
import java.io.OutputStream
import java.util.zip.ZipInputStream

/** Sequential ZIP processing for very large archives; entries are streamed in bounded chunks. */
object StreamingZipProcessor {
    data class EntryResult(val name: String, val bytes: Long)
    fun extract(source: File, outputFor: (String) -> OutputStream?, onProgress: (String, Long) -> Unit = { _, _ -> }): List<EntryResult> {
        val results = mutableListOf<EntryResult>()
        ZipInputStream(source.inputStream().buffered()).use { zip ->
            var entry = zip.nextEntry
            val buffer = ByteArray(64 * 1024)
            while (entry != null) {
                val name = entry.name.replace('\\', '/')
                val parts = name.split('/').filter { it.isNotEmpty() }
                require(!name.startsWith('/') && parts.none { it == ".." || it == "." }) { "Unsafe ZIP path: $name" }
                var count = 0L
                if (!entry.isDirectory) {
                    val out = outputFor(name)
                    if (out != null) out.use { target ->
                        while (true) { val n = zip.read(buffer); if (n < 0) break; target.write(buffer, 0, n); count += n; onProgress(name, count) }
                    } else while (true) { val n = zip.read(buffer); if (n < 0) break; count += n }
                    results += EntryResult(name, count)
                }
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
        return results
    }
}
