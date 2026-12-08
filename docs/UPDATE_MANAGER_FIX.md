# Update manager reliability fixes

## What changed

- A successful first Patch & install now verifies that `profile.json` can be read back and that every saved mod-library copy exists and is non-empty.
- The final log explicitly prints `SETUP SAVED AND VERIFIED` and one `SAVED MOD` entry per saved mod. If persistence fails, the exact exception is logged.
- The Update modded game empty state now explains how to create the initial saved setup and what log line to look for.
- Replacing the source game HTML and creating a new modded HTML file now use temporary URI overrides. The saved profile is switched to the new HTML only after patching and asset installation succeed.
- If a rebuild fails, the prior profile remains selected. The existing output rollback continues to restore the previous patched HTML.

## First-time setup

1. Install an APK built from this updated project.
2. Select the original game HTML and the game's asset folder.
3. Add the mod files and run Patch & install.
4. Open the Log and confirm `SETUP SAVED AND VERIFIED` plus the `SAVED MOD` entries.
5. Use Pick update files or the watched updates folder for newer mod versions.
6. Use New game HTML to rebuild the existing modded HTML, or New game HTML → save as new modded file to create a separate output while preserving the previous output.

If the setup card still says no saved setup, the installed APK is not successfully saving the profile. Share the lines beginning `Could not save setup for updates` or the last lines of the log.

## Build verification

The Gradle wrapper could not download Gradle 8.9 in the build environment because `services.gradle.org` was unreachable. The project therefore still requires a successful Gradle build and Android runtime test before release.
