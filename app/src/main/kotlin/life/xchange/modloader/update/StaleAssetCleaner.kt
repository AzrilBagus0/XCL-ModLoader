package life.xchange.modloader.update

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import life.xchange.modloader.assets.AssetPreserver
import life.xchange.modloader.backup.RollbackManager

/**
 * After a rebuild, handles files an older mod version installed that the new set no longer ships:
 * No phone/game-folder backups are created. Files created by a mod are removed when stale.
 * Files that replaced original game files are kept because their originals were not backed up.
 */
object StaleAssetCleaner {
    private const val BACKUPS = "XCL_Backups"

    fun clean(
        context: Context,
        treeUri: Uri,
        previous: AssetManifest,
        current: AssetManifest,
        snapshotName: String,
        log: (String) -> Unit,
    ): Int {
        val stale = AssetManifest.stale(previous, current)
        if (stale.isEmpty()) {
            log("Stale assets: none.")
            return 0
        }
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return 0
        val rollback = RollbackManager(context.contentResolver)
        var removed = 0
        var restored = 0
        var kept = 0
        log("Stale assets from replaced/removed mod versions: ${stale.size}")
        for ((path, origin) in stale) {
            val safe = AssetPreserver.safeRelativePath(path)
            if (safe == null || safe.startsWith("$BACKUPS/", ignoreCase = true)) {
                kept++
                continue
            }
            try {
                if (origin == "NO_BACKUP_ORIGINAL_OVERWRITTEN") {
                    kept++
                    log("  KEEP $safe (original game file was overwritten; no backup exists, so XCL cannot restore it)")
                } else if (origin.isNotEmpty()) {
                    // Compatibility: restore from a backup created by an older XCL version, if present.
                    val original = resolve(root, "$BACKUPS/$origin/$safe")
                    if (original != null && original.isFile) {
                        rollback.restore(original, root, safe)
                        restored++
                    } else {
                        kept++
                        log("  KEEP $safe (legacy original backup '$origin' not found)")
                    }
                } else {
                    val file = resolve(root, safe)
                    if (file == null || !file.isFile) continue
                    if (file.delete()) removed++ else {
                        kept++
                        log("  Could not delete $safe")
                    }
                }
            } catch (t: Throwable) {
                kept++
                log("  FAILED stale '$path': ${t::class.simpleName}: ${t.message}")
            }
        }
        log("Stale cleanup: $removed removed, $restored original(s) restored, $kept kept.")
        return removed + restored
    }


    /**
     * One-time migration cleanup: remove legacy XCL_Backups directories only
     * inside the previously selected game folder. Never scans arbitrary phone storage.
     * Returns number of deleted backup directories; logs each result.
     */
    fun deleteLegacyBackupFolders(context: Context, treeUri: Uri, log: (String) -> Unit): Int {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: run { log("LEGACY BACKUP CLEANUP: cannot access selected game folder; nothing deleted."); return 0 }
        var deleted = 0
        var failed = 0

        fun walk(dir: DocumentFile) {
            val children = try { dir.listFiles().toList() } catch (t: Throwable) {
                failed++
                log("CLEANUP FAILED listing ${dir.name ?: dir.uri}: ${t.message}")
                return
            }
            for (child in children) {
                if (child.isDirectory && child.name.equals(BACKUPS, ignoreCase = true)) {
                    val label = child.uri.toString()
                    val ok = try { deleteTree(child) } catch (_: Throwable) { false }
                    if (ok) {
                        deleted++
                        log("DELETED legacy backup folder: $label")
                    } else {
                        failed++
                        log("FAILED deleting legacy backup folder: $label")
                    }
                } else if (child.isDirectory) {
                    walk(child)
                }
            }
        }

        walk(root)
        log("LEGACY BACKUP CLEANUP COMPLETE: $deleted folder(s) deleted, $failed failure(s). Scope: selected game folder only.")
        return deleted
    }

    private fun deleteTree(dir: DocumentFile): Boolean {
        var success = true
        val children = dir.listFiles()
        for (child in children) {
            if (child.isDirectory) {
                if (!deleteTree(child)) success = false
            } else if (!child.delete()) {
                success = false
            }
        }
        return dir.delete() && success
    }

    private fun resolve(root: DocumentFile, relative: String): DocumentFile? {
        var cur: DocumentFile = root
        for (part in relative.split('/')) cur = cur.findFile(part) ?: return null
        return cur
    }
}
