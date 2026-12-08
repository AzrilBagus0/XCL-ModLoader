# v3.2 Auto-Update + Progress

Merge of V3.1 Auto-Update and V3 Background (progress bar):
- Determinate progress bar (percent + "done / total" assets) in the app and in the notification.
- Progress is reported for both Patch & install and the one-tap Update modded game job.
- Everything from v3.1 is kept: saved setup, watched updates folder, auto-update, rebuild, stale-asset cleanup.

Not compiled in the authoring environment: build with GitHub Actions or Android Studio and test on a copy of the game.

## v3.2.1 safe copy
- Each asset is written to a temporary name and only replaces the old file after it was written completely. A failed entry no longer leaves an empty/partial file or deletes the original.
- If the archive index (central directory) is wrong or unreadable, failed entries are retried with a sequential scan that ignores the index.
- Per-mod summary in the log: copied / recovered / skipped / failed, failure reasons, first 15 failed files, and a clear "archive data is damaged" message when the data itself is cut off.
- Adding a mod (or an update file) now checks free space and verifies the cached copy is the same size as the original.

## New game version -> new modded HTML
- "New game HTML" rebuilds the modded game from a newer, unmodded game HTML and replaces the old modded HTML
  (old one is backed up and restored automatically if the rebuild fails).
- "New game HTML -> save as new modded file" does the same but writes a brand-new modded HTML and leaves the
  previous modded HTML untouched. Pick the game folder when asked where to save, so assets and HTML stay together.
- Both use the setup saved by the last successful Patch & install (game, mods, folder).

## v3.3 Faster install
- Each game folder is listed once and files are created/renamed/deleted by document id, instead of searching the
  folder again for every file (the main cause of slowness with thousands of files).
- New files are written directly under their final name (no temp file + rename); replacing an existing file still
  uses a temp file so a failed entry never destroys the original.
- Larger copy buffer (512 KB).
- Optional "Faster" switch (on by default): a file this loader already installed earlier, with the same size as the
  new one, is left as is. Files never installed by this loader are always written and backed up first. Turn the
  switch off to rewrite every file.

## v3.4 Parallel copy
- Optional "copy 4 files at the same time" switch (on by default). Folder index, tracker, counters and log are
  accessed under one lock; only the data streaming runs in parallel. Files that appear twice in one archive are
  still written in archive order (last wins).
- Progress updates are throttled (about 5 per second) so the UI and notification do less work.
- Turn the switch off if the phone gets hot or unstable.

## v3.5 Direct file mode (optional)
- New optional switch "Direct file mode". When Android's "All files access" permission is granted and the game
  folder is writable directly, assets are written with plain file access instead of the Storage Access Framework.
  This avoids the per-call overhead of the file picker method and is usually much faster.
- If the permission is missing, the folder can't be resolved, or it isn't directly writable (for example inside
  Android/data), the loader logs why and silently uses the standard method.
- Backups of replaced files go to the same XCL_Backups/<snapshot> folder in both modes.
- New permission in the manifest: MANAGE_EXTERNAL_STORAGE (only used for this switch).
