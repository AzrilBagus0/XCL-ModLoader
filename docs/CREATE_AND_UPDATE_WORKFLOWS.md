# X-Change Life: Clear Game and Mod Update Workflows

## 1. Create a modded game

In **Game**, select the original X-Change Life HTML and its game assets folder, add the mods you want, then tap **Create New Modded Game** (or **Patch & install**).

## 2. Update the X-Change Life game version

Use this only after downloading a newer version of the actual game HTML. In the saved update setup, choose **Select New Game HTML**, then rebuild using the saved mods. The action **Update X-Change Life Game → Save as New HTML** creates a separate output. The existing modded HTML is not used as the destination.

## 3. Update installed mods

Use **Update Installed Mods** when the game version is staying the same and you have newer mod files. Choose a watched updates folder or select replacement mod files, check for updates, then apply the replacements. This workflow should not be used to select a newer game HTML.

## 4. Manage installed mods

The Mods section remains the place to add, enable, disable, reorder, and remove mod files.

## Preservation behavior

- Game-version updates and mod updates are presented as separate actions.
- Updated game HTML is written to a separate output file; the existing modded HTML remains unchanged.
- The saved setup and mod list are retained after a successful update.
- Existing advanced controls, watched-folder scanning, manual mod replacement, compatibility checks, progress reporting, reports, and rollback remain available.

## Build note

This source archive is based on XCL-ModLoader 3.6.0 Safe Workflows. Validate the Android build and test both update paths on-device before publishing a release.
