package com.example.apkforge.engine

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.apkforge.CrashReporter
import com.example.apkforge.UiError
import com.example.apkforge.model.ApkAnalysisReport
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

class PackageInstallerHelper(private val context: Context) {

    data class PreflightCheck(
        val isSafeToInstall: Boolean,
        val isAlreadyInstalled: Boolean,
        val existingVersionName: String? = null,
        val existingVersionCode: Long? = null,
        val hasSignatureConflict: Boolean = false,
        val hasStorageWarning: Boolean = false,
        val hasAbiConflict: Boolean = false,
        val hasTargetSdkWarning: Boolean = false,
        val hasAuthorityOrPermissionConflict: Boolean = false,
        val canRequestInstalls: Boolean = true,
        val freeSpaceBytes: Long = 0,
        val warnings: List<String> = emptyList()
    )

    data class ArchiveDryRunResult(
        val ok: Boolean,
        val packageName: String? = null,
        val versionName: String? = null,
        val versionCode: Long = 0L,
        val error: UiError? = null
    )

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun createUnknownSourcesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    /**
     * Post-build dry run via PackageManager.getPackageArchiveInfo so malformed APKs fail
     * with an actionable error instead of launching a doomed system install dialog.
     */
    fun dryRunPackageArchiveInfo(apkFile: File): ArchiveDryRunResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ArchiveDryRunResult(
                ok = false,
                error = UiError(
                    userMessage = "Built APK file is missing or empty.",
                    technicalDetails = "dryRunPackageArchiveInfo: missing/empty file (${apkFile.name})"
                )
            )
        }
        return try {
            val baseFlags = PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                baseFlags or PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                baseFlags or PackageManager.GET_SIGNATURES
            }
            @Suppress("DEPRECATION")
            val info: PackageInfo? = context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
            if (info == null || info.packageName.isNullOrBlank()) {
                ArchiveDryRunResult(
                    ok = false,
                    error = UiError(
                        userMessage = "Android could not parse this APK archive (manifest or signature block rejected). Re-clone or check APK Inspector.",
                        technicalDetails = "PackageManager.getPackageArchiveInfo returned null for ${sanitizeSessionEntryName(apkFile.name)}"
                    )
                )
            } else {
                val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode.toLong()
                }
                ArchiveDryRunResult(
                    ok = true,
                    packageName = info.packageName,
                    versionName = info.versionName,
                    versionCode = vc
                )
            }
        } catch (t: Throwable) {
            ArchiveDryRunResult(
                ok = false,
                error = UiError(
                    userMessage = "Failed validating APK structure before install.",
                    technicalDetails = CrashReporter.sanitizeDiagnostics("${t::class.java.simpleName}: ${t.message}")
                )
            )
        }
    }

    fun checkInstallability(report: ApkAnalysisReport, apkFile: File): PreflightCheck {
        return checkInstallability(report, listOf(apkFile))
    }

    fun checkInstallability(report: ApkAnalysisReport, apkFiles: List<File>): PreflightCheck {
        val warnings = mutableListOf<String>()
        var isInstalled = false
        var existingVersion: String? = null
        var existingCode: Long? = null
        var signatureConflict = false
        var abiConflict = false
        var targetSdkWarning = false
        var authorityPermConflict = false

        val canInstallPerm = canRequestPackageInstalls()
        if (!canInstallPerm) {
            warnings.add("Install permission disabled: Enable 'Install unknown apps' for APK Forge in Android Settings before installing.")
        }

        val pm = context.packageManager
        try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val existingInfo: PackageInfo = pm.getPackageInfo(report.packageName, flags)
            isInstalled = true
            existingVersion = existingInfo.versionName
            existingCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                existingInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                existingInfo.versionCode.toLong()
            }

            warnings.add("App '${report.packageName}' is already installed (v${existingVersion ?: "?"}, code $existingCode).")

            val installedCertSha256s = extractInstalledCertSha256(existingInfo)
            val targetCertSha256s = report.certificates.map { it.sha256Fingerprint.uppercase() }.toSet()
            if (installedCertSha256s.isNotEmpty() && targetCertSha256s.isNotEmpty()) {
                val sharesAnyCert = installedCertSha256s.any { targetCertSha256s.contains(it) }
                if (!sharesAnyCert) {
                    signatureConflict = true
                    warnings.add(
                        "Signature Conflict (INSTALL_FAILED_UPDATE_INCOMPATIBLE): Installed app uses a different signing certificate than this APK. Clone under a new package ID or uninstall the original app first."
                    )
                }
            } else if (targetCertSha256s.isEmpty()) {
                signatureConflict = true
                warnings.add("Unsigned APK: Package has no valid signing certificate and cannot be installed.")
            }

            if (report.versionCode < (existingCode ?: 0)) {
                warnings.add("Downgrade Warning: APK versionCode (${report.versionCode}) is lower than installed version ($existingCode). Android blocks downgrades without uninstalling first.")
            }
        } catch (_: PackageManager.NameNotFoundException) {
            if (report.certificates.isEmpty()) {
                signatureConflict = true
                warnings.add("Unsigned APK: Package has no valid signing certificate and cannot be installed.")
            }
        }

        // Check provider authority collisions against installed apps
        for (provider in report.providers) {
            for (auth in provider.authority.split(';').map { it.trim() }.filter { it.isNotBlank() }) {
                val owner = runCatching { pm.resolveContentProvider(auth, 0)?.packageName }.getOrNull()
                if (owner != null && owner != report.packageName) {
                    authorityPermConflict = true
                    warnings.add("Conflicting provider authority '$auth' is already claimed by $owner.")
                }
            }
        }

        // Storage check: >= 2.5x APK set size
        val totalSize = apkFiles.sumOf { it.length() }
        val stat = StatFs(context.filesDir.apply { mkdirs() }.path)
        val freeBytes = stat.availableBlocksLong * stat.blockSizeLong
        val requiredBytes = (totalSize * 2.5).toLong()
        var storageWarning = false

        if (freeBytes < requiredBytes) {
            storageWarning = true
            warnings.add(
                "Low Storage: ${freeBytes / (1024 * 1024)} MB free, recommended >= ${requiredBytes / (1024 * 1024)} MB (2.5× package size)."
            )
        }

        // minSdk check
        if (report.minSdk > Build.VERSION.SDK_INT) {
            warnings.add("Incompatible Android Version: APK requires minSdk ${report.minSdk}, but this device runs API ${Build.VERSION.SDK_INT}.")
        }

        // targetSdk sideload floor check (Android 14+ blocks targetSdk < 23; Android 15+ < 24)
        val floor = when {
            Build.VERSION.SDK_INT >= 35 -> 24
            Build.VERSION.SDK_INT >= 34 -> 23
            else -> 0
        }
        if (floor > 0 && report.targetSdk in 1 until floor) {
            targetSdkWarning = true
            warnings.add("Deprecated targetSdk (${report.targetSdk}): Android API ${Build.VERSION.SDK_INT} blocks sideloading apps targeting below API $floor.")
        }

        // Native ABI compatibility check
        if (report.nativeAbis.isNotEmpty() && Build.SUPPORTED_ABIS.isNotEmpty()) {
            val compatible = report.nativeAbis.any { abi -> Build.SUPPORTED_ABIS.contains(abi) }
            if (!compatible) {
                abiConflict = true
                warnings.add("No matching ABI: APK contains [${report.nativeAbis.joinToString()}], device supports [${Build.SUPPORTED_ABIS.joinToString()}].")
            }
        }

        return PreflightCheck(
            isSafeToInstall = !signatureConflict && !abiConflict && !targetSdkWarning &&
                !authorityPermConflict && report.minSdk <= Build.VERSION.SDK_INT && canInstallPerm,
            isAlreadyInstalled = isInstalled,
            existingVersionName = existingVersion,
            existingVersionCode = existingCode,
            hasSignatureConflict = signatureConflict,
            hasStorageWarning = storageWarning,
            hasAbiConflict = abiConflict,
            hasTargetSdkWarning = targetSdkWarning,
            hasAuthorityOrPermissionConflict = authorityPermConflict,
            canRequestInstalls = canInstallPerm,
            freeSpaceBytes = freeBytes,
            warnings = warnings
        )
    }

    private fun extractInstalledCertSha256(pkgInfo: PackageInfo): Set<String> {
        val md = MessageDigest.getInstance("SHA-256")
        val rawSigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
            else signingInfo.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures
        } ?: return emptySet()

        return rawSigs.map { sig ->
            md.reset()
            md.digest(sig.toByteArray()).joinToString(":") { "%02X".format(it) }
        }.toSet()
    }

    fun createInstallIntent(apkFile: File): Intent {
        val uri: Uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )

        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }

    fun installSingleApkSession(
        apkFile: File,
        expectedPackage: String = "",
        onStagingProgress: (Float) -> Unit = {},
        onStatusUpdate: (isComplete: Boolean, success: Boolean, message: String) -> Unit = { _, _, _ -> }
    ): Int {
        return installViaSession(
            apkFiles = listOf(apkFile),
            targetPackageName = expectedPackage,
            primaryFilePath = apkFile.absolutePath,
            onStagingProgress = onStagingProgress,
            onStatusUpdate = onStatusUpdate
        )
    }

    fun installViaSession(
        apkFiles: List<File>,
        targetPackageName: String = "",
        primaryFilePath: String = apkFiles.firstOrNull()?.absolutePath.orEmpty(),
        onStagingProgress: (Float) -> Unit = {},
        onStatusUpdate: (isComplete: Boolean, success: Boolean, message: String) -> Unit = { _, _, _ -> }
    ): Int {
        require(apkFiles.isNotEmpty()) { "No APK files provided for install session" }
        val token = UUID.randomUUID().toString()
        CrashReporter.setActiveStage("install_session_init")
        InstallSessionBus.beginSession(token, targetPackageName, primaryFilePath)
        InstallSessionBus.registerListener(token, onStatusUpdate)

        if (!canRequestPackageInstalls()) {
            val msg = context.getString(com.example.R.string.err_install_unknown_apps)
            InstallSessionBus.failSession(
                token,
                UiError(
                    userMessage = msg,
                    technicalDetails = "PackageManager.canRequestPackageInstalls() == false",
                    messageRes = com.example.R.string.err_install_unknown_apps
                )
            )
            throw SecurityException(msg)
        }

        val packageInstaller = context.packageManager.packageInstaller
        val totalBytes = apkFiles.sumOf { it.length() }.coerceAtLeast(1L)

        val isInstallerOfRecord = if (targetPackageName.isNotBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                context.packageManager.getInstallSourceInfo(targetPackageName).installingPackageName == context.packageName
            }.getOrDefault(false)
        } else {
            false
        }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setSize(totalBytes)
            if (targetPackageName.isNotBlank()) {
                setAppPackageName(targetPackageName)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(
                    if (isInstallerOfRecord) {
                        PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                    } else {
                        PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                    }
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE)
            }
            setInstallReason(PackageManager.INSTALL_REASON_USER)
        }

        var session: PackageInstaller.Session? = null
        return try {
            val sessionId = packageInstaller.createSession(params)
            session = packageInstaller.openSession(sessionId)
            val buffer = ByteArray(65536)
            var bytesWritten = 0L
            for ((idx, file) in apkFiles.withIndex()) {
                val safeName = sanitizeSessionEntryName(file.name)
                val splitKey = "split_${idx}_$safeName"
                CrashReporter.setActiveStage("install_staging_${idx + 1}_of_${apkFiles.size}")
                session.openWrite(splitKey, 0, file.length()).use { out ->
                    FileInputStream(file).use { input ->
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            out.write(buffer, 0, read)
                            bytesWritten += read
                            onStagingProgress((bytesWritten.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    out.flush()
                    session.fsync(out)
                }
            }

            val callbackIntent = Intent(context, InstallSessionReceiver::class.java).apply {
                action = InstallSessionReceiver.ACTION_INSTALL_COMMIT
                putExtra(InstallSessionReceiver.EXTRA_SESSION_TOKEN, token)
            }
            val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                (token.hashCode() and 0x7FFFFFFF),
                callbackIntent,
                piFlags
            )
            CrashReporter.setActiveStage("install_commit")
            session.commit(pendingIntent.intentSender)
            sessionId
        } catch (t: Throwable) {
            runCatching { session?.abandon() }
            val uiErr = classifyInstallThrowable(t)
            InstallSessionBus.failSession(token, uiErr)
            throw t
        } finally {
            runCatching { session?.close() }
            CrashReporter.setActiveStage("idle")
        }
    }

    private fun classifyInstallThrowable(t: Throwable): UiError {
        val msg = t.message.orEmpty()
        val userMessage = when {
            t is SecurityException -> "Permission denied by Android PackageInstaller. Verify 'Install unknown apps' is enabled."
            t is IOException && msg.contains("ENOSPC", ignoreCase = true) ->
                "Insufficient storage space while staging the APK. Free up space and retry."
            t is IOException -> "Could not stream APK bytes into the Android installer session."
            t is IllegalStateException && msg.contains("commit", ignoreCase = true) ->
                "Install session was already committed or closed. Please retry."
            t is IllegalStateException -> "Installer session limit or invalid session state reached. Wait a moment and retry."
            else -> t.localizedMessage?.takeIf { it.isNotBlank() }
                ?: context.getString(com.example.R.string.err_install_session_start)
        }
        return UiError(
            userMessage = userMessage,
            technicalDetails = CrashReporter.sanitizeDiagnostics("${t::class.java.simpleName}: $msg\n${t.stackTraceToString().take(2500)}")
        )
    }

    /**
     * Abandons inactive/stale PackageInstaller sessions owned by this app after process death.
     */
    fun reconcileStaleSessions(maxAgeMs: Long = 30 * 60 * 1000L): Int {
        return runCatching {
            val pi = context.packageManager.packageInstaller
            val now = System.currentTimeMillis()
            var abandoned = 0
            for (info in pi.mySessions) {
                val updatedMs = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    info.updatedMillis
                } else {
                    0L
                }
                val ageMs = if (updatedMs > 0L) now - updatedMs else maxAgeMs + 1L
                if (!info.isActive && ageMs > maxAgeMs) {
                    runCatching {
                        pi.abandonSession(info.sessionId)
                        abandoned++
                    }
                }
            }
            abandoned
        }.getOrDefault(0)
    }

    companion object {
        fun sanitizeSessionEntryName(rawName: String): String {
            val cleaned = rawName
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_', '.')
                .ifBlank { "package.apk" }
                .take(80)
            return if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
        }

        fun mapStatusAndErrorToExplanation(status: Int, statusMessage: String): String {
            val upper = statusMessage.uppercase()
            if (upper.isNotBlank()) {
                val specific = mapKnownInstallCode(upper)
                if (specific != null) return specific
            }
            return when (status) {
                PackageInstaller.STATUS_FAILURE_BLOCKED ->
                    "Blocked by Device Policy / Play Protect ($statusMessage): Check Unknown Sources permission or Play Protect / Android 16+ Developer Verification requirements for side-loaded apps."
                PackageInstaller.STATUS_FAILURE_CONFLICT ->
                    "Package Conflict ($statusMessage): Another installed app owns this package ID, signature, or content provider authority. Re-clone with authority remapping enabled."
                PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                    "Device Incompatible ($statusMessage): Missing native ABI (.so), incompatible SDK level, or device feature requirement."
                PackageInstaller.STATUS_FAILURE_INVALID ->
                    "Invalid APK Archive ($statusMessage): Manifest, resources.arsc, or signature block was rejected by PackageManager."
                PackageInstaller.STATUS_FAILURE_STORAGE ->
                    "Insufficient Storage ($statusMessage): Free up internal storage space and retry installation."
                PackageInstaller.STATUS_FAILURE_ABORTED ->
                    "Installation canceled by user."
                else ->
                    "Installation failed (status=$status${if (statusMessage.isNotBlank()) ": $statusMessage" else ""})."
            }
        }

        fun mapErrorCodeToExplanation(errorCode: String): String {
            return mapKnownInstallCode(errorCode.uppercase())
                ?: "Installation failed ($errorCode). Check preflight warnings and Android Play Protect / Developer Verification settings."
        }

        private fun mapKnownInstallCode(upper: String): String? = when {
            upper.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE") || upper.contains("INSTALL_FAILED_VERSION_DOWNGRADE") ->
                "Signature or Version Mismatch: An app with this package ID is already installed with a different signing key or higher versionCode. Use a unique clone ID or uninstall the original app first."
            upper.contains("INSTALL_FAILED_CONFLICTING_PROVIDER") ->
                "Conflicting Content Provider: Another installed app claims the same provider authority. Ensure authority remapping is enabled."
            upper.contains("INSTALL_FAILED_DUPLICATE_PERMISSION") ->
                "Duplicate Permission: A custom permission in this APK conflicts with another installed app."
            upper.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE") ->
                "Insufficient Storage: Device storage is too low to extract and install this package."
            upper.contains("INSTALL_FAILED_NO_MATCHING_ABIS") ->
                "Native Library Incompatible: This APK lacks .so native libraries matching your device's CPU ABI."
            upper.contains("INSTALL_FAILED_DEPRECATED_SDK_VERSION") ->
                "Deprecated Target SDK: Android 14–16 blocks sideloading apps whose targetSdk is below the platform security floor."
            upper.contains("INSTALL_FAILED_VERIFICATION_FAILURE") || upper.contains("PLAY_PROTECT") ->
                "Install Verification Blocked: Play Protect or Android Developer Verification blocked local sideloading of this self-signed APK. Review Android security prompts / ADB verification if you own this build."
            upper.contains("INSTALL_FAILED_UPDATE_OWNERSHIP") || upper.contains("UPDATE_OWNERSHIP") ->
                "Update Ownership Restricted: Android 14–16 requires user confirmation when another installer originally owned this package."
            upper.contains("INSTALL_FAILED_USER_RESTRICTED") ->
                "Install Restricted: Device policy or user restrictions blocked installing apps from this source."
            upper.contains("INSTALL_FAILED_TEST_ONLY") ->
                "Test-Only APK Flag: This APK was marked android:testOnly=true. Re-clone to strip the flag before installing."
            upper.contains("INSTALL_FAILED_INVALID_APK") ->
                "Invalid APK Package: PackageParser rejected the APK structure or manifest. Run APK Inspector to inspect details."
            else -> null
        }
    }
}
