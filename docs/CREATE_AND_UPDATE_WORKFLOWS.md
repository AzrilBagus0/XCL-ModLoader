# XCL Mod Loader: Separate Build, Mods, Updates, and Tools

The 3.7.0 main screen is split into four tabs so each task has one clear place.

## 1. Build

Use **Build** for the first modded game setup. Select the original X-Change Life HTML and the game's asset folder. Then open **Mods** to add the mods for the first build and return to **Build** to tap **Patch & install**.

## 2. Mods

Use **Mods** to add mod files and view the list registered to the saved modded HTML.

- Before a saved setup exists, **Add mods for new game** stages files for the first build.
- After a saved setup exists, **Add / Update Mod Files** automatically compares selected file names against the saved installed-mod registry.
- A matching stable mod name is treated as a replacement candidate.
- A file with no matching installed mod is treated as a new mod.
- The selected files are queued for review in **Updates**; the app does not silently overwrite the current HTML.

The installed list is the XCL saved registry linked to the selected modded HTML. It can reliably identify mods managed by this XCL installation. Arbitrary mods embedded by another tool cannot be reconstructed from HTML alone if their original files and metadata are unavailable.

## 3. Updates

This tab separates two different update jobs into separate cards.

### Update Installed Mods

Use this when the X-Change Life game version stays the same. Add/update files from the **Mods** tab, choose updated mod files directly, or select a watched updates folder. XCL matches files to installed mods by stable mod name and version. Matching files replace their previous entry; unmatched files are added as new mods. Clearly older named versions are skipped to prevent accidental downgrades.

After reviewing matches, choose **Apply Matches & Create New Game HTML** or **Replace Mods & Create Updated HTML**. XCL rebuilds from the saved original game HTML and the complete updated mod set, writes to a new HTML file, and leaves the previous modded HTML untouched.

### Update X-Change Life Game

Use this only after downloading a newer original X-Change Life HTML. Select that new game HTML and create an updated copy. XCL reapplies the saved mod set to the newer game version. This does not update mod files.

## 4. Tools

Use **Tools** for rollback recovery, export, install reports, and logs. The temporary cache cleanup action preserves the saved setup, installed-mod registry, mod library, game HTML, and rollback data.

## Safety and preservation

- Game-version updates and mod-version updates are separate actions.
- Mod update candidates are reviewed before rebuilding.
- Updated HTML is written to a separate output file; the previous modded HTML remains untouched.
- The saved setup and installed mod library are updated only after a successful rebuild.
- A lower version identified by the filename is not silently installed as an update.
