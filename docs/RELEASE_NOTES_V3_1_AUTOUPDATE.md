# v3.1 Auto-Update

Added on top of V3 Background:
- Saved setup + private mod library after each successful Patch & install.
- Watched mod-updates folder, newer-version detection, optional auto-update at app open.
- One-tap rebuild from the original HTML with automatic restore on failure.
- New game HTML / Rebuild now / Pick update files.
- Per-mod asset manifest and stale-asset removal (backed up first; originals restored).
- Foreground-service update job (same quiet notification behaviour as patching).
- Unit tests: ModMatcherTest, AssetManifestTest.

Existing patcher, MainActivity layout and backup helpers are unchanged apart from: `copyModAssets` now takes
an optional tracker/snapshot name, the game file keeps read access between runs, and files this loader already
installed are no longer re-backed-up on every run.

Not compiled or run in this environment: build with GitHub Actions or Android Studio and test on a copy of the game.
