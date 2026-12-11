package life.xchange.modloader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import life.xchange.modloader.update.AssetTracker
import life.xchange.modloader.update.Replacement
import life.xchange.modloader.update.SetupStore
import life.xchange.modloader.update.UpdateEngine
import life.xchange.modloader.update.UpdateSettings
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Battery-conscious foreground service for the patch + asset-install job.
 *
 * Design choices that keep power use low:
 * - No wake locks (pure disk/SAF I/O; the FGS itself is enough to keep the process alive).
 * - Notification channel is silent / low-importance (no sound, vibration, or heads-up).
 * - Notification text is throttled (~2 s) so the system is not woken for every log line.
 * - Worker thread priority is BACKGROUND so the CPU scheduler prefers other apps when contended.
 * - START_NOT_STICKY — do not restart after process death; avoids surprise battery drain.
 * - Service and notification are fully torn down as soon as the job ends.
 */
class PatchService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /** Last wall-clock time a notification was pushed (elapsedRealtime). */
    private val lastNotifAt = AtomicLong(0L)
    private val pendingNotifText = AtomicReference<String?>(null)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Already running a job — ignore duplicate starts (saves a second FGS + notification churn).
        if (job?.isActive == true) {
            return START_NOT_STICKY
        }

        if (intent.getStringExtra(EXTRA_MODE) == MODE_UPDATE) {
            return handleUpdate(intent, startId)
        }

        val gameUri = intent.getStringExtra(EXTRA_GAME_URI)?.let(Uri::parse)
        val outputUri = intent.getStringExtra(EXTRA_OUTPUT_URI)?.let(Uri::parse)
        val folderUri = intent.getStringExtra(EXTRA_FOLDER_URI)?.let(Uri::parse)
        val gameName = intent.getStringExtra(EXTRA_GAME_NAME)
        val modPaths = intent.getStringArrayExtra(EXTRA_MOD_PATHS) ?: emptyArray()
        val modNames = intent.getStringArrayExtra(EXTRA_MOD_NAMES) ?: emptyArray()

        if (gameUri == null || outputUri == null || modPaths.isEmpty()) {
            JobBus.log("PatchService: missing required extras, aborting.")
            JobBus.finish("Failed (missing data)")
            stopSelf(startId)
            return START_NOT_STICKY
        }

        ensureChannel()
        // Promote to FGS immediately (Android 12+ has a short time limit before crash).
        startAsForeground("Starting…")

        JobBus.resetForNewJob()
        JobBus.log("Foreground service started (battery-optimized). Continues with screen off / app closed.")

        job = scope.launch {
            // Prefer not to compete with the user's foreground apps for CPU.
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val mods = modPaths.mapIndexed { i, path ->
                    val name = modNames.getOrElse(i) { File(path).name }
                    ModInput(name, File(path))
                }
                val setupStore = SetupStore(applicationContext)
                val tracker = AssetTracker(setupStore.loadManifest(), rebuild = false)
                PatchWorker.runFullJob(
                    context = applicationContext,
                    gameUri = gameUri,
                    outputUri = outputUri,
                    folderUri = folderUri,
                    gameDisplayName = gameName,
                    mods = mods,
                    log = { line ->
                        // Always keep in-app log fresh; notification is throttled.
                        JobBus.log(line)
                    },
                    onStatus = { status ->
                        JobBus.status(status)
                    },
                    onProgress = { fraction, completed, total, status ->
                        JobBus.progress(fraction, completed, total, status)
                        val pct = (fraction * 100).toInt().coerceIn(0, 100)
                        val label = if (total > 0) {
                            "$status $pct% ($completed/$total)"
                        } else {
                            "$status $pct%"
                        }
                        // Throttle UI notification; status-driven updates use force sparingly.
                        requestNotificationUpdate(label.take(80), force = false, progress = fraction)
                    },
                    tracker = tracker,
                )
                JobBus.log("Job finished successfully.")
                // Remember this setup so a later mod/game update is one tap.
                var setupOk = false
                try {
                    setupStore.saveManifest(tracker.current)
                    setupStore.commitFromPatch(
                        gameUri = gameUri.toString(),
                        gameName = gameName ?: PatchWorker.displayName(applicationContext, gameUri),
                        folderUri = folderUri?.toString(),
                        outputUri = outputUri.toString(),
                        mods = mods,
                    )
                    val saved = setupStore.loadProfile()
                        ?: error("Setup profile disappeared after saving.")
                    JobBus.log("SETUP SAVED AND VERIFIED: ${saved.gameName}; ${saved.mods.size} mod(s); output HTML recorded.")
                    JobBus.log("========== LAST PATCH & INSTALL MOD LIST ==========")
                    saved.mods.forEachIndexed { index, mod ->
                        val version = life.xchange.modloader.update.ModMatcher.version(mod.displayName) ?: "unknown"
                        JobBus.log("${index + 1}. ${mod.displayName} | ID=${mod.slot} | version=$version | enabled=${mod.enabled}")
                    }
                    JobBus.log("Mod list saved to: ${setupStore.latestModListLog().absolutePath}")
                    try {
                        val report = File(applicationContext.filesDir, "reports/latest-install-report.txt")
                        if (report.isFile) {
                            report.appendText("\n\n========== LAST PATCH & INSTALL MOD LIST ==========\n")
                            saved.mods.forEachIndexed { index, mod ->
                                val version = life.xchange.modloader.update.ModMatcher.version(mod.displayName) ?: "unknown"
                                report.appendText("${index + 1}. ${mod.displayName} | ID=${mod.slot} | version=$version | enabled=${mod.enabled}\n")
                            }
                            report.appendText("========== END MOD LIST ==========\n")
                        }
                    } catch (t: Throwable) {
                        JobBus.log("Warning: could not append the mod list to the install report: ${t.message}")
                    }
                    JobBus.log("========== END MOD LIST ==========")
                    JobBus.log("Next time open Updates: select the stock HTML, then the previous modded HTML, scan the saved mod list, add updated mods, and create a new HTML.")
                    setupOk = true
                } catch (t: Throwable) {
                    JobBus.log("Could not save setup for updates: ${t::class.simpleName}: ${t.message}")
                    JobBus.log("WARNING: Setup NOT saved. Your mod files were kept in the cache (not deleted) so you can free storage and retry. Installed assets are not rolled back.")
                }
                if (setupOk) {
                    // Mods were moved into the setup library; clear any leftovers in the cache.
                    JobBus.status("Clearing mod cache…")
                    requestNotificationUpdate("Clearing mod cache…", force = true)
                    val installedFiles = mods.map { it.file }
                    CacheCleaner.deleteInstalledMods(applicationContext, installedFiles) { JobBus.log(it) }
                    JobBus.notifyModsCleared(installedFiles.map { it.absolutePath })
                } else {
                    CacheCleaner.deleteGameTemp(applicationContext)
                }
                if (setupOk) {
                    JobBus.finish("Complete")
                    showFinalNotification("Complete — tap to open")
                } else {
                    JobBus.finish("Complete (setup not saved)")
                    showFinalNotification("Complete, but setup was NOT saved — mod cache kept")
                }
            } catch (e: Throwable) {
                var root: Throwable = e
                while (root.cause != null && root.cause !== root) root = root.cause!!
                val msg = "Failed: ${e::class.simpleName}: ${e.message}" +
                    if (root !== e) " | cause: ${root::class.simpleName}: ${root.message}" else ""
                JobBus.log(msg)
                // Keep mod cache on failure so the user can retry without re-picking files.
                CacheCleaner.deleteGameTemp(applicationContext)
                JobBus.finish("Failed")
                showFinalNotification("Failed — tap to open")
            } finally {
                // Drop FGS status and remove the ongoing notification immediately.
                // A separate non-ongoing result notification (if any) is left for the user to dismiss.
                ServiceCompat.stopForeground(this@PatchService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    /** One-tap update: rebuild from the original game HTML + saved mods, replacing the patched HTML. */
    private fun handleUpdate(intent: Intent, startId: Int): Int {
        val slots = intent.getStringArrayExtra(EXTRA_REPL_SLOTS) ?: emptyArray()
        val names = intent.getStringArrayExtra(EXTRA_REPL_NAMES) ?: emptyArray()
        val paths = intent.getStringArrayExtra(EXTRA_REPL_PATHS) ?: emptyArray()
        val isNew = intent.getBooleanArrayExtra(EXTRA_REPL_NEW) ?: BooleanArray(0)

        ensureChannel()
        startAsForeground("Starting update…")
        JobBus.resetForNewJob()
        JobBus.log("Update job started (foreground service). Continues with screen off / app closed.")

        job = scope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val staged = paths.map { File(it) }
            try {
                val replacements = slots.indices.map { i ->
                    Replacement(
                        slot = slots[i],
                        displayName = names.getOrElse(i) { File(paths[i]).name },
                        file = File(paths[i]),
                        isNew = isNew.getOrElse(i) { false },
                    )
                }
                UpdateEngine.run(
                    context = applicationContext,
                    store = SetupStore(applicationContext),
                    settings = UpdateSettings(applicationContext),
                    replacements = replacements,
                    gameUriOverride = intent.getStringExtra(EXTRA_UPDATE_GAME_URI)?.let(Uri::parse),
                    gameNameOverride = intent.getStringExtra(EXTRA_UPDATE_GAME_NAME),
                    outputUriOverride = intent.getStringExtra(EXTRA_UPDATE_OUTPUT_URI)?.let(Uri::parse),
                    log = { line ->
                        JobBus.log(line)
                    },
                    onStatus = { status ->
                        JobBus.status(status)
                    },
                    onProgress = { fraction, completed, total, status ->
                        JobBus.progress(fraction, completed, total, status)
                        val pct = (fraction * 100).toInt().coerceIn(0, 100)
                        val label = if (total > 0) "$status $pct% ($completed/$total)" else "$status $pct%"
                        requestNotificationUpdate(label.take(80), force = false, progress = fraction)
                    },
                )
                JobBus.log("Update finished successfully.")
                JobBus.status("Clearing mod cache…")
                CacheCleaner.deleteInstalledMods(applicationContext, staged) { JobBus.log(it) }
                JobBus.notifyModsCleared(staged.map { it.absolutePath })
                JobBus.finish("Complete")
                showFinalNotification("Update complete — tap to open")
            } catch (e: Throwable) {
                var root: Throwable = e
                while (root.cause != null && root.cause !== root) root = root.cause!!
                JobBus.log(
                    "Update failed: ${e::class.simpleName}: ${e.message}" +
                        if (root !== e) " | cause: ${root::class.simpleName}: ${root.message}" else "",
                )
                // The new files still exist in the watched folder, so the staged copies can go.
                CacheCleaner.deleteInstalledMods(applicationContext, staged) { JobBus.log(it) }
                CacheCleaner.deleteGameTemp(applicationContext)
                JobBus.finish("Failed")
                showFinalNotification("Update failed — tap to open")
            } finally {
                ServiceCompat.stopForeground(this@PatchService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    // ── Notification helpers (quiet + throttled) ──────────────────────────────

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java) ?: return

        // Keep the ongoing foreground-service notification quiet.
        val progressChannel = NotificationChannel(
            CHANNEL_ID,
            "Patch progress",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Quiet progress while the mod loader patches the game"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

        // A separate new channel lets existing installs receive heads-up result alerts,
        // even if they already created the old low-importance progress channel.
        val resultChannel = NotificationChannel(
            RESULT_CHANNEL_ID,
            "Patch completion alerts",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Alerts when patching, installation, or an update finishes"
            setShowBadge(true)
            enableLights(true)
            enableVibration(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannels(listOf(progressChannel, resultChannel))
    }

    private fun openAppIntent(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun buildNotification(text: String, ongoing: Boolean, progress: Float = -1f): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("XCL Mod Loader")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openAppIntent())
            .setOngoing(ongoing)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setLocalOnly(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setUsesChronometer(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (ongoing) {
            if (progress >= 0f) {
                val pct = (progress * 100).toInt().coerceIn(0, 100)
                builder.setProgress(100, pct, false)
                builder.setSubText("$pct%")
            } else {
                builder.setProgress(0, 0, true)
            }
        } else {
            builder.setProgress(0, 0, false)
            builder.setAutoCancel(true)
        }
        return builder.build()
    }

    private fun startAsForeground(text: String) {
        val notification = buildNotification(text, ongoing = true)
        lastNotifAt.set(SystemClock.elapsedRealtime())
        if (Build.VERSION.SDK_INT >= 29) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /**
     * Throttle notification manager traffic.
     * Log lines are frequent during patching; pushing a system notification for each one
     * wakes the notification shade and costs measurable power over multi-minute jobs.
     */
    private fun requestNotificationUpdate(text: String, force: Boolean, progress: Float = -1f) {
        val now = SystemClock.elapsedRealtime()
        val last = lastNotifAt.get()
        if (!force && now - last < NOTIF_MIN_INTERVAL_MS) {
            pendingNotifText.set(text)
            return
        }
        if (!lastNotifAt.compareAndSet(last, now) && !force) {
            pendingNotifText.set(text)
            return
        }
        pendingNotifText.set(null)
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(text, ongoing = true, progress = progress))
    }

    private fun showFinalNotification(text: String) {
        pendingNotifText.set(null)
        ensureChannel()
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val completed = text.contains("complete", ignoreCase = true)
        val title = when {
            text.contains("update", ignoreCase = true) && completed -> "XCL update complete"
            text.contains("update", ignoreCase = true) -> "XCL update failed"
            completed -> "XCL patch & installation complete"
            else -> "XCL patch & installation failed"
        }
        val notification = NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$text. Tap to open XCL Mod Loader and view the final file-by-file log."))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setOngoing(false)
            .setOnlyAlertOnce(false)
            .setSilent(false)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setShowWhen(true)
            .build()
        nm.notify(RESULT_NOTIFICATION_ID, notification)
    }

    companion object {
        const val CHANNEL_ID = "xcl_patch"
        const val RESULT_CHANNEL_ID = "xcl_patch_result_alerts_v2"
        const val NOTIFICATION_ID = 42
        const val RESULT_NOTIFICATION_ID = 43

        /** Minimum gap between ongoing notification updates (milliseconds). */
        private const val NOTIF_MIN_INTERVAL_MS = 2000L

        const val EXTRA_GAME_URI = "game_uri"
        const val EXTRA_OUTPUT_URI = "output_uri"
        const val EXTRA_FOLDER_URI = "folder_uri"
        const val EXTRA_GAME_NAME = "game_name"
        const val EXTRA_MOD_PATHS = "mod_paths"
        const val EXTRA_MOD_NAMES = "mod_names"

        const val EXTRA_MODE = "mode"
        const val MODE_UPDATE = "update"
        const val EXTRA_REPL_SLOTS = "repl_slots"
        const val EXTRA_REPL_NAMES = "repl_names"
        const val EXTRA_REPL_PATHS = "repl_paths"
        const val EXTRA_REPL_NEW = "repl_new"
        const val EXTRA_UPDATE_GAME_URI = "update_game_uri"
        const val EXTRA_UPDATE_GAME_NAME = "update_game_name"
        const val EXTRA_UPDATE_OUTPUT_URI = "update_output_uri"

        /** Starts an update job. Optional HTML overrides are committed only after a successful rebuild. */
        fun startUpdate(
            context: Context,
            replacements: List<Replacement>,
            gameUriOverride: Uri? = null,
            gameNameOverride: String? = null,
            outputUriOverride: Uri? = null,
        ) {
            val intent = Intent(context, PatchService::class.java).apply {
                putExtra(EXTRA_MODE, MODE_UPDATE)
                putExtra(EXTRA_REPL_SLOTS, replacements.map { it.slot }.toTypedArray())
                putExtra(EXTRA_REPL_NAMES, replacements.map { it.displayName }.toTypedArray())
                putExtra(EXTRA_REPL_PATHS, replacements.map { it.file.absolutePath }.toTypedArray())
                putExtra(EXTRA_REPL_NEW, replacements.map { it.isNew }.toBooleanArray())
                gameUriOverride?.let { putExtra(EXTRA_UPDATE_GAME_URI, it.toString()) }
                gameNameOverride?.let { putExtra(EXTRA_UPDATE_GAME_NAME, it) }
                outputUriOverride?.let { putExtra(EXTRA_UPDATE_OUTPUT_URI, it.toString()) }
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun start(
            context: Context,
            gameUri: Uri,
            outputUri: Uri,
            folderUri: Uri?,
            gameName: String?,
            mods: List<ModItem>,
        ) {
            val intent = Intent(context, PatchService::class.java).apply {
                putExtra(EXTRA_GAME_URI, gameUri.toString())
                putExtra(EXTRA_OUTPUT_URI, outputUri.toString())
                if (folderUri != null) putExtra(EXTRA_FOLDER_URI, folderUri.toString())
                putExtra(EXTRA_GAME_NAME, gameName)
                putExtra(EXTRA_MOD_PATHS, mods.map { it.file.absolutePath }.toTypedArray())
                putExtra(EXTRA_MOD_NAMES, mods.map { it.fileName }.toTypedArray())
            }
            // Same-process grants; best-effort only (folder already has persistable permission).
            try {
                context.grantUriPermission(
                    context.packageName,
                    gameUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                context.grantUriPermission(
                    context.packageName,
                    outputUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
                if (folderUri != null) {
                    context.grantUriPermission(
                        context.packageName,
                        folderUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
            } catch (_: Throwable) {
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
