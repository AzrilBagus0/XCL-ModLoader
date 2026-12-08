package life.xchange.modloader.update

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

data class DetectedUpdate(
    val slot: String,
    val oldName: String,
    val newName: String,
    val oldVersion: String?,
    val newVersion: String?,
    val source: Uri,
    val modified: Long,
)

/** Looks in the watched folder for newer files of mods that are already in the saved setup. */
object UpdateScanner {
    private class Candidate(val file: DocumentFile, val name: String, val modified: Long)

    fun hasPersistedRead(context: Context, uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    fun scan(context: Context, treeUri: Uri, profile: SetupProfile): List<DetectedUpdate> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        if (!root.isDirectory || !root.canRead()) return emptyList()

        val found = ArrayList<Candidate>()
        fun collect(dir: DocumentFile, depth: Int) {
            for (f in dir.listFiles()) {
                val n = f.name ?: continue
                if (f.isFile) {
                    if (ModMatcher.isModFile(n)) found += Candidate(f, n, f.lastModified())
                } else if (f.isDirectory && depth < 1 && !n.equals("XCL_Backups", ignoreCase = true)) {
                    collect(f, depth + 1)
                }
            }
        }
        collect(root, 0)

        val saved = profile.mods.associateBy { it.slot }
        val best = ModMatcher.bestPerSlot(found, { it.name }, { it.modified })
        val out = ArrayList<DetectedUpdate>()
        for ((slot, c) in best) {
            val old = saved[slot] ?: continue
            if (!ModMatcher.isUpdate(c.name, c.modified, old.displayName, old.installedAt)) continue
            out += DetectedUpdate(
                slot = slot,
                oldName = old.displayName,
                newName = c.name,
                oldVersion = ModMatcher.version(old.displayName),
                newVersion = ModMatcher.version(c.name),
                source = c.file.uri,
                modified = c.modified,
            )
        }
        return out
    }
}
