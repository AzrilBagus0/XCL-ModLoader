# No phone backups

XCL Mod Loader no longer creates `XCL_Backups` or timestamped backup snapshots in the selected game folder. Existing files are replaced without creating persistent copies. Stale files introduced by mods are deleted when stale; files that overwrote original game assets are kept during stale cleanup because the original cannot be restored without a backup.

For update safety, the previous patched HTML is copied temporarily to the app-private cache during a rebuild and restored if the rebuild fails. That temporary rollback file is deleted after a successful update. It is not exposed as a backup folder in phone storage.

**Important:** If a mod overwrites an original game asset, XCL cannot restore that original after this change. Keep your own copy elsewhere if you may need it.
