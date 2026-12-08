# Update manager (v3.1)

## Why rebuild instead of patching again
Patching injects mod code into the game HTML. Running it over an already-patched file stacks old and new code.
The update flow always starts from the **original** game HTML and applies the saved mod list.

## Flow of one update
1. Access checks: original game file, patched output file, game folder.
2. Mod list = saved setup with replaced/added mods swapped in (saved copies for the rest).
3. Copy the current patched HTML to the app's private storage (undo copy).
4. Patch original HTML + enabled mods into the output file.
5. Install mod assets (files already installed by this loader are not backed up again).
6. Remove or restore stale assets (optional), save the asset manifest.
7. Save the new setup, keep the new mod copies, delete the undo copy.
Any failure in steps 4-5 restores the previous patched HTML.

## Matching rules
- Slot key: file name without extension, version tokens (`v1.2`, `1.2.3-beta`, `v2`), copy markers `(1)` and
  cache prefixes removed, lower-cased, letters/digits only.
- Update = newer version in the name, or (same/unknown version) file modified after the last install.
- Older versions are ignored.

## Stored data (private app storage: `files/setup/`)
`profile.json` (setup), `assets.txt` (per-mod installed files and where the original is backed up), `library/` (mod copies).

## Limits
No internet, no background watcher. Checks run when the app opens/resumes or on *Check now*.
