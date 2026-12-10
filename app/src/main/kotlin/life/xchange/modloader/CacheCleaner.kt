package life.xchange.modloader

import android.content.Context
import java.io.File

/**
 * Frees phone storage after mods are installed.
 * Cached copies live under [Context.getCacheDir]/mods and are only needed during the job.
 */
object CacheCleaner {

    private const val MODS_DIR = "mods"
    private const val GAME_TMP = "game_src.tmp"

    fun modsDir(context: Context): File = File(context.cacheDir, MODS_DIR)

    /** Size of disposable cached data only; excludes the saved setup/library and rollback. */
    fun temporaryCacheSize(context: Context): Long {
        fun sizeOf(file: File): Long = if (!file.exists()) 0L else if (file.isFile) file.length()
            else file.listFiles()?.sumOf { sizeOf(it) } ?: 0L
        return sizeOf(modsDir(context)) + sizeOf(File(context.cacheDir, GAME_TMP))
    }

    /** Clear only disposable staging/cache files. Saved profile, mod library and rollback stay untouched. */
    fun clearTemporaryCache(context: Context, log: (String) -> Unit = {}): Long {
        var freed = 0L
        val root = modsDir(context)
        fun deleteTree(file: File) {
            if (!file.exists()) return
            if (file.isDirectory) file.listFiles()?.forEach { deleteTree(it) }
            val bytes = if (file.isFile) file.length() else 0L
            if (file.delete()) freed += bytes else log("Could not remove temporary cache item: ${file.name}")
        }
        deleteTree(root)
        freed += deleteGameTemp(context)
        log("Temporary cache cleared; freed ~${"%.1f".format(freed / (1024.0 * 1024.0))} MB. Saved setup, installed-mod registry, mod library and rollback were kept.")
        return freed
    }

    /**
     * Delete the specific mod cache files that were just installed.
     * Returns freed bytes (best-effort).
     */
    fun deleteInstalledMods(context: Context, modFiles: List<File>, log: (String) -> Unit): Long {
        var freed = 0L
        var deleted = 0
        var failed = 0
        for (f in modFiles) {
            try {
                if (!f.exists()) continue
                // Only touch files inside our own cache/mods folder (safety).
                val modsRoot = modsDir(context).canonicalFile
                val target = f.canonicalFile
                if (!target.path.startsWith(modsRoot.path + File.separator) && target != modsRoot) {
                    log("  Skip (not in cache/mods): ${f.name}")
                    continue
                }
                val size = target.length()
                if (target.delete()) {
                    freed += size
                    deleted++
                } else {
                    failed++
                    log("  Could not delete ${f.name}")
                }
            } catch (t: Throwable) {
                failed++
                log("  Delete failed for ${f.name}: ${t.message}")
            }
        }
        // Also drop the temporary game copy if openGame had to materialize one.
        freed += deleteGameTemp(context)
        // Remove empty parent dirs under cache/mods.
        pruneEmptyModsDir(context)
        val mb = freed / (1024.0 * 1024.0)
        log(
            "Cache cleanup: deleted $deleted installed mod file(s)" +
                (if (failed > 0) ", $failed failed" else "") +
                ", freed ~${"%.1f".format(mb)} MB.",
        )
        return freed
    }

    /** Delete leftover `game_src.tmp` from a previous run. */
    fun deleteGameTemp(context: Context): Long {
        val tmp = File(context.cacheDir, GAME_TMP)
        if (!tmp.exists()) return 0L
        val size = tmp.length()
        return if (tmp.delete()) size else 0L
    }

    /**
     * Remove orphan files under cache/mods that are no longer referenced by [keep].
     * Useful on app start to reclaim space from crashed / abandoned sessions.
     */
    fun purgeOrphans(context: Context, keep: Collection<File>, log: (String) -> Unit = {}): Long {
        val root = modsDir(context)
        if (!root.isDirectory) return 0L
        val keepPaths = keep.mapNotNull {
            try {
                it.canonicalPath
            } catch (_: Throwable) {
                null
            }
        }.toHashSet()
        var freed = 0L
        var n = 0
        root.listFiles()?.forEach { f ->
            if (!f.isFile) return@forEach
            val path = try {
                f.canonicalPath
            } catch (_: Throwable) {
                return@forEach
            }
            if (path in keepPaths) return@forEach
            val size = f.length()
            if (f.delete()) {
                freed += size
                n++
            }
        }
        pruneEmptyModsDir(context)
        if (n > 0) {
            log("Purged $n orphan cache file(s), freed ~${"%.1f".format(freed / (1024.0 * 1024.0))} MB.")
        }
        return freed
    }

    private fun pruneEmptyModsDir(context: Context) {
        val root = modsDir(context)
        if (root.isDirectory && root.list().isNullOrEmpty()) {
            root.delete()
        }
    }
}
