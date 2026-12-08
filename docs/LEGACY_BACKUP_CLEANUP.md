# Legacy XCL_Backups cleanup

On the first launch after this update, XCL checks the previously selected game folder and removes directories named `XCL_Backups` (case-insensitive), including their contents. It does not scan the whole phone or unrelated folders. The migration runs once after a successful scan and writes a diagnostic report to the app's private files directory as `legacy_backup_cleanup.log`.

If no saved game-folder permission exists, cleanup is deferred; select the game folder again and run the cleanup migration in a future build. Automatic creation of new persistent phone/game-folder backups remains disabled. Private temporary rollback files used for failed updates are separate and are not deleted by this migration.

**Warning:** deleting these folders is irreversible. Any original game files stored only in old backup folders will no longer be recoverable from those backups.
