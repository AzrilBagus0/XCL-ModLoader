# Create New Modded Game and Update Existing Modded Game

## Main Game section

The Game card exposes two separate workflows:

- **Create New Modded Game** uses the selected original HTML, game folder, and enabled mod list. It writes a new `*-modded.html` output and stores the setup for future updates.
- **Update Existing Modded Game (save new file)** rebuilds the saved setup and asks for a new output HTML destination.

## Preservation guarantees

- Every update creates a separate HTML output by default. If the user does not choose a destination, the update engine creates a uniquely named sibling HTML in the saved game folder.
- The currently installed modded HTML is not opened for writing and remains unchanged. Mod assets are still installed into the selected shared game folder, so asset files with matching paths may be updated; the guarantee is for the old HTML file, not a full duplicate of every game asset.
- The engine rejects a destination URI that resolves to the currently saved modded HTML.
- If rebuilding the new output fails, the incomplete new output is removed where the Android document provider permits.
- The saved profile is committed only after the rebuild succeeds. If profile persistence fails, the prior profile is restored best-effort and the failed new output is removed best-effort.
- The single rollback snapshot is associated with the profile's current output. After successfully switching the profile to a different output, an older rollback snapshot is cleared so it cannot accidentally be restored over the wrong HTML.

## Existing advanced update controls

Watched-folder scanning, manual mod replacement, game HTML selection, rebuild, compatibility checks, stale asset handling, direct file mode, progress reporting, reports, and rollback remain available. Their update jobs also use a separate output automatically, preserving the previous modded HTML. Use the safe-update button in the Game card to select the output location manually.

## Build

Release version: `3.6.0-safe-workflows` (versionCode 10).
