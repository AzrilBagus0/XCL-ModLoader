# XCL Mod Loader for Android — v3.7.0 Tabbed Update Workflows

Android port of the X-Change Life mod loader. This release is based on the uploaded V2 project and preserves its existing core patcher, UI, Android resources, Gradle wrapper, and storage workflow.

## What's included

### Existing core preserved
- `MainActivity.kt` — existing Compose interface, file selection, mod ordering, asset installation and HTML output workflow.
- `ModPatcher.kt` — existing game HTML patching implementation.
- Existing Gradle configuration, wrapper, manifest, themes, launcher resources and package namespace.

### V3 upgrade modules
- Large-file validation with a configurable 16 GiB safety ceiling.
- Sequential streaming ZIP extraction helper using bounded buffers and ZIP path traversal checks.
- Asset path normalization and validation.
- No persistent game-folder/phone backups are created. A temporary app-private copy of the patched HTML is retained only during an update so a failed rebuild can restore the previous output; it is deleted after success.
- Game and mod update staging helpers.
- Conservative game version detection and version-range compatibility checks.
- Error log and report-export helper classes.
- Coroutine `StateFlow` progress tracker with a live percent bar (app + notification) for patching and updates.
- Update manager and troubleshooting documentation.
- GitHub Actions workflow that runs unit tests before assembling a debug APK.
- **Foreground service for background running**: the patch + asset-install job runs as a `dataSync` foreground service with an ongoing notification. It continues with the screen off, on the lock screen, and after the app is swiped away from Recents. On Android 13+ the app requests the notification permission so progress stays visible.

## Clear four-tab workflow (Build · Mods · Updates · Tools)

The main screen separates tasks into four tabs to reduce confusion:

- **Build:** choose the original X-Change Life HTML and game assets folder. The fixed **Patch & install** action creates the first modded HTML.
- **Mods:** always accessible, including before the first build. Add files for a first build or inspect the installed-mod list when a saved setup exists. Before the first build, added files are staged for that build; after a saved setup exists, incoming files can be matched against its installed-mod registry.
- **Updates:** always accessible, even before a saved setup exists. Select stock/original HTML, then the previous modded HTML; XCL scans its embedded markers and displays any readable mod names. You can queue candidate mod files without a saved profile. To actually rebuild while preserving every existing managed mod, the saved installation manifest and source library from a successful Patch & install must be available. Matching mod identities replace old source files; unmatched files are added. XCL writes a **new HTML file**, leaving the previous modded HTML untouched. A separate **Update X-Change Life Game** card handles a newer stock game version when a saved mod source set is available.
- **Tools:** access rollback recovery, export, install reports, logs, and temporary-cache cleanup.

Matching uses the stable mod filename key (version and copy suffixes are ignored). A lower version detectable in the selected filename is skipped to avoid accidental downgrade. The saved registry is authoritative for mods managed by this XCL installation; arbitrary third-party mods embedded in an HTML cannot be reconstructed if their source files/metadata are unavailable.

The watched folder can be checked automatically when the app opens or manually with **Check for Mod Updates**. Detection never silently overwrites the current HTML: the user reviews the detected files and chooses a new output HTML before rebuilding. After every successful first-time Patch & install, XCL saves `files/reports/latest-mod-list.txt`, appends the installed mod list to the complete install report, and prints the mod names, IDs, versions, and enabled states at the end of the Log.

Safety:
- Mod updates and game-version updates are separate cards in the Updates tab.
- Mod update outputs are written to a new HTML file; the previous modded HTML remains unchanged.
- The saved setup and mod library are committed only after a successful rebuild.
- A temporary rollback copy is used for the selected output when applicable; Tools contains recovery and export actions.
- Assets are tracked per mod. Files an old mod version installed that the new one no longer ships are backed up into `XCL_Backups/<time>` and removed, or the original is restored where tracked. This can be disabled with the stale-asset setting.
- Version detection is best-effort. If a filename has no parseable version, XCL uses the selected file as a replacement candidate and reports errors during processing.

## Important behavior and limitations

- The existing in-app patcher currently has its own random-access/streaming implementation and its own 5 GiB game-file ceiling. The separate `LargeFileHandler` helper has a 16 GiB validation ceiling; this does **not** mean every Android storage provider or every app workflow can process 16 GiB files.
- SAF providers, device free space, filesystem limits and aggressive OEM battery savers can still interrupt very long jobs; keep the notification permission allowed for best results.
- Automatic backups to phone/game-folder storage are disabled. Replacing an existing original game asset is irreversible through XCL unless you keep your own copy elsewhere. Back up important game files manually before installing mods that overwrite originals.
- The update staging classes stage local files; they do not implement an online update service or silently install updates.
- Version detection is best-effort. A missing version is reported as unknown, not compatible.
- The streaming ZIP helper is a reusable utility; it does not replace the existing patcher's own archive-reading path.
- The APK has not been certified against every Android device, game build, archive type or JoiPlay version.

## How to use

1. Build and install the debug APK.
2. Select the original game HTML file.
3. Select the game resource folder using Android's folder picker and grant access.
4. Open **Mods** and add supported `.xcl`, `.zip`, `.twee`, `.js`, or `.txt` mods.
5. Arrange mod order and enable the mods to apply.
6. Return to **Build** and run **Patch & install**.
7. Save the patched HTML inside the selected game folder so relative asset paths resolve.
8. Open the patched HTML using JoiPlay or another compatible environment. For later mod/game updates, use the separate cards in **Updates**.

Archive assets are copied using their archive-relative paths. Later enabled mods can replace files installed by earlier mods when the paths match. Existing destination assets are backed up before replacement where the provider permits it.

## Build

Requirements:
- Android Studio with Android SDK 34
- JDK 17
- Gradle wrapper included in this project (Gradle 8.9)

Run:

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

APK output:

```text
app/build/outputs/apk/debug/app-debug.apk
```

GitHub Actions runs the same unit-test and debug-APK build steps on pushes, pull requests and manual workflow dispatches. Download the APK from the workflow's Artifacts section after a successful run.

## Project status

This ZIP has been structurally checked and its archive integrity verified. The Kotlin string-escape compilation blockers reported in the previous build log have been fixed. A complete Android Gradle build still needs to run in Android Studio or GitHub Actions; do not treat this source ZIP as a verified APK until that workflow succeeds.


## Detailed final installation report

After Patch & install or an asset-install update completes, the Log panel now appends a
complete file-by-file report for each ZIP/XCL mod. It lists:

- `COPIED` — files installed by this run.
- `UNCHANGED` — files already installed with matching tracked size and retained.
- `SKIPPED` — files excluded by path-safety rules or unsupported/protected extensions,
  with the reason.
- `FAILED` — files that could not be installed, with the exception/error reason.

The report is emitted as one multiline log entry so it remains available even when the
ordinary progress log has rotated older progress messages out of its rolling buffer.


## Temporary Rollback Manager

The main screen includes a rollback manager for the app-private `output_prev.html` recovery copy. It shows availability, file size and modified time, and supports confirmed restore, export through Android's document picker, and confirmed deletion. See [docs/ROLLBACK_MANAGER.md](docs/ROLLBACK_MANAGER.md). This is a patched-HTML recovery copy, not a full game or asset backup.

## Lightweight text mods and installed-mod registry

- `.txt` is supported as a lightweight, single-source mod format. Plain text files containing Twine `:: Passage` headers are treated as Twee; other plain `.txt` files are treated as JavaScript.
- For an explicit format, start the file with `XCL-MOD-TXT/1`, add `TYPE=twee` or `TYPE=js`, optional `NAME=`, `VERSION=`, and `AUTHOR=` lines, then a blank line and the source.
- Saved installed-mod setup is stored as readable `installed-mods.txt` text (JSON-formatted for reliable parsing). Existing `profile.json` installations remain readable for migration.
- Existing `.xcl` and `.zip` mods remain supported. A `.txt` file contains source text only; use `.xcl` or `.zip` for bundled images, audio, or video assets.

See [docs/TEXT_MOD_FORMAT.md](docs/TEXT_MOD_FORMAT.md) and [the example text mod](docs/examples/Example-Mod.txt).

### Delete saved mod source files without deleting your setup

The **Updates** tab also has a separate **Delete all saved mod files** action. It removes the private source copies in the app's mod library to reclaim storage, but keeps the installed game HTML, stock-game reference, saved setup, installed-mod names/versions, last-install log, asset manifest, and rollback backup. This action is permanent. After using it, the saved mod list remains visible as metadata, but each mod source must be imported again before that mod can be used for a future rebuild or update. The action requires explicit confirmation.
