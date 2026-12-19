# APK Forge

APK Forge (`com.apkforge.gad`, v1.0.1 / versionCode 2) is an Android app cloner and APK utility built with Kotlin, Jetpack Compose (Material 3), Room v6, DataStore, WorkManager, ARSCLib, apksig, BouncyCastle, and Apache Commons Compress. See [CHANGELOG.md](CHANGELOG.md) for release notes.

## Architecture
- `:app` — Jetpack Compose UI (`Home`, `CloneWizard`, `MyClones`, `Settings`, `AllTools` hub), Room v6 database (with `clone_queue_items`), DataStore preferences, per-clone AndroidKeyStore-backed vault (`KeyManager`), WorkManager build/update workers, `SplitPrepareCache`, `CrashReporter`, `ForgeFormatter`, and `GitHubUpdaterClient`.
- `:engine` — Pure JVM APK/AXML/ARSC/ZIP/ELF/signing engine (`SplitMergerEngine`, `CloneWizardEngine`, `BinaryXmlEngine`, `ZipAlignEngine`, `ElfAlignmentInspector`, `ApkSignerService`, `IconColorizer`, `KnownAppBehaviorCatalog`).

## Features
- **Clone & Auto AntiSplit**: Pick an APK, split bundle (`.apks` / `.apkm` / `.xapk` / `.zip`), or installed app; splits merge automatically, package ID/name/icon look/shape/color are customized with live preview, and each clone is signed with its own generated key.
- **Quick Clone 2.0 (×1–×20, prepare-once)**: Split bundles merge once into an LRU-cached universal APK (`cacheDir/prepared_merges`, keep 3) reused across every copy in the batch. Supports presets (`1, 2, 3, 5, 10, 20`), `−`/`+` steppers, start index, `.cloneN` / `_cN` numbering, auto-vary icon hue, shared-key-per-batch toggle, storage estimate, persisted queue in Room v6, and launcher shortcuts.
- **Expanded Tools Hub (13 tools)**: Core 6 tools (Merge splits, Extract APK/bundle, Install bundle, Re-sign & align 4B/16KB, APK Inspector, Archive browser) plus searchable `AllTools` hub grouped into Inspect / Build / Sign / Convert (Compare APKs, Resource viewer, Certificate manager, Manifest editor, APK optimizer, Installed apps browser, Icon studio).
- **Background In-App Updater (GitHub Releases)**: Checks `api.github.com` in the background on app open and periodically (ETag/304, rate-limit backoff, drafts/prereleases ignored), persists update state across process death, shows an inline Home Download/Install banner, downloads over HTTPS with host allowlist and HTTP `Range` resume, and verifies SHA-256 digest, package name, higher `versionCode`, and matching signing certificate SHA-256 before offering install.
- **Diagnostics & Hardening**: Local crash recorder (`filesDir/diagnostics/last_crash.json`) with sanitized diagnostics sharing, `FLAG_SECURE` on key backup/restore passphrase dialogs, StrongBox-preferred AES-256-GCM master key (with TEE fallback), tightened R8 rules, and `scripts/scan_secrets.sh`.
- **Bilingual EN / AR (RTL) & Number Formatting**: 100% string parity, bundled `IBM Plex Sans Arabic` (single-weight static OFL font, Arabic + Latin) and `JetBrains Mono` with `tnum`, plus global `ForgeFormatter` supporting Western (default), Auto, and Arabic-Indic digit styles.

## Privacy & Permissions
- **Local processing**: Cloning, merging, inspecting, signing, and key storage happen entirely on device. No analytics, tracking SDKs, API keys, or cloud telemetry.
- **Network scope**: `INTERNET` and `ACCESS_NETWORK_STATE` are used **solely** by the GitHub Releases updater. `network_security_config.xml` disables cleartext HTTP and restricts connections to `api.github.com`, `github.com`, `objects.githubusercontent.com`, and `release-assets.githubusercontent.com`.

## Build & Verification Commands
```bash
# Run JVM & Robolectric unit tests
./gradlew :engine:test :app:testDebugUnitTest --console=plain

# Run lint, debug build, and R8 release shrinking verification
./gradlew :app:lintDebug :app:assembleDebug :app:minifyReleaseWithR8 --console=plain

# Verify APK metadata, signature, permissions, photo SHA-256, and EN/AR parity
bash scripts/verify_apk.sh app/build/outputs/apk/debug/app-debug.apk

# Scan repo & APK for hardcoded secrets or unexpected cleartext URLs
bash scripts/scan_secrets.sh app/build/outputs/apk/debug/app-debug.apk
```

## CI & Release Signing Process
1. Update `/version.properties` (`VERSION_NAME`, `VERSION_CODE`) before tagging a release.
2. Configure GitHub Actions repository secrets for `.github/workflows/release.yml`:
   - `KEYSTORE_BASE64` — base64-encoded release keystore (must match the signing cert already installed on user devices for in-place updates).
   - `STORE_PASSWORD` — keystore password.
   - `KEY_PASSWORD` — key alias password.
3. For local signed builds, provide `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD` via environment variables (never commit keystores or passwords) and run `./gradlew assembleRelease` / `./gradlew bundleRelease`.
4. **Same-signer update requirement**: Android and APK Forge's updater both reject updates signed with a different certificate; keep the release keystore backed up securely.

## Known Limitations & Device Verification
- Apps relying on Play Integrity, SafetyNet, runtime signature verification, or server-side package-ID pinning may not work as re-signed clones (flagged via offline `known_app_behaviors.json`).
- No DEX/smali patching or root hooks are performed.
- **Unverified without a device/emulator**: `PackageInstaller` confirmation sheets, SAF document export/save flows, real split installs on API 26–36, StrongBox hardware-backed keystore, launcher shortcuts, and live GitHub Releases download/install must be verified on a physical device or emulator:
  - `./gradlew :app:installDebug` (with device connected) and test cloning, installing, saving to Files, Quick Clone ×5, and in-app updater end to end.
