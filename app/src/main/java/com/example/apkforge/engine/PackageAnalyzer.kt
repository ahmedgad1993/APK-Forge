package com.example.apkforge.engine

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.example.apkforge.model.ApkAnalysisReport
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneRisk
import com.example.apkforge.model.RiskLevel
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

/**
 * PackageAnalyzer analyzing APK files and installed packages using BinaryXmlEngine,
 * ArscParser, ZipAlignEngine auditor, and Google apksig.
 */
class PackageAnalyzer(private val context: Context) {

    private val xmlEngine = BinaryXmlEngine()
    private val alignEngine = ZipAlignEngine()
    private val signerService = ApkSignerService()

    data class AnalysisTimings(
        val sha256Ms: Long = 0L,
        val zipReadMs: Long = 0L,
        val manifestParseMs: Long = 0L,
        val decodeXmlMs: Long = 0L,
        val zipAlignMs: Long = 0L,
        val apksigMs: Long = 0L,
        val dexScanMs: Long = 0L,
        val totalMs: Long = 0L
    )

    data class FastAnalysisResult(
        val report: ApkAnalysisReport,
        val iconRasterBytes: ByteArray?
    )

    @Volatile
    var lastAnalysisTimings: AnalysisTimings = AnalysisTimings()
        private set

    fun analyzeFast(
        apkFile: File,
        originalUriOrPath: String = "",
        cancellationToken: CancellationToken? = null
    ): FastAnalysisResult {
        if (!apkFile.exists() || apkFile.length() == 0L) {
            throw IllegalArgumentException("APK file does not exist or is empty: ${apkFile.absolutePath}")
        }
        return java.nio.channels.FileChannel.open(apkFile.toPath(), java.nio.file.StandardOpenOption.READ).use { ch ->
            analyzeFast(
                channel = ch,
                fileSizeBytes = apkFile.length(),
                displayName = apkFile.name,
                originalUriOrPath = originalUriOrPath.ifEmpty { apkFile.absolutePath },
                cancellationToken = cancellationToken
            )
        }
    }

    fun analyzeFast(
        channel: java.nio.channels.SeekableByteChannel,
        fileSizeBytes: Long,
        displayName: String,
        originalUriOrPath: String,
        cancellationToken: CancellationToken? = null
    ): FastAnalysisResult {
        val tStart = System.nanoTime()
        val tZip0 = System.nanoTime()

        var totalEntries = 0
        var dexCount = 0
        val nativeAbis = HashSet<String>()
        var manifestBytes: ByteArray? = null
        var arscBytes: ByteArray? = null
        var bestRasterEntry: org.apache.commons.compress.archivers.zip.ZipArchiveEntry? = null
        var bestRasterScore = -1

        ZipCompat.openZip(channel, displayName).use { zip ->
            for (entry in zip.entries) {
                cancellationToken?.throwIfCancelled()
                if (entry.isDirectory) continue
                totalEntries++
                val name = entry.name
                if (DEX_REGEX.matches(name)) {
                    dexCount++
                } else if (name.startsWith("lib/") && name.count { it == '/' } >= 2) {
                    val abi = name.substringAfter("lib/").substringBefore('/')
                    if (abi.isNotBlank()) nativeAbis.add(abi)
                } else if (name == "AndroidManifest.xml") {
                    manifestBytes = zip.getInputStream(entry).use {
                        ZipSafety.readBytesBounded(it, 16 * 1024 * 1024, entry.compressedSize, cancellationToken)
                    }
                } else if (name == "resources.arsc") {
                    arscBytes = zip.getInputStream(entry).use {
                        ZipSafety.readBytesBounded(it, 96 * 1024 * 1024, entry.compressedSize, cancellationToken)
                    }
                } else {
                    val score = scoreRasterIconCandidate(name)
                    if (score > bestRasterScore) {
                        bestRasterScore = score
                        bestRasterEntry = entry
                    }
                }
            }

            val rawXml = manifestBytes ?: throw IllegalArgumentException("APK missing valid AndroidManifest.xml")
            val tMan0 = System.nanoTime()
            val manifest = rawXml.inputStream().use { xmlEngine.parse(it, arscBytes) }
            val manifestParseMs = (System.nanoTime() - tMan0) / 1_000_000L

            // Prefer ARSC-resolved raster icon entry when declared, falling back to scored launcher candidate
            var iconBytes: ByteArray? = null
            val resolvedPaths = if (manifest.iconResId != 0 && arscBytes != null) {
                ArscParser.resolveFileResourcePaths(arscBytes, manifest.iconResId)
            } else {
                emptyList()
            }
            val arscRasterEntry = resolvedPaths
                .filter { p ->
                    val low = p.lowercase(java.util.Locale.US)
                    (low.endsWith(".png") && !low.endsWith(".9.png")) || low.endsWith(".webp")
                }
                .maxByOrNull { scoreRasterIconCandidate(it) }
                ?.let { zip.getEntry(it) }
                ?: bestRasterEntry

            if (arscRasterEntry != null) {
                iconBytes = runCatching {
                    zip.getInputStream(arscRasterEntry).use {
                        ZipSafety.readBytesBounded(it, 2 * 1024 * 1024, arscRasterEntry.compressedSize, cancellationToken)
                    }
                }.getOrNull()
            }

            val zipReadMs = (System.nanoTime() - tZip0) / 1_000_000L
            val risks = buildManifestCloneRisks(manifest)
            val isSplit = !manifest.splitName.isNullOrBlank() || manifest.isSplitRequired
            val report = ApkAnalysisReport(
                packageName = manifest.packageName,
                appLabel = manifest.appLabel,
                versionCode = manifest.versionCode,
                versionName = manifest.versionName,
                minSdk = manifest.minSdk,
                targetSdk = manifest.targetSdk,
                splitName = manifest.splitName,
                isSplit = isSplit,
                nativeAbis = nativeAbis.toList().sorted(),
                permissions = manifest.permissions.sorted(),
                activities = manifest.activities,
                services = manifest.services,
                providers = manifest.providers,
                receivers = manifest.receivers,
                cloneRisks = risks,
                certificates = emptyList(),
                fileSizeBytes = fileSizeBytes,
                totalZipEntries = totalEntries,
                dexCount = dexCount,
                archiveType = ArchiveType.APK,
                sha256Checksum = "",
                isCloneable = true,
                isAntiSplitCandidate = isSplit,
                sourcePathOrUri = originalUriOrPath,
                sharedUserId = manifest.sharedUserId,
                isSplitRequired = manifest.isSplitRequired,
                alignmentAudit = null,
                decodedManifestXml = null,
                compileSdkVersion = manifest.compileSdkVersion,
                debuggable = manifest.debuggable,
                allowBackup = manifest.allowBackup,
                usesCleartextTraffic = manifest.usesCleartextTraffic,
                installLocation = manifest.installLocation,
                usesFeatures = manifest.usesFeatures,
                minSdkDeclared = manifest.minSdkDeclared,
                hasAutoVerifyAppLinks = manifest.hasAutoVerifyAppLinks,
                usesSplitNames = manifest.usesSplitNames,
                hasSignaturePermission = manifest.hasSignaturePermission
            )
            val totalMs = (System.nanoTime() - tStart) / 1_000_000L
            lastAnalysisTimings = AnalysisTimings(
                zipReadMs = zipReadMs,
                manifestParseMs = manifestParseMs,
                totalMs = totalMs
            )
            android.util.Log.i(
                "ApkForgeTiming",
                "analyzeFast($displayName, ${fileSizeBytes / 1024}KB): zipRead=${zipReadMs}ms manifest=${manifestParseMs}ms total=${totalMs}ms"
            )
            return FastAnalysisResult(report = report, iconRasterBytes = iconBytes)
        }
    }

    fun mergeStageBRisks(report: ApkAnalysisReport, dexScan: DexCompatibilityScanner.DexScanReport): ApkAnalysisReport {
        val mergedRisks = (report.cloneRisks + dexScan.risks).distinctBy { it.title }
        return report.copy(
            cloneRisks = mergedRisks,
            dexHardcodedPackageRefs = dexScan.hardcodedPackageCount,
            hasFirebaseOrGms = dexScan.hasFirebaseOrGms,
            hasPlayIntegrityOrLicensing = dexScan.hasPlayIntegrityOrLicensing,
            hasSignatureSelfCheck = dexScan.hasSignatureSelfCheck
        )
    }

    private fun scoreRasterIconCandidate(entryName: String): Int {
        val low = entryName.lowercase(java.util.Locale.US)
        val isRaster = (low.endsWith(".png") && !low.endsWith(".9.png")) || low.endsWith(".webp")
        if (!isRaster) return -1
        if (!low.startsWith("res/mipmap") && !low.startsWith("res/drawable")) return -1
        if (!low.contains("ic_launcher") && !low.contains("icon")) return -1
        var score = 10
        if (low.contains("ic_launcher") && !low.contains("round")) score += 100
        if (low.contains("xxxhdpi")) score += 60
        else if (low.contains("xxhdpi")) score += 50
        else if (low.contains("xhdpi")) score += 40
        else if (low.contains("hdpi")) score += 30
        else if (low.contains("mdpi")) score += 20
        return score
    }

    private fun buildManifestCloneRisks(manifest: BinaryXmlEngine.ParsedManifest): List<CloneRisk> {
        val risks = mutableListOf<CloneRisk>()
        risks.addAll(manifest.cloneRisks)

        if (manifest.hasAutoVerifyAppLinks) {
            risks.add(
                CloneRisk(
                    title = "Verified web links (autoVerify=true)",
                    level = RiskLevel.HIGH,
                    description = "Web links bound by domain verification will keep opening the original app unless re-confirmed.",
                    recommendation = "The cloned app installs cleanly; external web links open the original package."
                )
            )
        }

        if (manifest.targetSdk < 24) {
            risks.add(
                CloneRisk(
                    title = "Older Target SDK (API ${manifest.targetSdk} < 24)",
                    level = RiskLevel.HIGH,
                    description = "Android 14–16 blocks sideloading apps targeting below API 24.",
                    recommendation = "Installation may fail on modern Android versions unless installed via ADB."
                )
            )
        } else if (manifest.targetSdk < 28) {
            risks.add(
                CloneRisk(
                    title = "Legacy Target SDK (API ${manifest.targetSdk})",
                    level = RiskLevel.MEDIUM,
                    description = "Targets an older Android SDK; newer Android releases apply background compatibility limits.",
                    recommendation = "Core features will run normally."
                )
            )
        }

        if (manifest.isSplitRequired && manifest.splitName.isNullOrBlank()) {
            risks.add(
                CloneRisk(
                    title = "Split bundle auto-merge ready",
                    level = RiskLevel.LOW,
                    description = "Original app requires split modules${if (manifest.usesSplitNames.isNotEmpty()) " (${manifest.usesSplitNames.joinToString()})" else ""}.",
                    recommendation = "APK Forge automatically merges selected splits and strips split flags."
                )
            )
        }

        if (manifest.providers.isNotEmpty()) {
            risks.add(
                CloneRisk(
                    title = "${manifest.providers.size} Content Provider authority(ies) auto-remapped",
                    level = RiskLevel.LOW,
                    description = "Provider authorities (${manifest.providers.joinToString { it.authority }}) are rewritten for side-by-side install.",
                    recommendation = "Prevents INSTALL_FAILED_CONFLICTING_PROVIDER automatically."
                )
            )
        }

        return risks
    }

    fun analyzeApk(apkFile: File, originalUriOrPath: String = ""): ApkAnalysisReport {
        if (!apkFile.exists() || apkFile.length() == 0L) {
            throw IllegalArgumentException("APK file does not exist or is empty: ${apkFile.absolutePath}")
        }
        val tStart = System.nanoTime()

        // 1. Calculate SHA-256
        val tSha0 = System.nanoTime()
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(apkFile).use { fis ->
            val buf = ByteArray(65536)
            var read: Int
            while (fis.read(buf).also { read = it } != -1) {
                md.update(buf, 0, read)
            }
        }
        val sha256Hex = md.digest().joinToString("") { "%02x".format(it) }
        val sha256Ms = (System.nanoTime() - tSha0) / 1_000_000L

        // 2. Read Zip Entries, resources.arsc, and AndroidManifest.xml
        val tZip0 = System.nanoTime()
        var totalEntries = 0
        var dexCount = 0
        val nativeAbis = mutableSetOf<String>()
        var manifestBytes: ByteArray? = null
        var arscBytes: ByteArray? = null

        ZipCompat.openZip(apkFile).use { zip ->
            val entries = zip.entries.toList()
            totalEntries = entries.count { !it.isDirectory }

            for (entry in entries) {
                if (entry.isDirectory) continue
                if (DEX_REGEX.matches(entry.name)) {
                    dexCount++
                }
                if (entry.name.startsWith("lib/") && entry.name.count { it == '/' } >= 2) {
                    val abi = entry.name.substringAfter("lib/").substringBefore('/')
                    nativeAbis.add(abi)
                }
            }

            zip.getEntry("resources.arsc")?.let { arscEntry ->
                arscBytes = zip.getInputStream(arscEntry).use { it.readBytes() }
            }
            zip.getEntry("AndroidManifest.xml")?.let { manifestEntry ->
                manifestBytes = zip.getInputStream(manifestEntry).use { it.readBytes() }
            }
        }
        val zipReadMs = (System.nanoTime() - tZip0) / 1_000_000L

        val rawXml = manifestBytes ?: throw IllegalArgumentException("APK missing valid AndroidManifest.xml")
        val tMan0 = System.nanoTime()
        val manifest = rawXml.inputStream().use { xmlEngine.parse(it, arscBytes) }
        val manifestParseMs = (System.nanoTime() - tMan0) / 1_000_000L

        val tDec0 = System.nanoTime()
        val decodedXml = xmlEngine.decodeToXml(rawXml, arscBytes)
        val decodeXmlMs = (System.nanoTime() - tDec0) / 1_000_000L

        // 3. ZipAlign 4B & 16KB Audit
        val tAlign0 = System.nanoTime()
        val alignmentAudit = try {
            alignEngine.auditAlignment(apkFile)
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) throw t
            null
        }
        val zipAlignMs = (System.nanoTime() - tAlign0) / 1_000_000L

        // 4. Cryptographic Verification via Google apksig
        val tSig0 = System.nanoTime()
        val verification = signerService.verify(apkFile, manifest.minSdk.coerceIn(1, 36))
        val apksigMs = (System.nanoTime() - tSig0) / 1_000_000L

        // 5. Read-only DEX String-Pool Compatibility Scan
        val tDex0 = System.nanoTime()
        val dexScan = try {
            DexCompatibilityScanner.scanApk(apkFile, manifest.packageName, nativeAbis.isNotEmpty())
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) throw t
            DexCompatibilityScanner.DexScanReport(0, 0, false, false, false, 0, emptyList())
        }
        val dexScanMs = (System.nanoTime() - tDex0) / 1_000_000L
        val totalMs = (System.nanoTime() - tStart) / 1_000_000L
        lastAnalysisTimings = AnalysisTimings(
            sha256Ms = sha256Ms,
            zipReadMs = zipReadMs,
            manifestParseMs = manifestParseMs,
            decodeXmlMs = decodeXmlMs,
            zipAlignMs = zipAlignMs,
            apksigMs = apksigMs,
            dexScanMs = dexScanMs,
            totalMs = totalMs
        )
        android.util.Log.i(
            "ApkForgeTiming",
            "analyzeApk(${apkFile.name}, ${apkFile.length() / 1024}KB): sha256=${sha256Ms}ms zipRead=${zipReadMs}ms " +
                "manifest=${manifestParseMs}ms decodeXml=${decodeXmlMs}ms zipAlign=${zipAlignMs}ms " +
                "apksig=${apksigMs}ms dexScan=${dexScanMs}ms total=${totalMs}ms"
        )

        // 6. Deep Clone Risk Analysis (avoid false alarms for auto-repaired providers/sharedUserId)
        val risks = mutableListOf<CloneRisk>()
        risks.addAll(manifest.cloneRisks)
        risks.addAll(dexScan.risks)

        if (manifest.hasAutoVerifyAppLinks) {
            risks.add(
                CloneRisk(
                    title = "Verified Android App Links (autoVerify=true)",
                    level = RiskLevel.HIGH,
                    description = "Manifest declares verified web links bound via AssetLinks JSON to package ID and signing certificate SHA-256.",
                    recommendation = "Cloned app installs cleanly, but OS will not auto-verify external web links to it."
                )
            )
        }

        if (manifest.targetSdk < 24) {
            risks.add(
                CloneRisk(
                    title = "Low Target SDK (API ${manifest.targetSdk} < 24)",
                    level = RiskLevel.HIGH,
                    description = "Android 14–16 blocks sideloading apps targeting below API 23/24 unless installed via ADB override.",
                    recommendation = "On Android 14+, installation may fail with INSTALL_FAILED_DEPRECATED_SDK_VERSION."
                )
            )
        } else if (manifest.targetSdk < 28) {
            risks.add(
                CloneRisk(
                    title = "Target SDK < 28 (Legacy)",
                    level = RiskLevel.MEDIUM,
                    description = "This app targets Android API ${manifest.targetSdk}. Newer Android versions enforce background limits and tighter security sandbox policies.",
                    recommendation = "Core functionality will run; OS may apply legacy compatibility flags."
                )
            )
        }

        if (manifest.isSplitRequired && manifest.splitName.isNullOrBlank()) {
            risks.add(
                CloneRisk(
                    title = "Split Bundle Dependency Required",
                    level = RiskLevel.LOW,
                    description = "Base manifest sets isSplitRequired=true${if (manifest.usesSplitNames.isNotEmpty()) " (uses ${manifest.usesSplitNames.joinToString()})" else ""}. Installing the base APK alone will crash unless merged with splits.",
                    recommendation = "When cloning a bundle or installed split app, APK Forge automatically merges splits and strips split flags."
                )
            )
        }

        if (manifest.providers.isNotEmpty()) {
            risks.add(
                CloneRisk(
                    title = "${manifest.providers.size} Content Provider Authority(ies) — Auto-Remapped",
                    level = RiskLevel.LOW,
                    description = "Authorities (${manifest.providers.joinToString { it.authority }}) are rewritten to your clone package ID automatically (including res/xml paths).",
                    recommendation = "Keep 'Rewrite Content Provider Authorities' enabled to avoid INSTALL_FAILED_CONFLICTING_PROVIDER."
                )
            )
        }

        if (alignmentAudit != null && !alignmentAudit.is16KbPageAligned) {
            risks.add(
                CloneRisk(
                    title = "Native Libraries Not 16KB Page-Aligned",
                    level = RiskLevel.MEDIUM,
                    description = "Some uncompressed .so libraries are not aligned to 16,384-byte boundaries required by Android 15/16 16KB page size devices.",
                    recommendation = "Cloning or Quick Re-Sign & Align automatically realigns all .so ZIP entries to 16KB."
                )
            )
        }

        if (!verification.isVerified) {
            risks.add(
                CloneRisk(
                    title = "Unverified or Unsigned APK",
                    level = RiskLevel.LOW,
                    description = "Source package does not have valid signatures matching its contents.",
                    recommendation = "APK Forge will sign the package with your selected key upon build."
                )
            )
        }

        val isSplit = !manifest.splitName.isNullOrBlank() || manifest.isSplitRequired

        return ApkAnalysisReport(
            packageName = manifest.packageName,
            appLabel = manifest.appLabel,
            versionCode = manifest.versionCode,
            versionName = manifest.versionName,
            minSdk = manifest.minSdk,
            targetSdk = manifest.targetSdk,
            splitName = manifest.splitName,
            isSplit = isSplit,
            nativeAbis = nativeAbis.toList().sorted(),
            permissions = manifest.permissions.sorted(),
            activities = manifest.activities,
            services = manifest.services,
            providers = manifest.providers,
            receivers = manifest.receivers,
            cloneRisks = risks,
            certificates = verification.certificates,
            fileSizeBytes = apkFile.length(),
            totalZipEntries = totalEntries,
            dexCount = dexCount,
            archiveType = ArchiveType.APK,
            sha256Checksum = sha256Hex,
            isCloneable = true,
            isAntiSplitCandidate = isSplit,
            sourcePathOrUri = originalUriOrPath.ifEmpty { apkFile.absolutePath },
            sharedUserId = manifest.sharedUserId,
            isSplitRequired = manifest.isSplitRequired,
            alignmentAudit = alignmentAudit,
            decodedManifestXml = decodedXml,
            compileSdkVersion = manifest.compileSdkVersion,
            debuggable = manifest.debuggable,
            allowBackup = manifest.allowBackup,
            usesCleartextTraffic = manifest.usesCleartextTraffic,
            installLocation = manifest.installLocation,
            usesFeatures = manifest.usesFeatures,
            minSdkDeclared = manifest.minSdkDeclared,
            hasAutoVerifyAppLinks = manifest.hasAutoVerifyAppLinks,
            usesSplitNames = manifest.usesSplitNames,
            dexHardcodedPackageRefs = dexScan.hardcodedPackageCount,
            hasFirebaseOrGms = dexScan.hasFirebaseOrGms,
            hasPlayIntegrityOrLicensing = dexScan.hasPlayIntegrityOrLicensing,
            hasSignatureSelfCheck = dexScan.hasSignatureSelfCheck,
            hasSignaturePermission = manifest.hasSignaturePermission
        )
    }

    data class DeviceVerificationResult(
        val parsedByAndroidPackageManager: Boolean,
        val parsedPackageName: String?,
        val authorityCollisions: List<String>,
        val permissionCollisions: List<String>,
        val diagnostics: String,
        val collidingAuthorities: Set<String> = emptySet(),
        val collidingPermissions: Set<String> = emptySet(),
        val takenAuthoritiesOnDevice: Set<String> = emptySet(),
        val takenPermissionsOnDevice: Set<String> = emptySet()
    ) {
        val isClean: Boolean
            get() = parsedByAndroidPackageManager && authorityCollisions.isEmpty() && permissionCollisions.isEmpty()
    }

    @Suppress("DEPRECATION")
    fun verifyOutputAgainstDevice(apkFile: File, expectedPackage: String): DeviceVerificationResult {
        val pm = context.packageManager
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_PROVIDERS or
            PackageManager.GET_PERMISSIONS or
            PackageManager.GET_META_DATA

        val archiveInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
        }

        if (archiveInfo == null) {
            return DeviceVerificationResult(
                parsedByAndroidPackageManager = false,
                parsedPackageName = null,
                authorityCollisions = emptyList(),
                permissionCollisions = emptyList(),
                diagnostics = "Android PackageManager could not parse ${apkFile.name}"
            )
        }

        val apkAuthorities = archiveInfo.providers
            ?.flatMap { (it.authority ?: "").split(';') }
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            .orEmpty()
        val apkPermissions = archiveInfo.permissions
            ?.mapNotNull { it.name?.takeIf { n -> n.isNotBlank() } }
            ?.toSet()
            .orEmpty()

        val authorityCollisions = mutableListOf<String>()
        val permissionCollisions = mutableListOf<String>()
        val collidingAuthSet = LinkedHashSet<String>()
        val collidingPermSet = LinkedHashSet<String>()
        val takenAuthorities = HashSet<String>()
        val takenPermissions = HashSet<String>()

        val installedFlags = PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS
        val installed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(installedFlags.toLong()))
        } else {
            pm.getInstalledPackages(installedFlags)
        }

        for (pkg in installed) {
            if (pkg.packageName == expectedPackage) continue
            pkg.providers?.forEach { p ->
                p.authority?.split(';')?.forEach { tok ->
                    val t = tok.trim()
                    if (t.isNotEmpty()) {
                        takenAuthorities.add(t)
                        if (t in apkAuthorities) {
                            collidingAuthSet.add(t)
                            authorityCollisions.add("$t (owned by ${pkg.packageName})")
                        }
                    }
                }
            }
            pkg.permissions?.forEach { perm ->
                val n = perm.name
                if (!n.isNullOrBlank()) {
                    takenPermissions.add(n)
                    if (n in apkPermissions) {
                        collidingPermSet.add(n)
                        permissionCollisions.add("$n (owned by ${pkg.packageName})")
                    }
                }
            }
        }

        val diag = buildString {
            append("PM=${archiveInfo.packageName}")
            if (authorityCollisions.isNotEmpty()) append(" | AuthCollisions=$authorityCollisions")
            if (permissionCollisions.isNotEmpty()) append(" | PermCollisions=$permissionCollisions")
        }

        return DeviceVerificationResult(
            parsedByAndroidPackageManager = archiveInfo.packageName == expectedPackage,
            parsedPackageName = archiveInfo.packageName,
            authorityCollisions = authorityCollisions,
            permissionCollisions = permissionCollisions,
            diagnostics = diag,
            collidingAuthorities = collidingAuthSet,
            collidingPermissions = collidingPermSet,
            takenAuthoritiesOnDevice = takenAuthorities,
            takenPermissionsOnDevice = takenPermissions
        )
    }

    @Suppress("DEPRECATION")
    fun listInstalledApplications(
        cachedByPackage: Map<String, CachedAppSummary> = emptyMap(),
        excludePackageName: String = context.packageName
    ): List<InstalledAppItem> {
        val pm = context.packageManager
        val installed = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getInstalledPackages(0)
        }
        val list = ArrayList<InstalledAppItem>(installed.size)

        for (pkgInfo in installed) {
            val pkgName = pkgInfo.packageName
            if (pkgName == excludePackageName) continue
            val app = pkgInfo.applicationInfo ?: continue
            val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (app.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val isPureSystem = isSystem && !isUpdatedSystem

            // For pure system apps, only list entries that actually expose a launcher activity
            val hasLauncher = if (isPureSystem) {
                runCatching { pm.getLaunchIntentForPackage(pkgName) != null }.getOrDefault(false)
            } else {
                true
            }
            if (isPureSystem && !hasLauncher) continue

            val sharedUid = pkgInfo.sharedUserId.orEmpty()
            val unclonableReason = when {
                isPureSystem && sharedUid.startsWith("android.uid.") ->
                    "System UID ($sharedUid)"
                isPureSystem && pkgName.startsWith("com.android.systemui") ->
                    "Core system UI"
                isPureSystem && pkgName.startsWith("com.android.providers.") ->
                    "Core system provider"
                else -> null
            }
            val isClonable = unclonableReason == null

            try {
                val verCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    pkgInfo.longVersionCode
                } else {
                    pkgInfo.versionCode.toLong()
                }
                val cached = cachedByPackage[pkgName]
                val splitPaths = app.splitSourceDirs?.toList() ?: emptyList()
                val isFreshCache = cached != null &&
                    cached.versionCode == verCode &&
                    cached.lastUpdateTime == pkgInfo.lastUpdateTime &&
                    cached.totalSizeBytes > 0L

                val label = if (isFreshCache && cached.appLabel.isNotBlank()) {
                    cached.appLabel
                } else {
                    pm.getApplicationLabel(app).toString()
                }
                val totalBytes = if (isFreshCache) {
                    cached.totalSizeBytes
                } else {
                    var sum = File(app.sourceDir).length()
                    for (splitPath in splitPaths) {
                        sum += File(splitPath).length()
                    }
                    sum
                }

                list.add(
                    InstalledAppItem(
                        packageName = pkgName,
                        label = label,
                        versionName = pkgInfo.versionName ?: "1.0",
                        versionCode = verCode,
                        sourcePath = app.sourceDir,
                        splitSourceDirs = splitPaths,
                        isSplitApp = splitPaths.isNotEmpty(),
                        fileSizeBytes = totalBytes,
                        lastUpdateTime = pkgInfo.lastUpdateTime,
                        isSystem = isSystem,
                        isUpdatedSystem = isUpdatedSystem,
                        isClonable = isClonable,
                        unclonableReason = unclonableReason
                    )
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
        val collator = java.text.Collator.getInstance(java.util.Locale.getDefault())
        return list.sortedWith { a, b -> collator.compare(a.label, b.label) }
    }

    data class CachedAppSummary(
        val versionCode: Long,
        val lastUpdateTime: Long,
        val appLabel: String,
        val totalSizeBytes: Long
    )

    data class InstalledAppItem(
        val packageName: String,
        val label: String,
        val versionName: String,
        val versionCode: Long,
        val sourcePath: String,
        val splitSourceDirs: List<String>,
        val isSplitApp: Boolean,
        val fileSizeBytes: Long,
        val lastUpdateTime: Long = 0L,
        val isSystem: Boolean = false,
        val isUpdatedSystem: Boolean = false,
        val isClonable: Boolean = true,
        val unclonableReason: String? = null
    ) {
        val splitCount: Int get() = splitSourceDirs.size
    }

    companion object {
        val DEX_REGEX = Regex("^classes\\d*\\.dex$")
    }
}
