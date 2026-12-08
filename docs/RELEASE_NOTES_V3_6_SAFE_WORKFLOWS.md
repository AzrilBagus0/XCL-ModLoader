# XCL Mod Loader 3.6.0 — Safe Create / Update Workflows

## Added
- Main Game card now has separate **Create New Modded Game** and **Update Existing Modded Game (save new file)** actions.
- Safe update prompts for a distinct HTML destination and rebuilds from the saved original game plus saved mod set.
- All other update jobs now automatically create a uniquely named sibling HTML in the saved game folder when no explicit destination is supplied.
- Existing modded HTML is protected from accidental selection as an update destination. Mod assets continue to use the selected shared game folder, so matching asset paths may be refreshed.
- Failed new outputs are removed best-effort; profile commit is verified and prior profile restoration is attempted on failure.

## Preserved
- Existing patch/install pipeline and mod ordering.
- Saved mod library and watched update folder.
- Manual mod replacement, game HTML selection, rebuild, compatibility checks, asset manifest, stale-asset controls, direct-file mode, progress reporting, reports, and rollback manager.

## Notes
- Updates switch the saved profile to the new output only after a successful rebuild.
- Android document providers may refuse deletion of a failed new document; in that case the log reports that the incomplete file could not be removed.
- Build verification could not be completed in this environment because Gradle 8.9 could not be downloaded (network DNS unavailable).
