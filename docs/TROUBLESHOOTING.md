# Troubleshooting

- **Permission denied:** reselect the game folder and grant read/write access in Android's folder picker. Some SD-card/document providers do not support all write operations.
- **Large archive fails:** verify the source is readable and has not been truncated. The loader streams asset data and does not load entire assets into RAM; available storage and provider limits still apply.
- **Missing images/audio:** preserve the archive's relative directory structure and save the patched HTML in the selected game folder.
- **Mod conflict:** disable mods one at a time and rebuild. Later enabled mods overwrite earlier assets at matching paths; the previous file is backed up.
- **Patch error:** export/copy the on-screen operation log and include the exact game version, mod archive, and Android version when reporting it.
- **Rollback:** copy the desired file from `XCL_Backups/<timestamp>/` back to its matching path in the game folder. Do not delete backups until the updated game has been tested.
- **Build failure:** run `./gradlew testDebugUnitTest assembleDebug --stacktrace` with JDK 17 and Android SDK installed.
  
