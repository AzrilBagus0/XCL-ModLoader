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
 * Rebuilds the modded game from the ORIGINAL game HTML plus the saved mod set.
 * Updates create a separate HTML output by default; the previous modded HTML is never overwritten.
 * Runs inside PatchService.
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
        val gameName = gameNameOverride ?: profile.gameName
        val folderUri = profile.folderUri?.let(Uri::parse)

        // ── access checks before creating an output ──
        try {
            context.contentResolver.openFileDescriptor(gameUri, "r")?.close() ?: error("no descriptor")
        } catch (t: Throwable) {
            error("Cannot read the selected original game HTML ($gameName). Re-select that HTML and grant read access, then retry.")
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

        // Safe-by-default: when no explicit Save As destination was supplied,
        // create a unique sibling HTML in the saved game folder. Never overwrite
        // the currently installed modded HTML during an ordinary update.
        val outputUri = outputUriOverride ?: run {
            val root = folderUri?.let { DocumentFile.fromTreeUri(context, it) }
                ?: error("Cannot create a separate update output because no game folder is saved. Use the Game section's safe-update action and choose a destination.")
            val base = gameName.substringBeforeLast('.', gameName)
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .take(60)
                .ifBlank { "game" }
            val fileName = "${base}_modded-update-${System.currentTimeMillis()}.html"
            val created = root.createFile("text/html", fileName)
                ?: error("Could not create a separate update HTML in the saved game folder.")
            log("Created separate update output: $fileName. The previous modded HTML will remain unchanged.")
            created.uri
        }
        val outDoc = DocumentFile.fromSingleUri(context, outputUri)
        if (outDoc == null || !outDoc.exists() || !outDoc.canWrite()) {
            if (outputUriOverride == null) outDoc?.delete()
            error("The selected output HTML is missing or not writable. Choose a writable destination and retry.")
        }
        // Explicitly reject a destination that resolves to the currently saved HTML.
        val replacingExistingOutput = outputUri.toString() == profile.outputUri
        if (replacingExistingOutput) {
            error("The selected destination is the current modded HTML. Choose a different filename to preserve the existing file.")
        }

        for (r in replacements) {
            val old = profile.mods.firstOrNull { it.slot == r.slot }
            log(if (old != null) "Replacing ${old.displayName} → ${r.displayName}" else "Adding new mod ${r.displayName}")
        }
        if (replacements.isEmpty()) log("Rebuilding with the saved mod set (no mod files changed).")
        val gv = VersionDetector.detect(gameName)
        log(if (gv == null) "Game version: unknown (not in file name)." else "Game version from file name: $gv")

        // ── preserve the last-known-good output ──
        if (replacingExistingOutput) {
            onStatus("Backing up current patched HTML…")
            val backupTemp = File(store.outputBackup.parentFile, store.outputBackup.name + ".tmp")
            backupTemp.delete()
            try {
                context.contentResolver.openInputStream(outputUri)?.use { input ->
                    backupTemp.outputStream().buffered(1 shl 16).use { output ->
                        input.copyTo(output, 1 shl 16)
                    }
                } ?: error("Cannot read the current patched HTML to back it up.")
                check(backupTemp.isFile && backupTemp.length() > 0L) {
                    "The rollback copy is empty; refusing to overwrite the current modded HTML."
                }
                if (!backupTemp.renameTo(store.outputBackup)) {
                    backupTemp.copyTo(store.outputBackup, overwrite = true)
                    backupTemp.delete()
                }
            } catch (t: Throwable) {
                backupTemp.delete()
                throw t
            }
        } else {
            log("Creating a separate modded HTML. The previous modded HTML and rollback copy will be preserved.")
        }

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
            if (replacingExistingOutput) {
                log("Update failed — restoring the previous patched HTML…")
                try {
                    restoreOutput(context, store, outputUri)
                    log("Previous patched HTML restored.")
                } catch (r: Throwable) {
                    log("RESTORE FAILED: ${r.message}. A copy is kept in the app's private storage.")
                }
            } else {
                // This was a separate output, so discard the incomplete file where SAF permits.
                try {
                    DocumentFile.fromSingleUri(context, outputUri)?.delete()
                    log("Incomplete new output removed. The previous modded HTML remains untouched.")
                } catch (_: Throwable) {
                    log("Could not remove the incomplete new output. The previous modded HTML remains untouched.")
                }
            }
            throw t
        }

        // ── stale assets + manifest ──
        val t = tracker
        try {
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
        } catch (t: Throwable) {
            DocumentFile.fromSingleUri(context, outputUri)?.delete()
            log("Asset cleanup/manifest update failed; the new HTML output was removed where permitted. Previous modded HTML remains unchanged.")
            throw t
        }

        // ── commit the new setup ──
        onStatus("Saving setup…")
        val now = System.currentTimeMillis()
        val newMods = plan.map { p ->
            val prior = p.saved
            if (prior != null) prior
            else SavedMod(p.slot, p.name, store.importToLibrary(p.file, p.name), p.enabled, now)
        }
        try {
            store.saveProfile(
                profile.copy(
                    gameUri = gameUri.toString(),
                    gameName = gameName,
                    outputUri = outputUri.toString(),
                    mods = newMods,
                    updatedAt = now,
                ),
            )
            val saved = store.loadProfile() ?: error("Saved setup could not be verified after rebuilding.")
            check(saved.outputUri == outputUri.toString()) {
                "Saved setup verification failed: output HTML location does not match."
            }
        } catch (t: Throwable) {
            try {
                store.saveProfile(profile)
            } catch (profileRestore: Throwable) {
                log("Could not restore the previous setup profile: ${profileRestore.message}")
            }
            if (replacingExistingOutput) {
                try {
                    restoreOutput(context, store, outputUri)
                    log("Setup commit failed; previous modded HTML was restored.")
                } catch (r: Throwable) {
                    log("SETUP COMMIT FAILED AND RESTORE FAILED: ${r.message}. Rollback copy retained.")
                }
            } else {
                try {
                    DocumentFile.fromSingleUri(context, outputUri)?.delete()
                    log("Setup commit failed; incomplete new output removed. Previous modded HTML remains untouched.")
                } catch (_: Throwable) {
                    log("Setup commit failed; new output could not be removed. Previous modded HTML remains untouched.")
                }
            }
            throw t
        }
        store.pruneLibrary(newMods.map { it.libraryFile }.toSet())
        // The single rollback slot belongs to the profile's currently selected output.
        // After switching the profile to a new output, an older output's snapshot must not
        // be offered as a rollback for this different file.
        store.outputBackup.delete()
        log(
            if (replacingExistingOutput) {
                "Setup saved. Previous output was protected by rollback during rebuilding."
            } else {
                "Setup saved to the new output. The previous modded HTML file was left untouched; the old rollback snapshot was cleared because it belonged to the previous output."
            }
        )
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
