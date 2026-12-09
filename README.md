# XCL Mod Loader for Android — v3.5 Direct file mode + parallel copy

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

## Update modded game (v3.1)

The patcher rewrites the game HTML, so a modded file must never be patched a second time. This version
automates the safe way: **rebuild from the original game HTML plus the saved mod set**.

After every successful *Patch & install* the app saves your setup (original game file, game folder, output
file, mod order) and keeps a private copy of each mod. The **Update modded game** card then offers:

- **Mod updates folder (watched):** pick the folder you download mods into. When the app opens (or you tap
  *Check now*) it looks for files that match a saved mod and are newer (higher version in the file name, or
  modified after the last install). *Update modded game* swaps them in and rebuilds.
- **Direct file mode switch (fastest):** turn it on and allow “All files access”; assets are then written straight to the game folder. Falls back to the normal method if that isn't possible.
- **Parallel copy switch:** copies 4 files at the same time (on by default; turn off if the phone gets hot or unstable).
- **Faster switch:** skips files this loader already installed with the same size (on by default; turn off to rewrite everything).
- **Auto-update switch:** starts that rebuild by itself when a newer file is found at app open. Off by default.
  It does not run while the app is closed — there is no internet or background watcher.
- **Pick update files:** choose new mod files by hand. Files that match a saved mod replace it; others are added.
- **New game HTML:** pick a new original game file; the saved mods are re-applied to it.
- **New game HTML → save as new modded file (optional):** pick the new unmodded game HTML and a name for the new output; the saved mods are applied to it and written as a brand-new modded HTML. The previous modded HTML is left untouched.
- **Rebuild now:** re-run with the saved setup unchanged.

Safety:
- The current patched HTML is copied temporarily into app-private storage and restored automatically if the rebuild fails; this temporary file is deleted after a successful update.
- Assets are tracked per mod. Files an old mod version installed that the new one no longer ships are backed up
  into `XCL_Backups/<time>` and deleted — or, if the mod had overwritten an original game file, the original is
  restored. Switch this off with *Remove files an old mod version installed…*.
- Only files this loader installed are ever removed. Assets installed before v3.1 are not tracked.
- Matching is by file name (version numbers and copy markers are ignored). Renamed mods are treated as new.
- Saved mod copies use phone storage; *Forget saved setup* frees it.
- Not verified on a device in this build. Run the GitHub Actions build and test with a copy of your game first.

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
4. Add supported `.xcl`, `.zip`, `.twee`, `.js` or `.txt` mods.
5. Arrange mod order and enable the mods to apply.
6. Run the patch/install action.
7. Save the patched HTML inside the selected game folder so relative asset paths resolve.
8. Open the patched HTML using JoiPlay or another compatible environment.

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

- `.txt` is accepted as a lightweight, single-source mod format. Plain text files containing Twine `:: Passage` headers are treated as Twee; other plain `.txt` files are treated as JavaScript.
- For an explicit format, start the file with `XCL-MOD-TXT/1`, add `TYPE=twee` or `TYPE=js`, optional `NAME=`, `VERSION=`, and `AUTHOR=` lines, then a blank line and the source.
- Example:

```text
XCL-MOD-TXT/1
TYPE=twee
NAME=Example Mod
VERSION=1.0
AUTHOR=Mod Author

:: Example Passage
This is a passage.
```

- Saved installed-mod setup is now stored as the readable text file `installed-mods.txt` in the app-private setup directory. It contains JSON-formatted text to preserve safe parsing and migration. Existing `profile.json` installations are still read automatically; the next successful save writes the new `.txt` registry.
- Existing `.xcl` and `.zip` mods remain supported. A `.txt` file is a source-text format, not a container for images/audio/video; use `.xcl` or `.zip` for bundled assets.


## Lightweight text mods and installed-mod registry

- Import simple JavaScript or Twee mods as UTF-8 `.txt` files without ZIP/XCL container overhead.
- Store the installed-mod registry as human-readable `installed-mods.txt` (JSON text for reliable parsing); legacy `profile.json` remains readable.
- Update an existing mod by its stable filename slot, preserving unrelated installed mods.
- The game’s **View Installed Mods** page displays the current mod name, version, and author after rebuild.

See [TEXT_MOD_FORMAT.md](docs/TEXT_MOD_FORMAT.md) and [the example text mod](docs/examples/Example-Mod.txt).
