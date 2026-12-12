package life.xchange.modloader

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import life.xchange.modloader.update.CompatibilityChecker
import life.xchange.modloader.update.DetectedUpdate
import life.xchange.modloader.update.ModMatcher
import life.xchange.modloader.update.ModdedHtmlInspector
import life.xchange.modloader.update.Replacement
import life.xchange.modloader.update.SetupStore
import life.xchange.modloader.update.StaleAssetCleaner
import life.xchange.modloader.update.UpdateScanner
import life.xchange.modloader.update.UpdateSettings
import life.xchange.modloader.update.UpdateEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ModItem(val fileName: String, val file: File, enabled: Boolean = true) {
    var enabled by mutableStateOf(enabled)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // One-time cleanup of old phone/game-folder backup directories left by
        // earlier XCL versions. Scope is restricted to the saved game folder URI.
        val cleanupPrefs = getSharedPreferences("xcl_migrations", MODE_PRIVATE)
        if (!cleanupPrefs.getBoolean("legacy_backup_cleanup_v1_done", false)) {
            val profile = SetupStore(this).loadProfile()
            val folder = profile?.folderUri
            if (!folder.isNullOrBlank()) {
                Thread({
                    val report = StringBuilder("XCL legacy backup cleanup\n")
                    try {
                        val removed = StaleAssetCleaner.deleteLegacyBackupFolders(this, Uri.parse(folder)) { line ->
                            report.append(line).append('\n')
                        }
                        File(filesDir, "legacy_backup_cleanup.log").writeText(report.toString())
                        // Mark complete only after an attempted scan. A future app launch
                        // will retry if the selected folder permission was unavailable.
                        if (!report.contains("cannot access selected game folder")) {
                            cleanupPrefs.edit().putBoolean("legacy_backup_cleanup_v1_done", true).apply()
                        }
                    } catch (t: Throwable) {
                        report.append("CLEANUP ERROR: ").append(t::class.simpleName).append(": ").append(t.message)
                        File(filesDir, "legacy_backup_cleanup.log").writeText(report.toString())
                    }
                }, "xcl-backup-cleanup").start()
            }
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                File(filesDir, "last_crash.txt").writeText(Log.getStackTraceString(e))
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) {
                darkColorScheme(
                    primary = Color(0xFFB4C5FF),
                    onPrimary = Color(0xFF002A77),
                    primaryContainer = Color(0xFF1E3A8A),
                    onPrimaryContainer = Color(0xFFDBE1FF),
                    secondary = Color(0xFFC3C6CF),
                    surface = Color(0xFF12131A),
                    surfaceVariant = Color(0xFF22252F),
                    onSurface = Color(0xFFE3E2E8),
                    onSurfaceVariant = Color(0xFFC4C6D0),
                    outline = Color(0xFF8E909A),
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF3B5BDB),
                    onPrimary = Color.White,
                    primaryContainer = Color(0xFFDBE1FF),
                    onPrimaryContainer = Color(0xFF00174B),
                    surface = Color(0xFFF8F9FC),
                    surfaceVariant = Color(0xFFE8E9F0),
                )
            }
            MaterialTheme(colorScheme = scheme) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    ModLoaderScreen()
                }
            }
        }
    }

    fun takeLastCrash(): String? {
        val f = File(filesDir, "last_crash.txt")
        return try {
            if (f.exists()) f.readText().also { f.delete() } else null
        } catch (_: Throwable) {
            null
        }
    }

    fun displayName(uri: Uri): String = PatchWorker.displayName(this, uri)

    fun hasNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainActivity.ModLoaderScreen() {
    val scope = rememberCoroutineScope()
    var gameUri by remember { mutableStateOf<Uri?>(null) }
    var gameName by remember { mutableStateOf<String?>(null) }
    var gameFolderUri by remember { mutableStateOf<Uri?>(null) }
    var gameFolderName by remember { mutableStateOf<String?>(null) }
    val mods = remember { mutableStateListOf<ModItem>() }
    val store = remember { SetupStore(this) }
    val updateSettings = remember { UpdateSettings(this) }
    var profile by remember { mutableStateOf(store.loadProfile()) }
    // The Updates tab deliberately asks for both source files, in order: stock HTML, then
    // the previous XCL-modded HTML. These are separate from the first-time Build workflow.
    var updateStockHtml by remember { mutableStateOf<Uri?>(null) }
    var updateModdedHtml by remember { mutableStateOf<Uri?>(null) }
    var updateModdedHtmlVerified by remember { mutableStateOf(false) }
    var updateModdedScanSummary by remember { mutableStateOf<String?>(null) }
    var updateEmbeddedMods by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingAddUpdates by remember { mutableStateOf<List<Pair<Uri, String>>>(emptyList()) }
    var applyingQueuedAddUpdates by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<String?>(null) }
    var logExpanded by remember { mutableStateOf(true) }
    var rollbackBusy by remember { mutableStateOf(false) }

    val jobState by JobBus.state.collectAsState()
    val busy = jobState.busy
    val log = jobState.lines

    var seededCrash by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!seededCrash && !JobBus.isBusy()) {
            seededCrash = true
            takeLastCrash()?.let { JobBus.log("Previous crash:\n" + it.take(1500)) }
            CacheCleaner.purgeOrphans(this@ModLoaderScreen, mods.map { it.file }) { JobBus.log(it) }
            CacheCleaner.deleteGameTemp(this@ModLoaderScreen)
        }
    }

    LaunchedEffect(jobState.clearTick) {
        if (jobState.clearTick == 0) return@LaunchedEffect
        val gone = jobState.clearedModPaths.toHashSet()
        if (gone.isEmpty()) return@LaunchedEffect
        val before = mods.size
        mods.removeAll { it.file.absolutePath in gone }
        val removed = before - mods.size
        if (removed > 0) {
            JobBus.log("Removed $removed installed mod(s) from the list (cache already cleared).")
        }
    }

    val pickGame = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Throwable) {
                JobBus.log("Note: could not keep access to the game file; updates may ask you to pick it again.")
            }
            gameUri = uri
            gameName = displayName(uri)
        }
    }
    val pickGameFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: Throwable) {
            }
            gameFolderUri = uri
            gameFolderName = DocumentFile.fromTreeUri(this, uri)?.name ?: "Game folder"
        }
    }
    val pickMods = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val saved = profile
        if (saved != null) {
            val candidates = uris.map { uri ->
                try {
                    contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Throwable) { }
                uri to displayName(uri)
            }
            pendingAddUpdates = (pendingAddUpdates + candidates)
                .distinctBy { (uri, name) -> uri.toString() + "|" + name }
            val matched = candidates.count { (_, name) -> saved.mods.any { it.slot == ModMatcher.slotKey(name) } }
            val added = candidates.size - matched
            JobBus.log("${candidates.size} mod file(s) queued: $matched match installed mods for replacement; $added are new mods. Review them in Updates, then create a new HTML.")
        } else {
            scope.launch {
                var ok = 0
                var failed = 0
                for ((n, uri) in uris.withIndex()) {
                    val name = displayName(uri)
                    adding = "Adding ${n + 1}/${uris.size}"
                    try {
                        val f = withContext(Dispatchers.IO) { PatchWorker.stageToCache(this@ModLoaderScreen, uri, name) }
                        mods += ModItem(name, f)
                        ok++
                        JobBus.log("Added $name (${f.length() / 1024} KB)")
                    } catch (e: Throwable) {
                        failed++
                        JobBus.log("Could not add $name: ${e::class.simpleName}: ${e.message}")
                    }
                }
                adding = null
                JobBus.log("Done: $ok of ${uris.size} added" + (if (failed > 0) ", $failed failed" else "") + ". Total: ${mods.size}")
            }
        }
    }

    val saveOutput = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { out ->
        val src = gameUri
        if (out == null || src == null) return@rememberLauncherForActivityResult
        val active = mods.filter { it.enabled }
        if (active.isEmpty()) {
            JobBus.log("No enabled mods — nothing to do.")
            return@rememberLauncherForActivityResult
        }
        try {
            contentResolver.takePersistableUriPermission(
                out,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        } catch (_: Throwable) {
        }
        PatchService.start(
            context = this,
            gameUri = src,
            outputUri = out,
            folderUri = gameFolderUri,
            gameName = gameName,
            mods = active,
        )
    }

    var pendingStart by remember { mutableStateOf(false) }
    val requestNotif = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted && Build.VERSION.SDK_INT >= 33) {
            JobBus.log("Notification permission denied — background job may be less reliable.")
        }
        val base = (gameName ?: "game").substringBeforeLast('.')
        saveOutput.launch("$base-modded.html")
        pendingStart = false
    }

    fun requestStartJob() {
        if (busy || rollbackBusy || adding != null) return
        if (gameUri == null || gameFolderUri == null) return
        if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
            pendingStart = true
            requestNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            val base = (gameName ?: "game").substringBeforeLast('.')
            saveOutput.launch("$base-modded.html")
        }
    }

    // ── Saved setup, mod update and rebuild workflow ──
    var rollbackRefresh by remember { mutableIntStateOf(0) }
    var confirmRollbackRestore by remember { mutableStateOf(false) }
    var confirmRollbackDelete by remember { mutableStateOf(false) }
    var confirmDeleteSavedModSources by remember { mutableStateOf(false) }
    val rollbackFile = store.outputBackup
    val installReportFile = File(filesDir, "reports/latest-install-report.txt")
    val exportInstallReport = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { target ->
        if (target != null) {
            scope.launch {
                rollbackBusy = true
                try {
                    withContext(Dispatchers.IO) {
                        require(installReportFile.isFile && installReportFile.length() > 0L) {
                            "No complete install report is available yet. Run Patch & install first."
                        }
                        contentResolver.openOutputStream(target, "w")?.buffered(64 * 1024)?.use { out ->
                            installReportFile.inputStream().buffered(64 * 1024).use { input ->
                                input.copyTo(out, 64 * 1024)
                            }
                        } ?: error("Cannot write the selected report destination.")
                    }
                    JobBus.log("Complete install report exported: ${displayName(target)}")
                } catch (e: Throwable) {
                    JobBus.log("Install report export failed: ${e::class.simpleName}: ${e.message}")
                } finally {
                    rollbackBusy = false
                }
            }
        }
    }

    val exportRollback = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { target ->
        if (target != null) {
            scope.launch {
                rollbackBusy = true
                try {
                    withContext(Dispatchers.IO) {
                        require(rollbackFile.isFile && rollbackFile.length() > 0L) { "Temporary rollback file is missing or empty." }
                        contentResolver.openOutputStream(target, "w")?.buffered(64 * 1024)?.use { out ->
                            rollbackFile.inputStream().buffered(64 * 1024).use { input -> input.copyTo(out, 64 * 1024) }
                        } ?: error("Cannot write the selected export destination.")
                    }
                    JobBus.log("Rollback copy exported: ${displayName(target)}")
                } catch (e: Throwable) {
                    JobBus.log("Rollback export failed: ${e::class.simpleName}: ${e.message}")
                } finally {
                    rollbackBusy = false
                    rollbackRefresh++
                }
            }
        }
    }
    var detected by remember { mutableStateOf<List<DetectedUpdate>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var autoApply by remember { mutableStateOf(updateSettings.autoApply) }
    var removeStale by remember { mutableStateOf(updateSettings.removeStale) }
    var skipUnchanged by remember { mutableStateOf(updateSettings.skipUnchanged) }
    var parallelCopy by remember { mutableStateOf(updateSettings.parallelCopy) }
    var directAccess by remember { mutableStateOf(updateSettings.directAccess) }
    var allFiles by remember { mutableStateOf(PatchWorker.hasAllFilesAccess()) }
    var resumeTick by remember { mutableIntStateOf(0) }
    var manualScanRequested by remember { mutableStateOf(false) }
    var autoTried by remember { mutableStateOf(setOf<String>()) }
    var wasBusy by remember { mutableStateOf(false) }
    var staging by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                resumeTick++
                allFiles = PatchWorker.hasAllFilesAccess()
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(profile?.updatedAt) {
        updateStockHtml = null
        updateModdedHtml = null
        updateModdedHtmlVerified = false
        updateModdedScanSummary = null
        updateEmbeddedMods = emptyList()
    }

    LaunchedEffect(busy) {
        if (wasBusy && !busy) {
            val refreshed = store.loadProfile()
            val setupChanged = refreshed != null && refreshed.updatedAt != profile?.updatedAt
            if (applyingQueuedAddUpdates && setupChanged) pendingAddUpdates = emptyList()
            applyingQueuedAddUpdates = false
            profile = refreshed
        }
        wasBusy = busy
    }

    fun beginUpdate(
        updates: List<DetectedUpdate>,
        manual: List<Pair<Uri, String>> = emptyList(),
        rebuildOnly: Boolean = false,
        gameOverride: Pair<Uri, String>? = null,
        outputOverride: Uri? = null,
    ) {
        if (JobBus.isBusy() || staging || rollbackBusy) return
        if (outputOverride == null) {
            JobBus.log("Choose a new HTML output file before applying updates. The installed HTML is never overwritten by this workflow.")
            return
        }
        scope.launch {
            staging = true
            try {
                val saved = profile
                val repl = withContext(Dispatchers.IO) {
                    fun stage(uri: Uri, name: String): File = PatchWorker.stageToCache(this@ModLoaderScreen, uri, name)
                    val out = ArrayList<Replacement>()
                    for (u in updates) out += Replacement(u.slot, u.newName, stage(u.source, u.newName), false)
                    val manualBySlot = manual.groupBy { (_, name) -> ModMatcher.slotKey(name) }
                    for ((slot, candidates) in manualBySlot) {
                        val chosen = candidates.maxWithOrNull { a, b ->
                            val av = ModMatcher.version(a.second)
                            val bv = ModMatcher.version(b.second)
                            if (av != null && bv != null) CompatibilityChecker.compare(av, bv)
                            else (a.first.lastPathSegment ?: a.second).compareTo(b.first.lastPathSegment ?: b.second)
                        } ?: continue
                        val (uri, name) = chosen
                        val installed = saved?.mods?.firstOrNull { it.slot == slot }
                        val oldVersion = installed?.let { ModMatcher.version(it.displayName) }
                        val newVersion = ModMatcher.version(name)
                        if (oldVersion != null && newVersion != null && CompatibilityChecker.compare(newVersion, oldVersion) < 0) {
                            JobBus.log("Skipped downgrade for ${installed?.displayName ?: slot}: selected $name is older than the installed version.")
                            continue
                        }
                        val isNew = installed == null
                        out += Replacement(slot, name, stage(uri, name), isNew)
                    }
                    out
                }
                if (!rebuildOnly && repl.isEmpty()) {
                    JobBus.log("Nothing to update.")
                } else {
                    if (Build.VERSION.SDK_INT >= 33 && !hasNotificationPermission()) {
                        JobBus.log("Tip: allow notifications to see progress while the app is closed.")
                    }
                    PatchService.startUpdate(
                        context = this@ModLoaderScreen,
                        replacements = repl,
                        gameUriOverride = gameOverride?.first,
                        gameNameOverride = gameOverride?.second,
                        outputUriOverride = outputOverride,
                    )
                }
            } catch (e: Throwable) {
                JobBus.log("Could not start update: ${e::class.simpleName}: ${e.message}")
            } finally {
                staging = false
            }
        }
    }

    LaunchedEffect(profile?.updatedAt, profile?.updatesFolderUri, resumeTick, busy, autoApply) {
        val p = profile
        val folder = p?.updatesFolderUri
        if (p == null || folder == null || busy) return@LaunchedEffect
        if (!autoApply && !manualScanRequested) return@LaunchedEffect
        manualScanRequested = false
        scanning = true
        val found = withContext(Dispatchers.IO) {
            try {
                val uri = Uri.parse(folder)
                if (!UpdateScanner.hasPersistedRead(this@ModLoaderScreen, uri)) emptyList()
                else UpdateScanner.scan(this@ModLoaderScreen, uri, p)
            } catch (_: Throwable) {
                emptyList()
            }
        }
        scanning = false
        detected = found
        if (found.isNotEmpty()) {
            val sig = found.joinToString("|") { "${it.slot}:${it.newName}:${it.modified}" }
            if (sig !in autoTried) {
                autoTried = autoTried + sig
                JobBus.log("Found ${found.size} newer mod file(s). Open Updates to review and create a separate updated HTML.")
            }
        }
    }

    val pickUpdatesFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val p = profile
        if (uri != null && p != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Throwable) {
            }
            store.saveProfile(p.copy(updatesFolderUri = uri.toString()))
            profile = store.loadProfile()
        }
    }
    var pendingModUpdates by remember {
        mutableStateOf<Pair<List<DetectedUpdate>, List<Pair<Uri, String>>>?>(null)
    }
    val createModUpdateOutput = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html"),
    ) { out ->
        val pending = pendingModUpdates
        pendingModUpdates = null
        val saved = profile
        if (out != null && pending != null && saved != null) {
            if (out.toString() == saved.outputUri || out == updateModdedHtml || out == updateStockHtml) {
                applyingQueuedAddUpdates = false
                JobBus.log("Choose a different output filename. Stock and previous modded HTML files must remain unchanged.")
            } else {
                try {
                    contentResolver.takePersistableUriPermission(
                        out,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                } catch (_: Throwable) { }
                JobBus.log("Creating a separate updated HTML from the selected stock HTML. The previous modded HTML will remain untouched.")
                val stock = updateStockHtml
                if (stock == null) {
                    JobBus.log("Stock HTML selection was lost. Select it again before updating.")
                } else {
                    beginUpdate(
                        pending.first,
                        pending.second,
                        gameOverride = stock to displayName(stock),
                        outputOverride = out,
                    )
                }
            }
        } else {
            applyingQueuedAddUpdates = false
            JobBus.log("Mod update cancelled. The installed HTML was not changed.")
        }
    }

    fun requestModUpdateOutput(
        updates: List<DetectedUpdate>,
        manual: List<Pair<Uri, String>>,
    ) {
        val saved = profile ?: run {
            JobBus.log("The Update tab is available without a saved profile, but rebuilding requires the mod source library and installation manifest from a successful Patch & Install. Run Patch & Install once, or restore the matching XCL setup before applying replacements.")
            return
        }
        if (updateStockHtml == null) {
            JobBus.log("Step 1/2: select the stock/original X-Change Life HTML first.")
            return
        }
        if (updateModdedHtml == null || !updateModdedHtmlVerified) {
            JobBus.log("Step 2/2: select and scan the previous XCL-modded HTML before choosing new mods.")
            return
        }
        if (busy || staging || rollbackBusy) return
        pendingModUpdates = updates to manual
        applyingQueuedAddUpdates = manual.isNotEmpty() && manual == pendingAddUpdates
        val stockName = updateStockHtml?.let { displayName(it) } ?: saved.gameName
        val base = stockName.substringBeforeLast('.', stockName)
        createModUpdateOutput.launch("${base}_mods-updated.html")
    }

    val pickUpdateFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val selected = uris.map { uri ->
                try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) { }
                uri to displayName(uri)
            }
            pendingAddUpdates = (pendingAddUpdates + selected).distinctBy { it.first.toString() }
            JobBus.log("Queued ${selected.size} new/update mod file(s). Review the detected replacements, then tap Replace Old Mods & Install New HTML.")
        }
    }
    val pickUpdateStockHtml = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) { }
            scope.launch {
                val check = withContext(Dispatchers.IO) {
                    ModdedHtmlInspector.inspect(this@ModLoaderScreen, uri, emptyList())
                }
                if (check.readable && check.hasModdedMarker) {
                    updateStockHtml = null
                    updateModdedHtml = null
                    updateModdedHtmlVerified = false
                    updateModdedScanSummary = null
                    updateEmbeddedMods = emptyList()
                    JobBus.log("The selected file appears to be an already-modded HTML, not the stock/original game. Choose the stock HTML first.")
                } else if (!check.readable) {
                    JobBus.log("Cannot read the selected stock HTML. Choose another file and grant access.")
                } else {
                    updateStockHtml = uri
                    updateModdedHtml = null
                    updateModdedHtmlVerified = false
                    updateModdedScanSummary = null
                    updateEmbeddedMods = emptyList()
                    JobBus.log("Update step 1/2 selected: stock HTML ${displayName(uri)}. Next select the previous modded HTML.")
                }
            }
        }
    }
    val pickUpdateModdedHtml = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try { contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) { }
            updateModdedHtml = uri
            updateModdedHtmlVerified = false
            updateEmbeddedMods = emptyList()
            updateModdedScanSummary = "Scanning previous modded HTML…"
            scope.launch {
                val savedMods = profile?.mods.orEmpty()
                val result = withContext(Dispatchers.IO) {
                    ModdedHtmlInspector.inspect(this@ModLoaderScreen, uri, savedMods)
                }
                val verified = result.readable && result.hasModListPassage && result.hasModdedMarker
                updateModdedHtmlVerified = verified
                updateEmbeddedMods = result.embeddedModNames
                updateModdedScanSummary = when {
                    !result.readable -> "Could not read this HTML. Choose a readable modded HTML file."
                    !result.hasModListPassage || !result.hasModdedMarker -> "XCL mod-list markers were not found. Choose the HTML created by XCL Patch & Install."
                    else -> "XCL mod-list found. ${result.embeddedModNames.size} mod name(s) read from the HTML; ${savedMods.size} saved source file(s) in the last-install log. Ready for new mod files."
                }
                JobBus.log("Previous HTML scan: ${displayName(uri)}")
                JobBus.log("XCL mod-list passage: ${result.hasModListPassage}; modded marker: ${result.hasModdedMarker}; embedded names read: ${result.embeddedModNames.size}; matched saved filenames: ${result.matchedNames.size}/${savedMods.size}.")
                result.embeddedModNames.forEachIndexed { index, name -> JobBus.log("HTML OLD MOD ${index + 1}: $name") }
                if (verified) {
                    JobBus.log("Previous installation mod list loaded from the last Patch & Install log. Add the new mod files now.")
                } else {
                    JobBus.log("Update scan stopped: selected HTML does not contain the expected XCL mod-list markers.")
                }
            }
        }
    }
    // New game HTML -> brand-new modded file (the previous modded HTML is left untouched).
    var pendingNewGame by remember { mutableStateOf<Uri?>(null) }
    val createNewModded = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { out ->
        val p = profile
        val g = pendingNewGame
        pendingNewGame = null
        if (out != null && p != null && g != null) {
            if (out.toString() == p.outputUri) {
                JobBus.log("Choose a different output filename. The existing modded HTML cannot be used as the new-file destination.")
                return@rememberLauncherForActivityResult
            }
            try {
                contentResolver.takePersistableUriPermission(
                    out,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: Throwable) {
            }
            val name = displayName(g)
            JobBus.log("New modded file: ${displayName(out)} (previous modded HTML kept). Rebuilding with the saved mods from $name. The saved setup will switch only after success.")
            beginUpdate(emptyList(), rebuildOnly = true, gameOverride = g to name, outputOverride = out)
        } else {
            JobBus.log("No new file was created; nothing changed.")
        }
    }
    val pickNewGameForNewFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && profile != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Throwable) {
            }
            pendingNewGame = uri
            val base = displayName(uri).substringBeforeLast('.', displayName(uri))
            createNewModded.launch("${base}_modded.html")
        }
    }

    // Safe update output: always write the rebuilt game to a new HTML file.
    // The currently installed modded HTML is never selected as the destination.
    val createUpdatedOutput = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/html"),
    ) { out ->
        val savedProfile = profile
        if (out != null && savedProfile != null) {
            if (out.toString() == savedProfile.outputUri) {
                JobBus.log("Choose a different output filename. The current modded HTML is protected.")
                return@rememberLauncherForActivityResult
            }
            try {
                contentResolver.takePersistableUriPermission(
                    out,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (_: Throwable) {
            }
            JobBus.log("Safe update destination selected: ${displayName(out)}. The current modded HTML will remain unchanged.")
            beginUpdate(emptyList(), rebuildOnly = true, outputOverride = out)
        } else {
            JobBus.log("Safe update cancelled; the existing modded HTML was not changed.")
        }
    }

    fun requestSafeUpdateOutput() {
        val p = profile ?: return
        if (busy || staging || rollbackBusy) return
        val base = p.gameName.substringBeforeLast('.', p.gameName)
        createUpdatedOutput.launch("${base}_modded-updated.html")
    }

    val canBuild = gameUri != null && gameFolderUri != null && mods.any { it.enabled } && !busy && !rollbackBusy && adding == null
    val totalMb = mods.sumOf { it.file.length() } / (1024 * 1024)
    val enabledCount = mods.count { it.enabled }
    var selectedTab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("XCL Mod Loader", fontWeight = FontWeight.SemiBold)
                        Text(
                            if (busy) jobState.status.ifBlank { "Working…" } else "Patch · install · done",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, shadowElevation = 8.dp) {
                Column(Modifier.padding(16.dp)) {
                    AnimatedVisibility(visible = busy) {
                        Column {
                            val frac = jobState.progress
                            if (frac >= 0f) {
                                LinearProgressIndicator(
                                    progress = { frac },
                                    modifier = Modifier.fillMaxWidth().height(6.dp),
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth().height(6.dp),
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    jobState.status.ifBlank { "Working…" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                )
                                val pctText = if (frac >= 0f) {
                                    val pct = (frac * 100).toInt().coerceIn(0, 100)
                                    if (jobState.progressLabel.isNotBlank()) {
                                        "$pct% · ${jobState.progressLabel}"
                                    } else {
                                        "$pct%"
                                    }
                                } else {
                                    "…"
                                }
                                Text(
                                    pctText,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                    if (selectedTab == 0) {
                    Button(
                        onClick = { requestStartJob() },
                        enabled = canBuild || pendingStart,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(
                            when {
                                busy && jobState.progress >= 0f ->
                                    "${(jobState.progress * 100).toInt().coerceIn(0, 100)}% · ${jobState.status.ifBlank { "Working…" }}"
                                busy -> jobState.status.ifBlank { "Patching…" }
                                pendingStart -> "Allow notifications…"
                                else -> "Patch & install"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                        )
                    }
                    }
                }
            }
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                listOf("Build", "Mods", "Updates", "Tools").forEachIndexed { index, label ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(label, maxLines = 1) },
                    )
                }
            }

            if (selectedTab == 0) {
            // Game
            SectionCard(title = "Game") {
                SelectRow(
                    label = gameName ?: "Game HTML",
                    placeholder = gameName == null,
                    enabled = !busy,
                    onClick = { pickGame.launch(arrayOf("*/*")) },
                )
                Spacer(Modifier.height(8.dp))
                SelectRow(
                    label = gameFolderName ?: "Game folder (assets)",
                    placeholder = gameFolderName == null,
                    enabled = !busy,
                    onClick = { pickGameFolder.launch(null) },
                )
            }

            }

            if (selectedTab == 1) {
            // Mods
            SectionCard(
                title = "Mods",
                trailing = {
                    if (mods.isNotEmpty()) {
                        Text(
                            "$enabledCount/${mods.size} · ${totalMb} MB",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            ) {
                FilledTonalButton(
                    onClick = { pickMods.launch(arrayOf("*/*")) },
                    enabled = !busy && adding == null,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(adding ?: if (profile != null) "Add / Update Mod Files" else if (mods.isEmpty()) "Add mods for new game" else "Add more mods")
                }

                if (mods.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    mods.forEachIndexed { i, mod ->
                        ModRow(
                            mod = mod,
                            index = i,
                            total = mods.size,
                            busy = busy,
                            onToggle = { mod.enabled = it },
                            onMoveUp = { if (i > 0) mods.add(i - 1, mods.removeAt(i)) },
                            onMoveDown = { if (i < mods.lastIndex) mods.add(i + 1, mods.removeAt(i)) },
                            onRemove = { mods.removeAt(i).file.delete() },
                        )
                        if (i < mods.lastIndex) {
                            HorizontalDivider(
                                Modifier.padding(vertical = 2.dp),
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
                            )
                        }
                    }
                    if (mods.size > 1) {
                        Text(
                            "Order: top → bottom",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
                val installedProfile = profile
                SectionCard(title = "Installed Mods · Linked to Saved HTML") {
                    if (installedProfile == null) {
                        Text(
                            "No saved modded HTML is registered yet. Create your first modded game in Build. After that, Add / Update Mod Files will match files against the installed list.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text("${installedProfile.mods.size} registered mod(s) · ${installedProfile.gameName}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        installedProfile.mods.forEach { installed ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(installed.displayName, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val sourceAvailable = store.libraryFileFor(installed).isFile
                                    Text(
                                        when {
                                            sourceAvailable && installed.enabled -> "Enabled · source saved in mod library"
                                            sourceAvailable -> "Disabled · source saved in mod library"
                                            else -> "Source deleted · re-add this mod to rebuild or update"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (sourceAvailable) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                                    )
                                }
                                Text(if (installed.enabled) "ON" else "OFF", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Text(
                            "XCL matches incoming files by stable mod name. Matching files replace the old version; unmatched files are added as new mods. Review the list in Updates before rebuilding.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (selectedTab == 2) {
            // Update modded game
            SectionCard(
                title = "Update Installed Mods",
                trailing = {
                    if (scanning || staging) {
                        Text(
                            if (staging) "Preparing…" else "Checking…",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            ) {
                val p = profile
                if (p == null) {
                    Text(
                        "No saved build profile is linked yet. You can still select stock HTML, scan a previous XCL-modded HTML, inspect its mod list and queue replacement files here. Rebuilding all existing mods requires their saved source files from a successful Patch & Install.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val savedMods = p?.mods.orEmpty()
                val libBytes = remember(p?.updatedAt, rollbackRefresh) { store.librarySize() }
                    val libMb = libBytes / (1024 * 1024)
                    Text(
                        "Follow these steps in order. This is separate from first-time Patch & Install.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Saved mod sources: ${savedMods.size} entries · ${"%.1f".format(libBytes / (1024.0 * 1024.0))} MB",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    OutlinedButton(
                        onClick = { confirmDeleteSavedModSources = true },
                        enabled = !busy && !staging && !rollbackBusy && libBytes > 0L,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Delete all saved mod files & free ${"%.1f".format(libBytes / (1024.0 * 1024.0))} MB") }
                    if (confirmDeleteSavedModSources) {
                        AlertDialog(
                            onDismissRequest = { confirmDeleteSavedModSources = false },
                            title = { Text("Delete all saved mod source files?") },
                            text = {
                                Text(
                                    "This permanently deletes ${savedMods.size} saved mod source entries (${"%.1f".format(libBytes / (1024.0 * 1024.0))} MB). It keeps your installed game HTML, stock HTML reference, saved setup, installed-mod names/versions, last-install log, asset manifest and rollback backup. You will need to add the mod files again before rebuilding or updating the game. This cannot be undone."
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirmDeleteSavedModSources = false
                                    val (freed, deleted) = store.deleteAllSavedModSources()
                                    rollbackRefresh++
                                    profile = store.loadProfile()
                                    JobBus.log("Deleted $deleted saved mod source file(s); freed ~${"%.1f".format(freed / (1024.0 * 1024.0))} MB. Installed HTML, setup, mod-list metadata, log and rollback were preserved. Re-add mod files before rebuilding/updating.")
                                }) { Text("Delete saved mod files", color = MaterialTheme.colorScheme.error) }
                            },
                            dismissButton = {
                                TextButton(onClick = { confirmDeleteSavedModSources = false }) { Text("Cancel") }
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("STEP 1 · STOCK / ORIGINAL HTML", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                    SelectRow(
                        label = updateStockHtml?.let { displayName(it) } ?: "Select stock/original X-Change Life HTML",
                        placeholder = updateStockHtml == null,
                        enabled = !busy && !staging,
                        onClick = { pickUpdateStockHtml.launch(arrayOf("text/html", "text/*", "application/octet-stream", "*/*")) },
                    )
                    Spacer(Modifier.height(8.dp))
                    Text("STEP 2 · PREVIOUS MODDED HTML", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                    SelectRow(
                        label = updateModdedHtml?.let { displayName(it) } ?: "Select previously modded HTML",
                        placeholder = updateModdedHtml == null,
                        enabled = !busy && !staging && updateStockHtml != null,
                        onClick = { pickUpdateModdedHtml.launch(arrayOf("text/html", "text/*", "application/octet-stream", "*/*")) },
                    )
                    updateModdedScanSummary?.let { summary ->
                        Text(
                            summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (updateModdedHtmlVerified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 5.dp),
                        )
                    }
                    if (updateModdedHtmlVerified) {
                        Text("OLD MOD LIST · FROM LAST SUCCESSFUL PATCH & INSTALL", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                        if (updateEmbeddedMods.isNotEmpty()) {
                            updateEmbeddedMods.forEach { embeddedName ->
                                Text("• $embeddedName", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (savedMods.isNotEmpty()) {
                            Text("The HTML contains the XCL marker, but no readable mod names were extracted. Showing the saved last-install registry:", style = MaterialTheme.typography.labelSmall)
                            savedMods.forEach { oldMod ->
                                Text("• ${oldMod.displayName}  ${if (oldMod.enabled) "[ON]" else "[OFF]"}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        } else {
                            Text("No saved mods in the last installation log.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(
                        "STEP 3 · ADD NEW / UPDATED MODS",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    if (pendingAddUpdates.isNotEmpty()) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("New mod files ready to match", fontWeight = FontWeight.SemiBold)
                                pendingAddUpdates.forEach { (_, fileName) ->
                                    val old = savedMods.firstOrNull { it.slot == ModMatcher.slotKey(fileName) }
                                    Text(
                                        if (old != null) "Replace ${old.displayName} → $fileName" else "Add new mod: $fileName",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Button(
                                    onClick = { requestModUpdateOutput(emptyList(), pendingAddUpdates) },
                                    enabled = profile != null && !busy && !staging && !rollbackBusy && updateModdedHtmlVerified && updateStockHtml != null,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("Replace Old Mods & Install New HTML") }
                                TextButton(onClick = { pendingAddUpdates = emptyList() }, enabled = !busy && !staging) {
                                    Text("Clear queued files")
                                }
                                Text("The existing modded HTML is kept unchanged.", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    val cacheBytes = remember(rollbackRefresh) { CacheCleaner.temporaryCacheSize(this@ModLoaderScreen) }
                    val cacheMb = "%.1f".format(cacheBytes / (1024.0 * 1024.0))
                    val folderLabel = remember(p?.updatesFolderUri) {
                        p?.updatesFolderUri?.let { DocumentFile.fromTreeUri(this@ModLoaderScreen, Uri.parse(it))?.name }
                    }
                    Text(
                        "Last Patch & Install: ${p?.gameName ?: "No saved game profile"} · ${savedMods.count { it.enabled }} mod(s) saved · ${libMb} MB",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "The last successful Patch & Install saved a mod-list log. Select stock HTML, then the old modded HTML; XCL scans its embedded mod-list markers before matching replacements.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    SelectRow(
                        label = folderLabel ?: "Mod updates folder (watched)",
                        placeholder = folderLabel == null,
                        enabled = !busy,
                        onClick = { pickUpdatesFolder.launch(null) },
                    )
                    if (detected.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        detected.forEach { u ->
                            Text(
                                "• ${u.oldName} → ${u.newName}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { requestModUpdateOutput(detected, emptyList()) },
                            enabled = profile != null && !busy && !staging && updateModdedHtmlVerified && updateStockHtml != null,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("Replace Old Mods & Install New HTML (${detected.size})") }
                    } else if (p?.updatesFolderUri != null && !scanning) {
                        Text(
                            "No newer mod files found in that folder.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = { manualScanRequested = true; resumeTick++ },
                            enabled = !busy && p?.updatesFolderUri != null,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) { Text("Check for Mod Updates") }
                        FilledTonalButton(
                            onClick = { pickUpdateFiles.launch(arrayOf("*/*")) },
                            enabled = profile != null && !busy && !staging && updateModdedHtmlVerified && updateStockHtml != null,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) { Text("Choose Updated Mod Files") }
                    }
                    ToggleRow(
                        label = "Automatically check for newer mod files when the app opens",
                        checked = autoApply,
                        enabled = !busy,
                        onChange = { autoApply = it; updateSettings.autoApply = it },
                    )
                    ToggleRow(
                        label = if (allFiles) "Direct file mode: write straight to the game folder (fastest)"
                        else "Direct file mode (fastest): needs “All files access”. Turn on, then allow it in the screen that opens.",
                        checked = directAccess,
                        enabled = !busy,
                        onChange = { on ->
                            directAccess = on
                            updateSettings.directAccess = on
                            if (on && !PatchWorker.hasAllFilesAccess() && Build.VERSION.SDK_INT >= 30) {
                                try {
                                    startActivity(
                                        android.content.Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:$packageName"),
                                        ),
                                    )
                                } catch (_: Throwable) {
                                    try {
                                        startActivity(android.content.Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                    } catch (_: Throwable) {
                                        JobBus.log("Open Settings > Apps > XCL Mod Loader > Permissions > All files access and allow it.")
                                    }
                                }
                            }
                        },
                    )
                    ToggleRow(
                        label = "Faster: copy 4 files at the same time (turn off if the phone gets hot or unstable)",
                        checked = parallelCopy,
                        enabled = !busy,
                        onChange = { parallelCopy = it; updateSettings.parallelCopy = it },
                    )
                    ToggleRow(
                        label = "Faster: skip files already installed with the same size (turn off to rewrite every file)",
                        checked = skipUnchanged,
                        enabled = !busy,
                        onChange = { skipUnchanged = it; updateSettings.skipUnchanged = it },
                    )
                    ToggleRow(
                        label = "Remove files an old mod version installed but the new one doesn't (backed up first)",
                        checked = removeStale,
                        enabled = !busy,
                        onChange = { removeStale = it; updateSettings.removeStale = it },
                    )
                    TextButton(
                        onClick = {
                            val freed = CacheCleaner.clearTemporaryCache(this@ModLoaderScreen) { JobBus.log(it) }
                            JobBus.log("Temporary cache cleared; freed ~${"%.1f".format(freed / (1024.0 * 1024.0))} MB. Saved setup, installed mods, mod library and rollback were preserved.")
                            rollbackRefresh++
                        },
                        enabled = !busy && !staging && !rollbackBusy,
                    ) { Text("Clear temporary cache & free up to ${cacheMb} MB") }
                }
            }
                SectionCard(title = "Update X-Change Life Game") {
                    Text(
                        "Use this only when you downloaded a newer original X-Change Life HTML. Your saved mod versions are applied to the new game file. This does not update mod files.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(
                        onClick = { pickNewGameForNewFile.launch(arrayOf("*/*")) },
                        enabled = profile != null && !busy && !staging,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Select New Game HTML & Create Updated Copy") }
                    OutlinedButton(
                        onClick = { requestSafeUpdateOutput() },
                        enabled = profile != null && !busy && !staging && !rollbackBusy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Rebuild Current Game & Mods as New HTML") }
            }

            if (selectedTab == 3) {
            // Temporary rollback manager — private app storage, no root required.
            SectionCard(
                title = "Temporary rollback manager",
                trailing = {
                    TextButton(onClick = { rollbackRefresh++ }, enabled = !busy && !rollbackBusy) {
                        Text("Refresh")
                    }
                },
            ) {
                val hasRollback = remember(rollbackRefresh, busy) { rollbackFile.isFile && rollbackFile.length() > 0L }
                val rollbackSize = remember(rollbackRefresh, busy) { if (hasRollback) rollbackFile.length() else 0L }
                val rollbackDate = remember(rollbackRefresh, busy) {
                    if (hasRollback) SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(rollbackFile.lastModified()))
                    else "—"
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (hasRollback) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Text(
                            if (hasRollback) "AVAILABLE" else "EMPTY",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (hasRollback) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        if (hasRollback) "A previous patched HTML is ready for recovery." else "No temporary rollback copy is currently stored.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (hasRollback) {
                    Spacer(Modifier.height(8.dp))
                    Text("File: output_prev.html", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("Size: ${String.format(Locale.getDefault(), "%.2f", rollbackSize / (1024.0 * 1024.0))} MB", style = MaterialTheme.typography.bodySmall)
                    Text("Created/modified: $rollbackDate", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Private location: Android app storage /files/setup/output_prev.html. Android hides this folder from normal file managers; manage the file here instead.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = { confirmRollbackRestore = true },
                        enabled = !busy && !rollbackBusy && profile != null,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) { Text("Restore previous patched HTML") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = { exportRollback.launch("XCL-rollback-${System.currentTimeMillis()}.html") },
                            enabled = !busy && !rollbackBusy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) { Text("Export copy") }
                        OutlinedButton(
                            onClick = { confirmRollbackDelete = true },
                            enabled = !busy && !rollbackBusy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                        ) { Text("Delete temporary file") }
                    }
                }
                Text(
                    "This is a recovery copy of the patched HTML only, not a full game or asset backup. It is normally cleared after a successful rebuild.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }

            if (confirmRollbackRestore) {
                AlertDialog(
                    onDismissRequest = { confirmRollbackRestore = false },
                    title = { Text("Restore previous HTML?") },
                    text = { Text("This overwrites the currently selected patched HTML with output_prev.html. Export a copy first if you may need the current version.") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmRollbackRestore = false
                            val output = profile?.outputUri?.let(Uri::parse)
                            if (output == null) {
                                JobBus.log("Rollback restore unavailable: no saved output HTML location.")
                            } else {
                                scope.launch {
                                    rollbackBusy = true
                                    try {
                                        withContext(Dispatchers.IO) {
                                            require(rollbackFile.isFile && rollbackFile.length() > 0L) { "Temporary rollback file is missing or empty." }
                                            UpdateEngine.restoreOutput(this@ModLoaderScreen, store, output)
                                        }
                                        JobBus.log("Previous patched HTML restored successfully. The rollback copy was retained.")
                                    } catch (e: Throwable) {
                                        JobBus.log("Rollback restore failed: ${e::class.simpleName}: ${e.message}")
                                    } finally {
                                        rollbackBusy = false
                                        rollbackRefresh++
                                    }
                                }
                            }
                        }) { Text("Restore") }
                    },
                    dismissButton = { TextButton(onClick = { confirmRollbackRestore = false }) { Text("Cancel") } },
                )
            }
            if (confirmRollbackDelete) {
                AlertDialog(
                    onDismissRequest = { confirmRollbackDelete = false },
                    title = { Text("Delete temporary rollback file?") },
                    text = { Text("This permanently deletes output_prev.html from XCL's private storage. You will lose this recovery point.") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmRollbackDelete = false
                            if (rollbackFile.delete()) JobBus.log("Temporary rollback file deleted.")
                            else JobBus.log("Could not delete the temporary rollback file.")
                            rollbackRefresh++
                        }) { Text("Delete") }
                    },
                    dismissButton = { TextButton(onClick = { confirmRollbackDelete = false }) { Text("Cancel") } },
                )
            }

            // Log
            SectionCard(
                title = "Log",
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = { exportInstallReport.launch("XCL-install-report.txt") },
                            enabled = !rollbackBusy && installReportFile.isFile,
                        ) { Text("Export") }
                        TextButton(onClick = { logExpanded = !logExpanded }) {
                            Text(if (logExpanded) "Hide" else "Show")
                        }
                    }
                },
            ) {
                AnimatedVisibility(visible = logExpanded, enter = fadeIn(), exit = fadeOut()) {
                    val listState = rememberLazyListState()
                    LaunchedEffect(log.size) {
                        if (log.isNotEmpty()) listState.animateScrollToItem(log.lastIndex.coerceAtLeast(0))
                    }
                    if (log.isEmpty()) {
                        Text(
                            "Ready. Pick game, folder, and mods — then Patch & install.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            items(log.size) { idx ->
                                Text(
                                    log[idx],
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 14.sp,
                                )
                            }
                        }
                    }
                }
            }

            }

            Text(
                "Use Build to create a game, Mods to manage files, Updates to replace versions, and Tools for recovery and logs.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                trailing?.invoke()
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun SelectRow(
    label: String,
    placeholder: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(
            text = label,
            modifier = Modifier.fillMaxWidth(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (placeholder) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun ModRow(
    mod: ModItem,
    index: Int,
    total: Int,
    busy: Boolean,
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = mod.enabled,
            onCheckedChange = onToggle,
            enabled = !busy,
        )
        Column(Modifier.weight(1f)) {
            Text(
                mod.fileName,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "${mod.file.length() / 1024} KB",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onMoveUp, enabled = !busy && index > 0, contentPadding = PaddingValues(4.dp)) {
            Text("↑")
        }
        TextButton(onClick = onMoveDown, enabled = !busy && index < total - 1, contentPadding = PaddingValues(4.dp)) {
            Text("↓")
        }
        TextButton(onClick = onRemove, enabled = !busy, contentPadding = PaddingValues(4.dp)) {
            Text("✕")
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
