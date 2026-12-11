package life.xchange.modloader.update

import android.content.Context
import life.xchange.modloader.ModInput
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Private, on-device storage for the saved setup, mod library and asset manifest. */
class SetupStore(context: Context) {
    private val root = File(context.applicationContext.filesDir, "setup").apply { mkdirs() }
    private val library = File(root, "library").apply { mkdirs() }
    // Human-readable text registry. JSON syntax is retained inside .txt for robust migration
    // and backward-compatible parsing without introducing a database dependency.
    private val profileFile = File(root, "installed-mods.txt")
    private val legacyProfileFile = File(root, "profile.json")
    private val manifestFile = File(root, "assets.txt")
    private val reportsDir = File(context.applicationContext.filesDir, "reports").apply { mkdirs() }
    private val modListLogFile = File(reportsDir, "latest-mod-list.txt")

    /** Copy of the patched HTML taken right before an update, used to roll back a failed one. */
    val outputBackup = File(root, "output_prev.html")

    // ── profile ────────────────────────────────────────────────────────────

    fun loadProfile(): SetupProfile? {
        val source = when {
            profileFile.isFile -> profileFile
            legacyProfileFile.isFile -> legacyProfileFile
            else -> return null
        }
        return try {
            val o = JSONObject(source.readText())
            val arr = o.getJSONArray("mods")
            val mods = (0 until arr.length()).map { i ->
                val m = arr.getJSONObject(i)
                SavedMod(
                    slot = m.getString("slot"),
                    displayName = m.getString("displayName"),
                    libraryFile = m.getString("libraryFile"),
                    enabled = m.optBoolean("enabled", true),
                    installedAt = m.optLong("installedAt", 0L),
                )
            }
            SetupProfile(
                gameUri = o.getString("gameUri"),
                gameName = o.optString("gameName", "game"),
                folderUri = o.str("folderUri"),
                outputUri = o.getString("outputUri"),
                updatesFolderUri = o.str("updatesFolderUri"),
                mods = mods,
                updatedAt = o.optLong("updatedAt", 0L),
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun saveProfile(p: SetupProfile) {
        val arr = JSONArray()
        for (m in p.mods) {
            arr.put(
                JSONObject()
                    .put("slot", m.slot)
                    .put("displayName", m.displayName)
                    .put("libraryFile", m.libraryFile)
                    .put("enabled", m.enabled)
                    .put("installedAt", m.installedAt),
            )
        }
        val o = JSONObject()
            .put("gameUri", p.gameUri)
            .put("gameName", p.gameName)
            .put("folderUri", p.folderUri ?: JSONObject.NULL)
            .put("outputUri", p.outputUri)
            .put("updatesFolderUri", p.updatesFolderUri ?: JSONObject.NULL)
            .put("mods", arr)
            .put("updatedAt", p.updatedAt)
        atomicWrite(profileFile, o.toString())
        writeModListLog(p)
    }

    /** A durable, human-readable snapshot of the exact mod set in the last successful build. */
    fun writeModListLog(p: SetupProfile) {
        val text = buildString {
            appendLine("XCL MOD INSTALLATION LIST")
            appendLine("Generated: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}")
            appendLine("Stock game HTML: ${p.gameName}")
            appendLine("Modded HTML URI: ${p.outputUri}")
            appendLine("Total mods: ${p.mods.size}")
            appendLine("--------------------------------------------------")
            p.mods.forEachIndexed { index, mod ->
                appendLine("${index + 1}. ${mod.displayName}")
                appendLine("   ID: ${mod.slot}")
                appendLine("   Version: ${ModMatcher.version(mod.displayName) ?: "unknown"}")
                appendLine("   Enabled: ${mod.enabled}")
                appendLine("   Library file: ${mod.libraryFile}")
                appendLine("   Source status: ${if (libraryFileFor(mod).isFile) "available" else "deleted; re-import required for rebuild/update"}")
                appendLine("   Installed at: ${mod.installedAt}")
            }
            appendLine("--------------------------------------------------")
            appendLine("This list is generated only after a successful Patch & Install or update commit.")
        }
        atomicWrite(modListLogFile, text)
    }

    fun latestModListLog(): File = modListLogFile

    fun readModListLog(): String? = try {
        if (modListLogFile.isFile) modListLogFile.readText() else null
    } catch (_: Throwable) { null }

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).ifEmpty { null }

    // ── manifest ───────────────────────────────────────────────────────────

    fun loadManifest(): AssetManifest =
        try { if (manifestFile.isFile) AssetManifest.parse(manifestFile.readText()) else AssetManifest() }
        catch (_: Throwable) { AssetManifest() }

    fun saveManifest(m: AssetManifest) = atomicWrite(manifestFile, m.serialize())

    // ── mod library ────────────────────────────────────────────────────────

    fun libraryFileFor(mod: SavedMod): File = File(library, mod.libraryFile)

    /** Moves (or, if that is impossible, copies) [src] into the library and returns the library file name. */
    fun importToLibrary(src: File, displayName: String): String {
        val safe = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)
        val name = "${System.nanoTime()}_$safe"
        val dest = File(library, name)
        // MOVE first: the cached copy and the library both live in the app's private storage, so a
        // rename needs no extra space. (Copying a multi-GB mod while the cache copy still exists
        // needs double the space and fails with ENOSPC.) Fall back to a copy only if rename fails.
        if (src.renameTo(dest)) return name
        val temp = File(library, "$name.tmp")
        val required = src.length()
        val available = library.usableSpace
        if (required > 0L && available < required + 16L * 1024L * 1024L) {
            error(
                "Not enough free space to save $displayName for updates. Needs about ${required / (1024 * 1024)} MB; " +
                    "available ${available / (1024 * 1024)} MB. The mod file in the cache was kept."
            )
        }
        try {
            src.inputStream().buffered(1 shl 16).use { i -> temp.outputStream().buffered(1 shl 16).use { o -> i.copyTo(o, 1 shl 16) } }
            check(temp.length() == required) { "Library copy incomplete for $displayName: ${temp.length()} of $required bytes." }
            if (!temp.renameTo(dest)) error("Could not finalize library copy of $displayName.")
        } catch (t: Throwable) {
            temp.delete()
            dest.delete() // never leave a partial library file behind
            throw t
        }
        return name
    }

    /** Deletes library files that no mod in the profile points to any more. */
    fun pruneLibrary(keep: Set<String>) {
        library.listFiles()?.forEach { if (it.isFile && it.name !in keep) it.delete() }
    }

    fun librarySize(): Long = library.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L

    /**
     * Deletes every saved mod source file while deliberately preserving the setup profile,
     * installed-mod registry, last-install log, stock/modded HTML references, asset manifest,
     * and rollback backup. The mod entries remain visible as metadata, but cannot be rebuilt
     * until their source files are imported again.
     */
    fun deleteAllSavedModSources(): Pair<Long, Int> {
        var freed = 0L
        var deleted = 0
        library.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val size = file.length()
            if (file.delete()) {
                freed += size
                deleted++
            }
        }
        // Refresh the human-readable log so it does not imply the source copies still exist.
        loadProfile()?.let { writeModListLog(it) }
        return freed to deleted
    }

    fun clearAll() {
        profileFile.delete()
        legacyProfileFile.delete()
        manifestFile.delete()
        modListLogFile.delete()
        outputBackup.delete()
        library.listFiles()?.forEach { it.delete() }
    }

    /**
     * Called after a successful normal "Patch & install". The patched HTML contains exactly [mods],
     * so the saved setup becomes exactly those mods (copies are kept in the private library).
     */
    fun commitFromPatch(
        gameUri: String,
        gameName: String,
        folderUri: String?,
        outputUri: String,
        mods: List<ModInput>,
    ) {
        val previous = loadProfile()
        val now = System.currentTimeMillis()
        val used = HashSet<String>()
        val saved = mods.map { m ->
            val base = ModMatcher.slotKey(m.fileName)
            var slot = base
            var n = 2
            while (!used.add(slot)) slot = base + "#" + n++
            SavedMod(slot, m.fileName, importToLibrary(m.file, m.fileName), true, now)
        }
        val committed = SetupProfile(
            gameUri = gameUri,
            gameName = gameName,
            folderUri = folderUri,
            outputUri = outputUri,
            updatesFolderUri = previous?.updatesFolderUri,
            mods = saved,
            updatedAt = now,
        )
        saveProfile(committed)
        val verified = loadProfile() ?: error("Installed-mod registry could not be read back from ${profileFile.name}.")
        check(verified.gameUri == gameUri && verified.outputUri == outputUri) {
            "Saved setup verification failed: game/output HTML location does not match."
        }
        check(verified.mods.size == mods.size) {
            "Saved setup verification failed: expected ${mods.size} mods, found ${verified.mods.size}."
        }
        for (m in verified.mods) {
            check(libraryFileFor(m).isFile && libraryFileFor(m).length() > 0L) {
                "Saved mod copy is missing or empty: ${m.displayName}"
            }
        }
        pruneLibrary(saved.map { it.libraryFile }.toSet())
    }

    private fun atomicWrite(target: File, text: String) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }
}
