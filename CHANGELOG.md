# Changelog

All notable changes to **APK Forge** are documented in this file.

## [1.0.1] - 2026-12-19 (versionCode 2)

### Fixed
- **Install reliability**: Removed unnecessary `setRequestUpdateOwnership(true)` on API 34+ (prevents sideload ownership failures); preserved `pendingConfirmIntent` with a persistent retry action when `startActivity()` fails; marked batch copies installed only after `PackageInstaller.STATUS_SUCCESS`; added `PackageInstaller.mySessions` reconciliation on launch.
- **Export reliability**: Switched SAF exports to `"wt"` truncation mode, added real byte progress callbacks, added a no-picker `MediaStore` Downloads save helper, and returned typed errors for null streams, revoked URIs, or full disk.
- **Updater**: Persisted full `AvailableUpdate` metadata in DataStore so HTTP `304 Not Modified` re-evaluates the cached release instead of hiding the update banner; handled HTTP `404` ("No releases yet") and `416` (range reset/size check); keyed `.part` files by version and asset ID with `If-Range`; enforced deterministic asset selection (`APK-Forge-<versionName>.apk` first); added final file-size verification and stale cache cleanup; localized updater messages (EN/AR); added foreground `UpdateDownloadWorker` with network constraint, backoff, speed/ETA, and background update notifications; added app-open check (when stale > 30 min) and post-update reconciliation.
- **Root-friendly security**: Removed fail-closed `RuntimeIntegrityChecker` `su`/Frida path checks while keeping signature + SHA-256 verification on updates and `FLAG_SECURE` on key backup passphrase dialogs.
- **Clone numbering**: Preserved legitimate trailing digits in package names (e.g., `com.app.v2` clones to `com.app.v2_c1` / `com.app.v2.clone1` instead of stripping to `com.app.v1`) and raised batch limits to 1–20 copies.

### Added
- **Quick Clone 2.0**: Prepare-once source caching for split bundles (keyed by SHA-256 + split selection + engine version), 1–20 copies with naming patterns, start index, automatic hue stepping, storage estimate, persisted Room v6 clone queue, sequential install queue, Home Quick Clone row, and static app shortcuts.
- **Expanded Tools Hub**: Searchable "All tools" screen grouped into Inspect / Build / Sign / Convert, adding Compare APKs, Resource Viewer (binary XML + `resources.arsc`), Certificate & Keystore Report, Safe Manifest Editor, Device Optimizer (with ELF `p_align` report), Installed Apps Detail Browser, and Icon Studio alongside the 6 existing tools.
- **Localized Digits & Formatter**: Unified `ForgeFormatter` with Settings option `Digits: Auto / Western (0-9) / Arabic-Indic`, tabular digits (`tnum`), and bidi isolation for package IDs, versions, hashes, and file names.
- **CI/CD**: Added `.github/workflows/ci.yml` and `.github/workflows/release.yml` (publishes `APK-Forge-<versionName>.apk` and `.sha256` sidecar on tag `v*`).

## [1.0] - 2026-12-18 (versionCode 1)
- Initial APK Forge release with automatic AntiSplit merge, per-package signing vault, WYSIWYG icon customization, Quick Clone x1–x5, 6 Home tools, local crash recorder, and EN/AR (RTL) support.
