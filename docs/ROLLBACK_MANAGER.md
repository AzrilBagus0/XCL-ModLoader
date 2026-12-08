# Temporary Rollback Manager

The app includes a **Temporary rollback manager** section in its main screen. It manages the current `output_prev.html` recovery copy without requiring root access or a third-party file manager.

## Stored location

The file is stored in Android app-private storage at:

`/data/user/0/life.xchange.modloader/files/setup/output_prev.html`

Android normally prevents file managers from browsing this directory. The app screen provides the supported management actions.

## Available actions

- **Refresh**: rechecks whether a non-empty rollback file exists and refreshes its size and modified timestamp.
- **Restore previous patched HTML**: copies the rollback HTML over the saved patched-output URI. The action requires confirmation and is disabled while a patch/update is running. The rollback file is retained after restore.
- **Export copy**: uses Android's document picker so the user can save a separate HTML copy to Downloads or another chosen location.
- **Delete temporary file**: removes only `output_prev.html` after confirmation.

## Safety and limitations

- This is a copy of the patched HTML only. It is not a full game backup and does not contain all game assets.
- Restore overwrites the currently saved patched HTML. Export first if the current output may be needed.
- The rollback file is normally removed after a successful rebuild and may be retained after a failed restore for manual recovery.
- The screen does not require root and does not expose the app-private directory to other apps.
- The UI blocks rollback actions while the patch/update job is busy.
