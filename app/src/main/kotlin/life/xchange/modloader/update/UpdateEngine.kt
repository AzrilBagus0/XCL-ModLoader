package life.xchange.modloader.update

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import life.xchange.modloader.ModInput
import life.xchange.modloader.ModPatcher
import life.xchange.modloader.PatchWorker
import java.io.BufferedOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Rebuilds the modded game from the ORIGINAL game HTML plus the saved mod set, replacing the old patched
 * HTML in place. A failed rebuild restores the previous patched HTML. Runs inside PatchService.
 */
object UpdateEngine {

    private class Planned(
        val slot: String,
        val name: String,
        val file: File,
        val enabled: Boolean,
        val saved: SavedMod?,
    )

    fun run(
        context: Context,
        store: SetupStore,
        settings: UpdateSettings,
        replacements: List<Replacement>,
        gameUriOverride: Uri? = null,
        gameNameOverride: String? = null,
        outputUriOverride: Uri? = null,
        log: (String) -> Unit,
        onStatus: (String) -> Unit,
        onProgress: (fraction: Float, completed: Long, total: Long, status: String) -> Unit = { _, _, _, _ -> },
    ) {
        onProgress(0.02f, 0, 0, "Checking saved setup…")
        onStatus("Checking saved setup…")
        val profile = store.loadProfile()
            ?: error("No saved setup yet. Run Patch & install once first.")
        // Use candidate HTML locations during the rebuild, but do not persist them yet.
        // This keeps the last known-good setup intact if the new HTML cannot be patched.
        val gameUri = gameUriOverride ?: Uri.parse(profile.gameUri)
        val outputUri = outputUriOverride ?: Uri.parse(profile.outputUri)
        val gameName = gameNameOverride ?: profile.gameName
        val folderUri = profile.folderUri?.let(Uri::parse)

        // ── access checks before touching anything ──
        try {
            context.contentResolver.openFileDescriptor(gameUri, "r")?.close() ?: error("no descriptor")
        } catch (t: Throwable) {
            error("Cannot read the selected original game HTML ($gameName). Re-select that HTML and grant read access, then retry.")
        }
        val outDoc = DocumentFile.fromSingleUri(context, outputUri)
        if (outDoc == null || !outDoc.exists() || !outDoc.canWrite()) {
            error("The patched HTML is missing or not writable. Run Patch & install again to recreate it.")
        }
        if (folderUri != null) {
            val r = DocumentFile.fromTreeUri(context, folderUri)
            if (r == null || !r.isDirectory || !r.canWrite()) {
                error("The game folder is no longer accessible. Pick it again and run Patch & install once.")
            }
        }

        // ── plan the mod list ──
        val byslot = replacements.associateBy { it.slot }
        val plan = ArrayList<Planned>()
        for (m in profile.mods) {
            val r = byslot[m.slot]
            if (r != null) {
                plan += Planned(m.slot, r.displayName, r.file, m.enabled, null)
            } else {
                val f = store.libraryFileFor(m)
                if (m.enabled && !f.isFile) {
                    error("Saved copy of ${m.displayName} is missing. Add it again with “Pick update files”.")
                }
                plan += Planned(m.slot, m.displayName, f, m.enabled, m)
            }
        }
        for (r in replacements) {
            if (profile.mods.none { it.slot == r.slot }) plan += Planned(r.slot, r.displayName, r.file, true, null)
        }
        val enabledMods = plan.filter { it.enabled }.map { ModInput(it.name, it.file) }
        if (enabledMods.isEmpty()) error("No enabled mods in the saved setup.")

        for (r in replacements) {
            val old = profile.mods.firstOrNull { it.slot == r.slot }
            log(if (old != null) "Replacing ${old.displayName} → ${r.displayName}" else "Adding new mod ${r.displayName}")
        }
        if (replacements.isEmpty()) log("Rebuilding with the saved mod set (no mod files changed).")
        val gv = VersionDetector.detect(gameName)
        log(if (gv == null) "Game version: unknown (not in file name)." else "Game version from file name: $gv")

        // ── back up the current patched HTML so a failure can be undone ──
        onStatus("Backing up current patched HTML…")
        store.outputBackup.delete()
        context.contentResolver.openInputStream(outputUri)?.use { i ->
            store.outputBackup.outputStream().buffered(1 shl 16).use { o -> i.copyTo(o, 1 shl 16) }
        } ?: error("Cannot read the current patched HTML to back it up.")

        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var tracker: AssetTracker? = null
        try {
            onProgress(0.15f, 0, 0, "Patching HTML…")
            onStatus("Patching HTML…")
            PatchWorker.openGame(context, gameUri).use { game ->
                log("Game size: ${game.size / (1024 * 1024)} MB")
                val os = context.contentResolver.openOutputStream(outputUri, "wt")
                    ?: error("Cannot open output file")
                BufferedOutputStream(os, 1 shl 16).use { w ->
                    ModPatcher.patch(game, enabledMods, w) { line -> log(line) }
                }
            }
            log("Saved rebuilt HTML.")

            if (folderUri != null) {
                onStatus("Installing mod assets…")
                val t = AssetTracker(store.loadManifest(), rebuild = true)
                tracker = t
                onProgress(0.40f, 0, 0, "Installing mod assets…")
                PatchWorker.copyModAssets(context, enabledMods, folderUri, log, t, stamp) { done, total ->
                    val local = if (total <= 0) 1f else done.toFloat() / total
                    onProgress(0.40f + 0.55f * local, done.toLong(), total.toLong(), "Installing mod assets…")
                }
            } else {
                log("WARNING: no game folder saved; mod assets were not touched.")
            }
        } catch (t: Throwable) {
            log("Update failed — restoring the previous patched HTML…")
            try {
                restoreOutput(context, store, outputUri)
                log("Previous patched HTML restored.")
            } catch (r: Throwable) {
                log("RESTORE FAILED: ${r.message}. A copy is kept in the app's private storage.")
            }
            throw t
        }

        // ── stale assets + manifest ──
        val t = tracker
        if (t != null && folderUri != null) {
            if (settings.removeStale) {
                onStatus("Removing stale assets…")
                StaleAssetCleaner.clean(context, folderUri, t.previous, t.current, stamp, log)
            } else {
                val n = AssetManifest.stale(t.previous, t.current).size
                if (n > 0) log("Stale-asset cleanup is off: $n old file(s) left in the game folder.")
            }
            store.saveManifest(t.current)
        }

        // ── commit the new setup ──
        onStatus("Saving setup…")
        val now = System.currentTimeMillis()
        val newMods = plan.map { p ->
            val prior = p.saved
            if (prior != null) prior
            else SavedMod(p.slot, p.name, store.importToLibrary(p.file, p.name), p.enabled, now)
        }
        store.saveProfile(
            profile.copy(
                gameUri = gameUri.toString(),
                gameName = gameName,
                outputUri = outputUri.toString(),
                mods = newMods,
                updatedAt = now,
            ),
        )
        store.pruneLibrary(newMods.map { it.libraryFile }.toSet())
        store.outputBackup.delete()
        log("Setup saved. No persistent backup was written to phone storage or the game folder.")
        onStatus("Done")
    }

    /** Restore the last-known-good patched HTML from app-private temporary storage. */
    fun restoreOutput(context: Context, store: SetupStore, outputUri: Uri) {
        if (!store.outputBackup.isFile) error("no backup copy found")
        store.outputBackup.inputStream().buffered(1 shl 16).use { i ->
            val os = context.contentResolver.openOutputStream(outputUri, "wt") ?: error("cannot open output")
            os.buffered(1 shl 16).use { o -> i.copyTo(o, 1 shl 16) }
        }
    }
}
