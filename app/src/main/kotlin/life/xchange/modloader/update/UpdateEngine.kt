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
 * Normal updates replace the registered modded HTML in-place after creating a verified
 * rollback copy. Supplying outputUriOverride performs a Save As rebuild instead.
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

        // Default update target is the already-installed modded HTML. A verified
        // rollback copy is created below before any bytes are written. Save As remains
        // available when the caller explicitly supplies outputUriOverride.
        val outputUri = outputUriOverride ?: Uri.parse(profile.outputUri)
        val outDoc = DocumentFile.fromSingleUri(context, outputUri)
        if (outDoc == null || !outDoc.exists() || !outDoc.canWrite()) {
            if (outputUriOverride == null) outDoc?.delete()
            error("The selected output HTML is missing or not writable. Choose a writable destination and retry.")
        }
        val replacingExistingOutput = outputUri.toString() == profile.outputUri
        if (replacingExistingOutput) {
            log("Updating the installed modded HTML in-place. A rollback copy will be verified first.")
        } else {
            log("Save As destination selected: the currently installed modded HTML will remain unchanged.")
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
            if (replacingExistingOutput) {
                log("Asset cleanup/manifest update failed — restoring the previous installed HTML…")
                try {
                    restoreOutput(context, store, outputUri)
                    log("Previous installed HTML restored from rollback copy.")
                } catch (restoreError: Throwable) {
                    log("RESTORE FAILED: ${restoreError.message}. The rollback copy remains in private app storage.")
                }
            } else {
                DocumentFile.fromSingleUri(context, outputUri)?.delete()
                log("Save As output failed and was removed where permitted; installed HTML remains unchanged.")
            }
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
            store.writeModListLog(saved)
            log("Updated mod-list log saved: ${store.latestModListLog().name} (${saved.mods.size} mod(s)).")
            log("========== CURRENT INSTALLED MOD LIST ==========")
            saved.mods.forEachIndexed { index, mod ->
                val version = ModMatcher.version(mod.displayName) ?: "unknown"
                log("${index + 1}. ${mod.displayName} | ID=${mod.slot} | version=$version | enabled=${mod.enabled}")
            }
            log("========== END CURRENT MOD LIST ==========")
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
