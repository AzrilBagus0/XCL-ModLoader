# XCL Mod Loader Android v3 Ultimate — Release Notes

## Based on V2
The V2 project is the source of truth. Existing core files and project configuration were retained.

## Changes in this consolidated build
- Corrected illegal Kotlin string escapes in `CompatibilityChecker.kt` and `VersionDetector.kt` using raw-string regex literals.
- Made compatibility version-number comparison safe for large numeric components.
- Added tests for labelled/bare/prerelease version detection, minimum/maximum compatibility bounds, numeric component comparison and large version segments.
- Added path-safety tests for asset relative paths.
- Improved GitHub Actions workflow: JDK 17 setup, Gradle wrapper verification, unit tests, debug APK assembly and artifact upload.
- Updated README with actual feature boundaries and known limitations.

## Verification
- ZIP integrity: checked.
- Project source structure: checked.
- Android Gradle compile and APK build: must be verified by GitHub Actions or Android Studio.
