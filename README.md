# APK Forge

APK Forge (`com.apkforge.gad`) is an Android app cloner and APK utility built with Kotlin, Jetpack Compose (Material 3), Room v5, DataStore, WorkManager, ARSCLib, apksig, BouncyCastle, and Apache Commons Compress.

## Architecture
- `:app` — Jetpack Compose UI (`Home`, `CloneWizard`, `MyClones`, `Settings`, and 6 compact Home Tools), Room database, DataStore preferences, per-clone AndroidKeyStore-backed vault (`KeyManager`), WorkManager build/update workers, `CrashReporter`, `RuntimeIntegrityChecker`, and `GitHubUpdaterClient`.
- `:engine` — Pure JVM APK/AXML/ARSC/ZIP/ELF/signing engine (`SplitMergerEngine`, `CloneWizardEngine`, `BinaryXmlEngine`, `ZipAlignEngine`, `ElfAlignmentInspector`, `ApkSignerService`, `IconColorizer`, `KnownAppBehaviorCatalog`).

## Features
- **Clone & Auto AntiSplit**: Pick an APK, split bundle (`.apks` / `.apkm` / `.xapk` / `.zip`), or installed app; splits merge automatically, package ID/name/icon look/shape/color are customized with live preview, and each clone is signed with its own generated key.
- **Quick Clone chains (×1–×5)**: Batch stepper on Clone Options, top-bar Quick clone action, one-tap Quick clone on My Clones cards with Cancel snackbar, and Result `×1 / ×2 / ×3` quick re-clone with "Install next" progression.
- **Six Home Tools**: Merge splits only, Extract APK / `.apks` bundle, Install bundle, Re-sign & align (4B / 16KB), APK Inspector (hashes, signers, perms, components, ABIs, 16KB align, searchable readable `AndroidManifest.xml`), and read-only Archive browser (preview text/images, safe extract).
- **In-App Updater (GitHub Releases)**: Checks `api.github.com` every 6 hours (ETag/304, rate-limit backoff, drafts/prereleases ignored), downloads over HTTPS with host allowlist and HTTP `Range` resume, verifies SHA-256 digest, package name, higher `versionCode`, and matching signing certificate SHA-256 before offering install.
- **Diagnostics & Security**: Local crash recorder (`filesDir/diagnostics/last_crash.json`) with sanitized diagnostics sharing, non-blocking `RuntimeIntegrityChecker`, `FLAG_SECURE` on key backup/restore passphrase dialogs, StrongBox-preferred AES-256-GCM master key (with TEE fallback), tightened R8 rules (`-repackageclasses`, `-allowaccessmodification`, Log/Intrinsics stripping), and `scripts/scan_secrets.sh`.
- **Bilingual EN / AR (RTL)**: 100% string parity, bundled `IBM Plex Sans Arabic` (single-weight static OFL font, Arabic + Latin) and `JetBrains Mono` with `tnum`.

## Privacy & Permissions
- **Local processing**: Cloning, merging, inspecting, signing, and key storage happen entirely on device. No analytics, tracking SDKs, API keys, or cloud telemetry.
- **Network scope**: `INTERNET` and `ACCESS_NETWORK_STATE` are used **solely** by the optional GitHub Releases updater. `network_security_config.xml` disables cleartext HTTP and restricts connections to `api.github.com`, `github.com`, `objects.githubusercontent.com`, and `release-assets.githubusercontent.com`.

## Build & Verification Commands
```bash
# Run JVM & Robolectric unit tests
./gradlew :engine:test :app:testDebugUnitTest --console=plain

# Build debug APK and verify R8 release shrinking
./gradlew assembleDebug :app:minifyReleaseWithR8 --console=plain

# Verify APK metadata, signature, permissions, photo SHA-256, and EN/AR parity
bash scripts/verify_apk.sh app/build/outputs/apk/debug/app-debug.apk

# Scan repo & APK for hardcoded secrets or unexpected cleartext URLs
bash scripts/scan_secrets.sh app/build/outputs/apk/debug/app-debug.apk
```

## Release Signing Process
1. Keep `/version.properties` (`VERSION_NAME`, `VERSION_CODE`) unchanged unless releasing a new version.
2. Provide `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` via environment variables (do not commit keystores or passwords).
3. Build signed release APK/AAB via `./gradlew assembleRelease` / `./gradlew bundleRelease`.

## Known Limitations
- Apps relying on Play Integrity, SafetyNet, runtime signature verification, or server-side package-ID pinning may not work as re-signed clones (flagged via offline `known_app_behaviors.json`).
- No DEX/smali patching or root hooks are performed.
- Device-only verification (PackageInstaller UI dialogs, real split installs on API 26–36, StrongBox hardware backing, and live GitHub release downloads) must be validated on a physical Android device or emulator.
