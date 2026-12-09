# Lightweight text mods (.txt)

XCL Mod Loader accepts plain UTF-8 `.txt` files as lightweight mod sources. They are read directly and do not need to be wrapped in ZIP/XCL containers. The game output remains HTML.

## Recommended header

```text
XCL-MOD-TXT/1
NAME=Example Mod
VERSION=1.2.0
AUTHOR=Your Name
TYPE=js

// JavaScript mod source starts here
console.log("Example mod loaded");
```

Supported `TYPE` values are `js` and `twee`. For `TYPE=twee`, put Twee passages after the blank line. A `.txt` file without a header is auto-detected as Twee when it contains lines beginning with `:: `; otherwise it is treated as JavaScript. A `.twee` file is always treated as Twee.

## Twee example

```text
XCL-MOD-TXT/1
NAME=Example Passage Mod
VERSION=1.0
AUTHOR=Your Name
TYPE=twee

:: Example Passage
This is a new passage.
```

## Installed-mod registry

The loader stores its installed-mod registry as `installed-mods.txt` in private app storage. For migration compatibility, the file contains UTF-8 JSON text, not a binary database. The asset manifest is stored separately as `assets.txt`. Older `profile.json` files are read and migrated when the new text registry is next saved.

## Update behavior

A mod's stable slot is derived from its filename after removing common version suffixes. Selecting a newer file for the same slot replaces that mod in the saved setup; other installed mods remain enabled/disabled as before. The normal **Update Existing Modded Game** action rebuilds and updates the registered installed HTML in-place after verifying a rollback copy. **Create Updated Copy (Save As)** remains available when a separate HTML is preferred. The in-game **View Installed Mods** passage lists the current mod name, version, and author after the rebuilt HTML is installed.
