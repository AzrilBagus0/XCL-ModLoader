package life.xchange.modloader

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import life.xchange.modloader.archive.LargeFileHandler
import life.xchange.modloader.assets.AssetPreserver
import life.xchange.modloader.update.AssetTracker
import life.xchange.modloader.update.ModMatcher
import life.xchange.modloader.update.UpdateSettings
import life.xchange.modloader.update.VersionDetector
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/**
 * Shared patch + asset-install logic used by [PatchService].
 * Reports determinate progress via [onProgress] when totals are known.
 */
object PatchWorker {

    private val blockedExt = setOf(
        "exe", "msi", "bat", "com", "cmd", "pif", "scr", "ps1", "reg",
        "deb", "rpm", "sh", "dmg", "app",
    )
    // Mod script files: these are merged INTO the patched HTML, so they are never copied as assets.
    // They are reported as MERGED, not SKIPPED, because nothing is lost.
    private val mergedExt = setOf("twee", "js", "meta")
    private val skipExt = setOf("zip", "xcl")

    fun displayName(context: Context, uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    fun openGame(context: Context, uri: Uri): GameSource {
        val maxSize = 5L * 1024 * 1024 * 1024
        try {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            if (pfd != null) {
                try {
                    val ch = FileInputStream(pfd.fileDescriptor).channel
                    ch.read(ByteBuffer.allocate(1), 0L)
                    if (ch.size() > maxSize) {
                        try { pfd.close() } catch (_: Throwable) {}
                        error("Game file is larger than 5 GB")
                    }
                    if (ch.size() > 0) {
                        return GameSource(ch) {
                            try { ch.close() } catch (_: Throwable) {}
                            try { pfd.close() } catch (_: Throwable) {}
                        }
                    }
                } catch (e: IllegalStateException) {
                    throw e
                } catch (_: Throwable) {
                    try { pfd.close() } catch (_: Throwable) {}
                }
            }
        } catch (e: IllegalStateException) {
            throw e
        } catch (_: Throwable) {
        }
        val tmp = File(context.cacheDir, "game_src.tmp")
        val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open game file")
        input.use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
        if (tmp.length() > maxSize) {
            tmp.delete()
            error("Game file is larger than 5 GB")
        }
        val raf = RandomAccessFile(tmp, "r")
        return GameSource(raf.channel) {
            try { raf.close() } catch (_: Throwable) {}
            tmp.delete()
        }
    }

    private fun isInstallableAsset(raw: String): Boolean {
        val safePath = AssetPreserver.safeRelativePath(raw.replace('\\', '/')) ?: return false
        if (safePath.startsWith("XCL_Backups/", ignoreCase = true) || safePath == "XCL_Backups") return false
        val suffix = safePath.substringAfterLast('.').lowercase()
        if (suffix in skipExt || suffix in blockedExt || suffix in mergedExt) return false
        return true
    }

    /** Count installable (non-script) entries across all zip/xcl mods. */
    fun countInstallableAssets(mods: List<ModInput>): Int {
        var total = 0
        for (mod in mods) {
            val ext = mod.fileName.substringAfterLast('.', "").lowercase()
            if (ext != "zip" && ext != "xcl") continue
            try {
                ZipFile(mod.file).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        if (isInstallableAsset(entry.name)) total++
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return total
    }

    private class Child(val name: String, val docId: String, val isDir: Boolean, val size: Long)

    /** Operations the installer needs from the game folder. Ids are opaque strings (document id or file path). */
    private interface FolderIndex {
        fun dirIdFor(parts: List<String>): String
        fun children(dirId: String): MutableMap<String, Child>
        /** Creates an empty file called [name] in the folder and returns its id. */
        fun createFile(dirId: String, name: String): String
        fun openOut(fileId: String): OutputStream
        fun deleteFile(fileId: String)
        /** Renames the file and returns its id afterwards (it can change). */
        fun renameFile(fileId: String, newName: String): String
    }

    /**
     * Storage Access Framework access. Each folder is listed once (one query) and files are created, renamed and
     * deleted by document id, instead of searching the folder again for every single file.
     */
    private class SafIndex(
        private val context: Context,
        private val treeUri: Uri,
    ) : FolderIndex {
        private val resolver = context.contentResolver
        private val rootId: String = DocumentsContract.getTreeDocumentId(treeUri)
        private val listings = HashMap<String, MutableMap<String, Child>>()
        private val pathIds = HashMap<String, String>()

        private fun docUri(docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)

        override fun children(dirId: String): MutableMap<String, Child> = listings.getOrPut(dirId) {
            val map = HashMap<String, Child>()
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            resolver.query(uri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                    val size = if (c.isNull(3)) -1L else c.getLong(3)
                    map[name] = Child(name, id, isDir, size)
                }
            }
            map
        }

        override fun dirIdFor(parts: List<String>): String {
            if (parts.isEmpty()) return rootId
            var id = rootId
            val sb = StringBuilder()
            for (part in parts) {
                if (sb.isNotEmpty()) sb.append('/')
                sb.append(part)
                val key = sb.toString()
                val cached = pathIds[key]
                if (cached != null) {
                    id = cached
                    continue
                }
                val kids = children(id)
                val ex = kids[part]
                val next: String = when {
                    ex != null && ex.isDir -> ex.docId
                    ex != null -> error("A file named '$part' is in the way of a needed folder")
                    else -> {
                        val u = DocumentsContract.createDocument(
                            resolver, docUri(id), DocumentsContract.Document.MIME_TYPE_DIR, part,
                        ) ?: error("Cannot create directory '$part'")
                        val newId = DocumentsContract.getDocumentId(u)
                        kids[part] = Child(part, newId, true, -1L)
                        listings[newId] = HashMap()
                        newId
                    }
                }
                pathIds[key] = next
                id = next
            }
            return id
        }

        override fun createFile(dirId: String, name: String): String {
            val u = DocumentsContract.createDocument(resolver, docUri(dirId), "application/octet-stream", name)
                ?: error("Cannot create destination file '$name'")
            return DocumentsContract.getDocumentId(u)
        }

        override fun openOut(fileId: String): OutputStream =
            resolver.openOutputStream(docUri(fileId), "w") ?: error("Cannot open destination stream")

        override fun deleteFile(fileId: String) {
            DocumentsContract.deleteDocument(resolver, docUri(fileId))
        }

        override fun renameFile(fileId: String, newName: String): String {
            val u = DocumentsContract.renameDocument(resolver, docUri(fileId), newName)
                ?: error("Could not rename temporary file to '$newName'")
            return DocumentsContract.getDocumentId(u)
        }

    }

    /**
     * Direct file access (needs the "All files access" permission). Plain java.io on the real folder, which avoids
     * the per-call overhead of the Storage Access Framework and is much faster.
     */
    private class FileIndex(private val base: File) : FolderIndex {
        private val listings = HashMap<String, MutableMap<String, Child>>()
        private val pathIds = HashMap<String, String>()

        override fun children(dirId: String): MutableMap<String, Child> = listings.getOrPut(dirId) {
            val map = HashMap<String, Child>()
            File(dirId).listFiles()?.forEach { f ->
                map[f.name] = Child(f.name, f.path, f.isDirectory, if (f.isFile) f.length() else -1L)
            }
            map
        }

        override fun dirIdFor(parts: List<String>): String {
            if (parts.isEmpty()) return base.path
            val key = parts.joinToString("/")
            val cached = pathIds[key]
            if (cached != null) return cached
            val dir = File(base, key)
            if (dir.isFile) error("A file named '${dir.name}' is in the way of a needed folder")
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) error("Cannot create directory '$key'")
            pathIds[key] = dir.path
            return dir.path
        }

        override fun createFile(dirId: String, name: String): String {
            val f = File(dirId, name)
            if (!f.createNewFile()) error("Cannot create destination file '$name' (already exists)")
            return f.path
        }

        override fun openOut(fileId: String): OutputStream = FileOutputStream(File(fileId))

        override fun deleteFile(fileId: String) {
            val f = File(fileId)
            if (!f.delete() && f.exists()) error("Cannot delete '${f.name}'")
        }

        override fun renameFile(fileId: String, newName: String): String {
            val f = File(fileId)
            val t = File(f.parentFile, newName)
            if (!f.renameTo(t)) error("Could not rename temporary file to '$newName'")
            return t.path
        }

    }

    /** Real folder behind a picked game folder, e.g. primary:Games/X -> /storage/emulated/0/Games/X. */
    private fun resolveTreeDir(treeUri: Uri): File? {
        return try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val colon = docId.indexOf(':')
            if (colon < 0) {
                null
            } else {
                val vol = docId.substring(0, colon)
                val rel = docId.substring(colon + 1)
                val root: File = when {
                    vol.equals("primary", ignoreCase = true) -> Environment.getExternalStorageDirectory()
                    vol == "raw" -> File("/")
                    else -> File("/storage/$vol")
                }
                val dir = if (vol == "raw") File(rel) else if (rel.isEmpty()) root else File(root, rel)
                if (dir.isDirectory) dir else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT >= 30 && try {
            Environment.isExternalStorageManager()
        } catch (_: Throwable) {
            false
        }

    /** Returns the real folder when direct access is possible and really writable, else null. */
    private fun directDirOrNull(treeUri: Uri, log: (String) -> Unit): File? {
        if (!hasAllFilesAccess()) return null
        val dir = resolveTreeDir(treeUri)
        if (dir == null) {
            log("Direct file mode: could not find the real folder for this game folder; using the standard method.")
            return null
        }
        return try {
            val probe = File(dir, ".xcl_write_test_" + System.nanoTime())
            if (!probe.createNewFile()) error("probe not created")
            probe.delete()
            dir
        } catch (t: Throwable) {
            log("Direct file mode: ${dir.path} is not writable directly (${reasonOf(t)}); using the standard method.")
            null
        }
    }

    private class ModResult {
        var unchanged = 0
        var copied = 0
        var recovered = 0
        var skipped = 0
        var merged = 0
        val failed = LinkedHashMap<String, String>()
        val copiedFiles = LinkedHashSet<String>()
        val unchangedFiles = LinkedHashSet<String>()
        val skippedFiles = LinkedHashMap<String, String>()
        val mergedFiles = LinkedHashSet<String>()
    }

    private fun reasonOf(t: Throwable): String = "${t::class.simpleName}: ${t.message}"

    fun querySize(context: Context, uri: Uri): Long =
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
            } ?: -1L
        } catch (_: Throwable) {
            -1L
        }

    /** Copies a picked file into the private cache and verifies the copy is complete. */
    fun stageToCache(context: Context, uri: Uri, name: String): File {
        val dir = File(context.cacheDir, "mods").apply { mkdirs() }
        val expected = querySize(context, uri)
        val mb = 1024L * 1024L
        if (expected > 0 && dir.usableSpace < expected + 64L * mb) {
            error("Not enough free storage to add $name (needs ${expected / mb} MB, free ${dir.usableSpace / mb} MB).")
        }
        val dest = File(dir, System.nanoTime().toString() + "_" + name.replace('/', '_'))
        var ok = false
        try {
            val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open $name")
            input.use { i -> dest.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            if (expected > 0 && dest.length() != expected) {
                error("Copy incomplete for $name: got ${dest.length()} of $expected bytes. Free some storage and add it again.")
            }
            ok = true
        } finally {
            if (!ok) dest.delete()
        }
        return dest
    }

    /**
     * Installs every asset of each zip/xcl mod into the game folder.
     * - Each file is written to a temporary name first; the old file is only replaced after the new one
     *   was written completely, so a failed entry never leaves an empty/partial file or deletes the original.
     * - If the archive's index (central directory) is wrong or unreadable, failed entries are retried with a
     *   sequential scan that ignores the index.
     * - A per-mod summary lists how many files failed and why.
     */
    fun copyModAssets(
        context: Context,
        mods: List<ModInput>,
        treeUri: Uri,
        log: (String) -> Unit,
        tracker: AssetTracker? = null,
        snapshotName: String? = null,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ) {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: error("Cannot access selected game folder")
        if (!root.isDirectory || !root.canWrite()) error("Selected game folder is not writable")

        log("Counting assets…")
        val totalAssets = countInstallableAssets(mods)
        log("Assets to install: $totalAssets")
        onProgress(0, totalAssets.coerceAtLeast(1))
        val denom = totalAssets.coerceAtLeast(1)

        var copied = 0
        var unchanged = 0
        var processed = 0
        var skipped = 0
        var merged = 0
        var failed = 0
        var copiedBytes = 0L
        val bufs = ThreadLocal.withInitial { ByteArray(512 * 1024) }
        // No persistent backup folders are created in the user's game directory or phone storage.
        // The timestamp is only an identifier for this install run and manifest bookkeeping.
        val stamp = snapshotName ?: SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        log("Phone/game-folder backups are DISABLED. Existing files will be replaced without making backup copies.")

        fun prepare(raw: String, res: ModResult, countSkips: Boolean): String? {
            val safePath = AssetPreserver.safeRelativePath(raw)
            if (safePath == null || safePath.startsWith("XCL_Backups/", ignoreCase = true) || safePath == "XCL_Backups") {
                if (countSkips) {
                    res.skipped++
                    skipped++
                    res.skippedFiles.putIfAbsent(raw, "Unsafe path or protected XCL_Backups destination")
                    log("  SKIP unsafe archive path: $raw")
                }
                return null
            }
            val suffix = safePath.substringAfterLast('/').substringAfterLast('.', "").lowercase()
            if (suffix in mergedExt) {
                if (countSkips) {
                    res.merged++
                    merged++
                    res.mergedFiles.add(raw)
                }
                return null
            }
            if (suffix in skipExt || suffix in blockedExt) {
                if (countSkips) {
                    res.skipped++
                    skipped++
                    res.skippedFiles.putIfAbsent(raw, "Excluded file type: .$suffix")
                }
                return null
            }
            return safePath
        }

        fun keepTracked(slotKey: String, safePath: String) {
            val tr = tracker ?: return
            val o = tr.knownOrigin(safePath) ?: return
            tr.current.record(slotKey, safePath, o)
        }

        val directDir: File? = try {
            if (UpdateSettings(context).directAccess) directDirOrNull(treeUri, log) else null
        } catch (_: Throwable) {
            null
        }
        val index: FolderIndex = if (directDir != null) {
            log("Direct file mode ON: writing straight to ${directDir.path}.")
            FileIndex(directDir)
        } else {
            SafIndex(context, treeUri)
        }
        val writtenThisRun = HashSet<String>()
        val fast = try {
            UpdateSettings(context).skipUnchanged
        } catch (_: Throwable) {
            false
        }
        if (fast) log("Fast mode: files already installed by this loader with the same size are left as they are.")
        val workers = try {
            if (UpdateSettings(context).parallelCopy) 4 else 1
        } catch (_: Throwable) {
            1
        }
        if (workers > 1) log("Parallel copy: $workers workers.")
        // Everything shared between workers (folder index, tracker, counters, log) is touched under this lock;
        // only the data streaming itself runs outside it.
        val lock = Any()
        var lastProgressAt = 0L
        fun reportProgress() {
            val now = SystemClock.elapsedRealtime()
            if (now - lastProgressAt >= 200L) {
                lastProgressAt = now
                onProgress(processed, denom)
            }
        }

        class Plan(
            val kids: MutableMap<String, Child>,
            val fileName: String,
            val tmpName: String,
            val existing: Child?,
            val knownOrigin: String?,
            val created: String,
        )

        /** Returns true when the file was written, false when it was already installed and left as is. */
        fun installOne(slotKey: String, safePath: String, entrySize: Long, open: () -> InputStream): Boolean {
            val parts = safePath.split('/')
            val fileName = parts.last()
            val tmpName = "$fileName.xcltmp"

            // Phase 1 (locked): find/create the folder, decide skip vs write, create the destination file.
            val plan: Plan = synchronized(lock) {
                val dirId = index.dirIdFor(parts.dropLast(1))
                val kids = index.children(dirId)
                kids[tmpName]?.let {
                    index.deleteFile(it.docId)
                    kids.remove(it.name)
                }
                val existing = kids[fileName]
                if (existing != null && existing.isDir) error("A folder named '$fileName' is in the way of $safePath")
                val knownOrigin = tracker?.knownOrigin(safePath)
                if (fast && existing != null && knownOrigin != null && entrySize >= 0 &&
                    existing.size == entrySize && safePath !in writtenThisRun
                ) {
                    tracker?.current?.record(slotKey, safePath, knownOrigin)
                    return false
                }
                // New file: write it directly under its final name. Replacing: write a temp file first and swap
                // only after it was written completely, so a failed entry never destroys the original.
                val targetName = if (existing == null) fileName else tmpName
                val createdId = index.createFile(dirId, targetName)
                Plan(kids, fileName, tmpName, existing, knownOrigin, createdId)
            }

            // Phase 2 (not locked): stream the data.
            val buf: ByteArray = bufs.get()
            var entryBytes = 0L
            var ok = false
            try {
                open().use { input ->
                    index.openOut(plan.created).use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            entryBytes += n
                        }
                    }
                }
                ok = true
            } finally {
                if (!ok) {
                    try {
                        index.deleteFile(plan.created)
                    } catch (_: Throwable) {
                    }
                }
            }

            // Phase 3 (locked): swap in the new file, back up the original once, record it.
            synchronized(lock) {
                var origin = plan.knownOrigin ?: ""
                val existing = plan.existing
                if (existing == null) {
                    plan.kids[fileName] = Child(fileName, plan.created, false, entryBytes)
                } else {
                    if (plan.knownOrigin == null) {
                        // The original is intentionally not copied anywhere. Mark it so stale cleanup
                        // knows it cannot restore the pre-mod version without a backup.
                        origin = "NO_BACKUP_ORIGINAL_OVERWRITTEN"
                        log("  NO BACKUP: replacing existing game file '$safePath'; original cannot be restored by XCL.")
                    }
                    index.deleteFile(existing.docId)
                    plan.kids.remove(existing.name)
                    val newId = index.renameFile(plan.created, fileName)
                    plan.kids[fileName] = Child(fileName, newId, false, entryBytes)
                }
                writtenThisRun += safePath
                copiedBytes += entryBytes
                tracker?.current?.record(slotKey, safePath, origin)
            }
            return true
        }

        // Sequential scan: ignores the archive index, so it also works when offsets in the index are wrong.
        // only == null -> install everything; otherwise only retry the listed entry names.
        fun sequentialPass(mod: ModInput, slotKey: String, res: ModResult, only: Set<String>?) {
            val zis = ZipInputStream(BufferedInputStream(FileInputStream(mod.file), 1 shl 16))
            try {
                while (true) {
                    var entry: ZipEntry? = null
                    try {
                        entry = zis.nextEntry
                    } catch (t: Throwable) {
                        log("  Sequential scan stopped, archive data is damaged here: ${reasonOf(t)}")
                        break
                    }
                    if (entry == null) break
                    if (entry.isDirectory) continue
                    val raw = entry.name.replace('\\', '/')
                    if (only != null && raw !in only) continue
                    val safePath = prepare(raw, res, only == null) ?: continue
                    try {
                        val src = object : FilterInputStream(zis) {
                            override fun close() {}
                        }
                        val wrote = installOne(slotKey, safePath, entry.size) { src }
                        if (wrote) {
                            copied++
                            if (only != null) res.recovered++ else res.copied++
                            res.copiedFiles += raw
                        } else {
                            unchanged++
                            res.unchanged++
                            res.unchangedFiles += raw
                        }
                        res.failed.remove(raw)
                        processed++
                        onProgress(processed, denom)
                        if (processed % 25 == 0) log("  Processed $processed / $denom assets...")
                    } catch (t: Throwable) {
                        res.failed[raw] = reasonOf(t)
                        keepTracked(slotKey, safePath)
                        try {
                            zis.closeEntry()
                        } catch (t2: Throwable) {
                            log("  Sequential scan stopped, archive data is damaged after '$raw': ${reasonOf(t2)}")
                            break
                        }
                    }
                }
            } finally {
                try {
                    zis.close()
                } catch (_: Throwable) {
                }
            }
        }

        val results = ArrayList<Pair<String, ModResult>>()
        for (mod in mods) {
            val ext = mod.fileName.substringAfterLast('.', "").lowercase()
            if (ext != "zip" && ext != "xcl") {
                log("Assets: ${mod.fileName} is a standalone script/passage file; no archive assets.")
                continue
            }
            log("Scanning assets in ${mod.fileName}...")
            val slotKey = ModMatcher.slotKey(mod.fileName)
            val res = ModResult()
            try {
                LargeFileHandler.validate(mod.file)
            } catch (t: Throwable) {
                val reason = reasonOf(t)
                log("  FAILED mod ${mod.fileName}: $reason")
                res.failed["<archive>"] = reason
                results += mod.fileName to res
                failed++
                continue
            }
            val zipFile: ZipFile? = try {
                ZipFile(mod.file)
            } catch (t: Throwable) {
                log("  Archive index unreadable (${reasonOf(t)}). Using sequential scan instead.")
                null
            }
            if (zipFile != null) {
                zipFile.use { z ->
                    class EntryJob(val entry: ZipEntry, val raw: String, val safePath: String)

                    val first = ArrayList<EntryJob>()
                    val later = ArrayList<EntryJob>() // same path twice in one archive: keep archive order (last wins)
                    val seen = HashSet<String>()
                    val entries = z.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val raw = entry.name.replace('\\', '/')
                        val safePath = prepare(raw, res, true) ?: continue
                        val job = EntryJob(entry, raw, safePath)
                        if (seen.add(safePath)) first += job else later += job
                    }

                    fun runJob(j: EntryJob) {
                        try {
                            val wrote = installOne(slotKey, j.safePath, j.entry.size) { z.getInputStream(j.entry) }
                            synchronized(lock) {
                                if (wrote) {
                                    copied++
                                    res.copied++
                                    res.copiedFiles += j.raw
                                } else {
                                    unchanged++
                                    res.unchanged++
                                    res.unchangedFiles += j.raw
                                }
                                processed++
                                reportProgress()
                                if (processed % 25 == 0) log("  Processed $processed / $denom assets...")
                            }
                        } catch (t: Throwable) {
                            synchronized(lock) {
                                res.failed[j.raw] = reasonOf(t)
                                keepTracked(slotKey, j.safePath)
                                if (res.failed.size <= 3) {
                                    log("  Could not read '${j.raw}' through the archive index: ${reasonOf(t)} (will retry sequentially)")
                                }
                            }
                        }
                    }

                    if (workers > 1 && first.size > 1) {
                        val pool = Executors.newFixedThreadPool(workers)
                        try {
                            val futures = first.map { j -> pool.submit { runJob(j) } }
                            for (f in futures) f.get()
                        } finally {
                            pool.shutdownNow()
                        }
                    } else {
                        first.forEach { runJob(it) }
                    }
                    later.forEach { runJob(it) }
                }
                if (res.failed.isNotEmpty()) {
                    log("  ${res.failed.size} file(s) failed through the archive index; retrying with a sequential scan…")
                    sequentialPass(mod, slotKey, res, res.failed.keys.toSet())
                }
            } else {
                sequentialPass(mod, slotKey, res, null)
            }

            failed += res.failed.size
            results += mod.fileName to res
            log(
                "  ${mod.fileName}: ${res.copied} copied" +
                    (if (res.unchanged > 0) ", ${res.unchanged} unchanged (kept)" else "") +
                    (if (res.recovered > 0) ", ${res.recovered} recovered by sequential scan" else "") +
                    ", ${res.merged} merged into HTML, ${res.skipped} skipped, ${res.failed.size} failed.",
            )
            if (res.failed.isNotEmpty()) {
                res.failed.values.groupingBy { it }.eachCount().entries
                    .sortedByDescending { it.value }.take(5)
                    .forEach { log("    ${it.value} x ${it.key}") }
                res.failed.keys.take(15).forEach { log("    - $it") }
                if (res.failed.size > 15) log("    ... and ${res.failed.size - 15} more")
                val damaged = res.failed.values.any {
                    "ZLIB" in it || "EOFException" in it || "stored block" in it || "Unexpected end" in it
                }
                log(
                    if (damaged) {
                        "    The data inside this archive is damaged (cut off or corrupted). Re-download or re-copy " +
                            "${mod.fileName} and add it again (cached size ${mod.file.length() / (1024 * 1024)} MB)."
                    } else {
                        "    These files could not be installed; see the reasons above."
                    },
                )
            }
        }
        if (totalAssets > 0) onProgress(totalAssets, totalAssets)

        // One multiline log item keeps the complete report visible even though JobBus
        // intentionally retains only a small rolling window of ordinary progress lines.
        val report = StringBuilder()
        report.appendLine("========== FINAL FILE-BY-FILE INSTALL REPORT ==========")
        report.appendLine("Copied: $copied | Unchanged: $unchanged | Merged into HTML: $merged | Skipped: $skipped | Failed: $failed")
        for ((modName, result) in results) {
            report.appendLine()
            report.appendLine("MOD: $modName")
            report.appendLine("-- COPIED (${result.copiedFiles.size}) --")
            result.copiedFiles.forEach { report.appendLine("COPIED  $it") }
            report.appendLine("-- UNCHANGED / KEPT (${result.unchangedFiles.size}) --")
            result.unchangedFiles.forEach { report.appendLine("UNCHANGED  $it (same installed asset; kept)") }
            report.appendLine("-- MERGED INTO HTML (${result.mergedFiles.size}) --")
            result.mergedFiles.forEach { report.appendLine("MERGED  $it (script/data file patched into the game HTML; no copy needed)") }
            report.appendLine("-- SKIPPED (${result.skippedFiles.size}) --")
            result.skippedFiles.forEach { (path, reason) -> report.appendLine("SKIPPED  $path | Reason: $reason") }
            report.appendLine("-- FAILED (${result.failed.size}) --")
            result.failed.forEach { (path, reason) -> report.appendLine("FAILED  $path | Reason: $reason") }
        }
        report.appendLine("========== END OF FINAL REPORT ==========")
        val completeReport = StringBuilder()
        completeReport.append(report.toString().trimEnd()).appendLine()

        // Short skipped/failed summary (counts per reason + every skipped file's extension).
        val allSkipped = results.flatMap { (m, r) -> r.skippedFiles.map { (path, why) -> Triple(m, path, why) } }
        val byReason = allSkipped.groupingBy { it.third }.eachCount().entries.sortedByDescending { it.value }
        val byExt = allSkipped.groupingBy {
            it.second.substringAfterLast('/').substringAfterLast('.', "(no extension)").lowercase()
        }.eachCount().entries.sortedByDescending { it.value }
        val summary = StringBuilder()
        summary.appendLine("-- SKIPPED SUMMARY (${allSkipped.size} total) --")
        if (byReason.isEmpty()) summary.appendLine("Nothing was skipped.")
        byReason.forEach { (why, n) -> summary.appendLine("$n x $why") }
        if (byExt.isNotEmpty()) summary.appendLine("Skipped by extension: " + byExt.joinToString { ".${it.key} x${it.value}" })
        summary.appendLine("Merged into HTML (not skipped): $merged .twee/.js/.meta file(s)")
        completeReport.append(summary.toString())

        // Full skipped/failed list as its own block, so it is complete even if the Log is scrolled.
        val skippedOnly = StringBuilder()
        skippedOnly.appendLine("-- ALL SKIPPED / FAILED FILES --")
        for ((modName, result) in results) {
            if (result.skippedFiles.isEmpty() && result.failed.isEmpty()) continue
            skippedOnly.appendLine("MOD: $modName")
            result.skippedFiles.forEach { (path, why) -> skippedOnly.appendLine("SKIPPED  $path | $why") }
            result.failed.forEach { (path, why) -> skippedOnly.appendLine("FAILED  $path | $why") }
        }
        completeReport.append(skippedOnly.toString())
        val completeText = completeReport.toString().trimEnd()

        // Always saved in the app's private storage (read by the Export button); a tiny file, written atomically.
        try {
            val reportDir = File(context.filesDir, "reports").apply { mkdirs() }
            val reportFile = File(reportDir, "latest-install-report.txt")
            val tmpReport = File(reportDir, "latest-install-report.txt.tmp")
            tmpReport.writeText(completeText)
            if (!tmpReport.renameTo(reportFile)) { reportFile.writeText(completeText); tmpReport.delete() }
        } catch (t: Throwable) {
            log("WARNING: Could not save the report file for export: ${reasonOf(t)}")
        }
        // Best-effort copy in the game folder.
        val gameCopy = try {
            root.findFile("XCL_skipped_report.txt")?.delete()
            val doc = root.createFile("text/plain", "XCL_skipped_report.txt")
            val out = doc?.uri?.let { context.contentResolver.openOutputStream(it, "wt") }
            if (out != null) { out.use { it.write(completeText.toByteArray(Charsets.UTF_8)) }; true } else false
        } catch (_: Throwable) { false }

        // JobBus splits multi-line text into separate rows, so every entry is scrollable.
        log(completeText)
        log("Full report saved. Tap Export (above the Log) to save it to Downloads." +
            if (gameCopy) " A copy is also in the game folder: XCL_skipped_report.txt" else "")

        log("Asset copy finished: $copied copied (${copiedBytes / (1024 * 1024)} MB), $unchanged unchanged, $merged merged into HTML, $skipped skipped, $failed failed.")
        val bad = results.filter { it.second.failed.isNotEmpty() }
        if (bad.isNotEmpty()) {
            log("WARNING: failed files in: " + bad.joinToString { "${it.first} (${it.second.failed.size})" })
        }
        log("No backup snapshot was created on the phone or in the game folder.")
        if (failed > 0) log("WARNING: Some assets were not installed. See the per-mod summaries above.")
    }

    /**
     * Full pipeline with overall progress:
     * 0–15% open, 15–40% HTML patch, 40–100% asset install (weighted by asset count).
     */
    fun runFullJob(
        context: Context,
        gameUri: Uri,
        outputUri: Uri,
        folderUri: Uri?,
        gameDisplayName: String?,
        mods: List<ModInput>,
        log: (String) -> Unit,
        onStatus: (String) -> Unit,
        tracker: AssetTracker? = null,
        onProgress: (fraction: Float, completed: Long, total: Long, status: String) -> Unit = { _, _, _, _ -> },
    ) {
        onProgress(0.02f, 0, 0, "Opening game file…")
        onStatus("Opening game file…")
        log("Opening game file...")
        val detectedVersion = VersionDetector.detect(gameDisplayName.orEmpty())
        log(
            if (detectedVersion == null)
                "Game version: unknown (not found in filename; no compatibility claim made)."
            else
                "Detected game version from filename: $detectedVersion"
        )
        openGame(context, gameUri).use { game ->
            log("Game size: ${game.size / (1024 * 1024)} MB")
            onProgress(0.15f, 0, 0, "Patching HTML…")
            onStatus("Patching HTML…")
            val os = context.contentResolver.openOutputStream(outputUri, "wt")
                ?: error("Cannot open output file")
            BufferedOutputStream(os, 1 shl 16).use { w ->
                ModPatcher.patch(game, mods, w) { line -> log(line) }
            }
        }
        log("Saved patched HTML.")
        onProgress(0.40f, 0, 0, "Installing mod assets…")

        if (folderUri != null) {
            onStatus("Installing mod assets…")
            copyModAssets(context, mods, folderUri, log, tracker) { done, total ->
                // Map asset install into 40% → 100% of overall bar.
                val local = if (total <= 0) 1f else done.toFloat() / total
                val overall = 0.40f + 0.60f * local
                onProgress(overall, done.toLong(), total.toLong(), "Installing mod assets…")
            }
            log("Game assets copied. Keep the patched HTML in this same game folder.")
        } else {
            log("WARNING: No game folder selected. HTML was patched, but mod images/audio/video were NOT copied.")
        }
        onProgress(1f, 1, 1, "Done")
        onStatus("Done")
    }
}
