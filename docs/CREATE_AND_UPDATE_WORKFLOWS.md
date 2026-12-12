# XCL Mod Loader: Separate Build, Mods, Updates, and Tools

The 3.7.0 main screen is split into four tabs so each task has one clear place.

## 1. Build

Use **Build** for the first modded game setup. Select the original X-Change Life HTML and the game's asset folder. Then open **Mods** to add the mods for the first build and return to **Build** to tap **Patch & install**.

## 2. Mods

Use **Mods** to add mod files and view the list registered to the saved modded HTML. This tab is available before and after the first build; it is not locked by the Build tab.

- Before a saved setup exists, **Add mods for new game** stages files for the first build.
- After a saved setup exists, **Add / Update Mod Files** automatically compares selected file names against the saved installed-mod registry.
- A matching stable mod name is treated as a replacement candidate.
- A file with no matching installed mod is treated as a new mod.
- The selected files are queued for review in **Updates**; the app does not silently overwrite the current HTML.

The installed list is the XCL saved registry linked to the selected modded HTML. It can reliably identify mods managed by this XCL installation. Arbitrary mods embedded by another tool cannot be reconstructed from HTML alone if their original files and metadata are unavailable.

## 3. Updates

This tab is available before and after the first build. Without a saved profile, you can still select stock HTML, select and scan a previous XCL-modded HTML, inspect any embedded mod names, and queue new mod files. The final rebuild action requires the saved installation manifest and private source library so the loader can preserve all previously managed mods; the app explains this prerequisite rather than hiding or locking the tab.

This tab separates two different update jobs into separate cards.

### Update Installed Mods

Use this when the X-Change Life game version stays the same. This is a separate workflow from the first-time **Patch & install** process. Follow the required order:

1. Select the **stock/original X-Change Life HTML**.
2. Select the **previous XCL-modded HTML** created by the last successful Patch & install.
3. XCL scans the previous HTML for the `__mods__` passage and `(MODDED)` marker, then reads the embedded mod names. It also loads the exact source-file list from `files/reports/latest-mod-list.txt`, generated after the last successful install.
4. Review the old mod list shown in the Updates tab and in the Log.
5. Select the new or updated mod files. XCL compares their stable names with the saved old-mod registry.
6. Matching mod identity = replace the old source file; no match = add a new mod. Older named versions are skipped rather than silently downgrading.
7. Tap **Replace Old Mods & Install New HTML**, choose a new output filename, and let XCL rebuild from the selected stock HTML plus the complete updated mod collection.

The selected previous modded HTML is inspected for confirmation; it is not used as the rebuild base. The selected stock HTML is the rebuild base, preventing old embedded mod code from being applied twice. The previous modded HTML remains untouched as a backup/reference. The saved registry and mod library change only after a successful rebuild.

The last successful first-time **Patch & install** writes a readable mod list to `files/reports/latest-mod-list.txt`, appends the list to `latest-install-report.txt`, and prints every saved mod, ID, version, and enabled state at the end of the in-app Log.

### Update X-Change Life Game

Use this only after downloading a newer original X-Change Life HTML. Select that new game HTML and create an updated copy. XCL reapplies the saved mod set to the newer game version. This does not update mod files.

## 4. Tools

Use **Tools** for rollback recovery, export, install reports, and logs. This tab remains navigable independently of whether a saved build profile exists; actions that need a previous installation explain their prerequisite. The temporary cache cleanup action preserves the saved setup, installed-mod registry, mod library, game HTML, and rollback data.

## Safety and preservation

- Game-version updates and mod-version updates are separate actions.
- Mod update candidates are reviewed before rebuilding.
- Updated HTML is written to a separate output file; the previous modded HTML remains untouched.
- The saved setup and installed mod library are updated only after a successful rebuild.
- A lower version identified by the filename is not silently installed as an update.

### Delete saved mod source files (storage cleanup)

The Updates tab displays the actual size of the private saved mod library and offers a separate **Delete all saved mod files** action. It requires confirmation and deletes only files inside the app-private `files/setup/library` directory. It preserves the saved setup profile, installed-mod registry entries, stock and modded HTML references, latest mod-list log, asset manifest, and rollback backup. The installed-mod entries remain visible but are marked **Source deleted**; re-import those mod files before rebuilding or updating. This is intentionally different from **Clear temporary cache**, which only removes disposable staging data. Deleting saved mod sources is permanent and does not delete the game HTML.
