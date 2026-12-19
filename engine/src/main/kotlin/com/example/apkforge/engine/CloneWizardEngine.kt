package com.example.apkforge.engine

import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.model.SplitMergeConfig
import com.example.apkforge.model.StageResult
import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import java.io.File
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * End-to-end APK Cloning and Re-Signing Engine:
 * - Single-pass ZIP64-capable streaming packaging + 4B/16KB alignment via StreamingApkWriter
 * - Structural binary AndroidManifest.xml rewriting + resources.arsc package name update
 * - Optional launcher icon transformation (look mode, custom colors, tint intensity, baked shapes)
 * - Cryptographically signs with Google apksig (v1, v2, v3) and verifies output
 */
class CloneWizardEngine(
    private val iconRasterizer: IconRasterizer? = null
) {

    private val xmlEngine = BinaryXmlEngine()
    private val signerService = ApkSignerService()

    enum class PackageIdError {
        EMPTY,
        TOO_LONG,
        FEWER_THAN_TWO_SEGMENTS,
        EMPTY_SEGMENT,
        INVALID_SEGMENT_SYNTAX
    }

    data class CloneResult(
        val outputApk: File,
        val originalPackageId: String,
        val clonedPackageId: String,
        val newLabel: String,
        val originalSizeBytes: Long,
        val finalSizeBytes: Long,
        val signerFingerprint: String,
        val verificationMessage: String,
        val v1Verified: Boolean,
        val v2Verified: Boolean,
        val v3Verified: Boolean,
        val badgedIconCount: Int = 0
    )

    data class ResignResult(
        val outputApk: File,
        val packageId: String,
        val finalSizeBytes: Long,
        val signerFingerprint: String,
        val verificationMessage: String,
        val aligned16kEntries: Int,
        val aligned4bEntries: Int
    )

    companion object {
        const val MAX_PACKAGE_ID_LENGTH = 255
        private val JAVA_IDENTIFIER_REGEX = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")

        fun validatePackageIdError(packageId: String): PackageIdError? {
            if (packageId.isBlank()) return PackageIdError.EMPTY
            if (packageId.length > MAX_PACKAGE_ID_LENGTH) return PackageIdError.TOO_LONG
            val segments = packageId.split('.')
            if (segments.size < 2) return PackageIdError.FEWER_THAN_TWO_SEGMENTS
            for (seg in segments) {
                if (seg.isEmpty()) return PackageIdError.EMPTY_SEGMENT
                if (!seg.matches(JAVA_IDENTIFIER_REGEX)) {
                    return PackageIdError.INVALID_SEGMENT_SYNTAX
                }
            }
            return null
        }

        fun validatePackageId(packageId: String): String? {
            return when (validatePackageIdError(packageId)) {
                null -> null
                PackageIdError.EMPTY -> "Package ID cannot be empty"
                PackageIdError.TOO_LONG -> "Package ID cannot exceed $MAX_PACKAGE_ID_LENGTH characters"
                PackageIdError.FEWER_THAN_TWO_SEGMENTS -> "Package ID must contain at least two segments (e.g., com.example.app)"
                PackageIdError.EMPTY_SEGMENT -> "Package ID segment cannot be empty"
                PackageIdError.INVALID_SEGMENT_SYNTAX -> "Segments must start with a letter or underscore and contain only letters, digits, or underscores"
            }
        }

        fun autoSelectTargetAbis(
            deviceAbis: List<String>,
            availableBundleAbis: List<String>
        ): Set<String> {
            if (availableBundleAbis.isEmpty()) return emptySet()
            val matched = deviceAbis.filter { it in availableBundleAbis }.toSet()
            return matched.ifEmpty { availableBundleAbis.toSet() }
        }
    }

    fun cloneApk(
        sourceApk: File,
        config: CloneConfig,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        outputDir: File,
        cancellationToken: CancellationToken? = null,
        onProgress: ((StageResult.Progress) -> Unit)? = null
    ): CloneResult {
        val validationErr = validatePackageId(config.newPackageId)
        if (validationErr != null) {
            throw IllegalArgumentException("Invalid target Package ID: $validationErr")
        }
        if (config.newPackageId == config.originalPackageId) {
            throw IllegalArgumentException("New Package ID must differ from the original Package ID")
        }
        if (!config.enableV1Signing && !config.enableV2Signing && !config.enableV3Signing) {
            throw IllegalArgumentException("At least one APK signature scheme (v1, v2, or v3) must be enabled")
        }

        outputDir.mkdirs()
        val stageDir = File(outputDir, "stage_clone_${System.currentTimeMillis()}").apply { mkdirs() }
        val alignedApk = File(stageDir, "aligned_clone.apk")
        val finalApk = resolveUniqueOutputFile(outputDir, "${config.newPackageId}.apk")

        try {
            onProgress?.invoke(
                StageResult.Progress(
                    stageName = "Extracting & Inspecting",
                    currentProgress = 1,
                    totalProgress = 4,
                    details = "Reading source archive ${sourceApk.name}..."
                )
            )

            var parsedMinSdk = 26
            var badgedCount = 0

            ZipCompat.openZip(sourceApk).use { inZip ->
                val entries = inZip.entries.toList()
                val manifestEntry = inZip.getEntry("AndroidManifest.xml")
                    ?: throw IllegalStateException("Source APK missing AndroidManifest.xml")

                val arscEntryOrig = inZip.getEntry("resources.arsc")
                var origArscBytes: ByteArray? = arscEntryOrig?.let { e ->
                    inZip.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
                }
                val rawManifest = inZip.getInputStream(manifestEntry).use { ZipSafety.readBytesBounded(it) }
                val parsedOrig = rawManifest.inputStream().use { xmlEngine.parse(it, origArscBytes) }
                parsedMinSdk = parsedOrig.minSdk.coerceIn(1, 36)

                val customLabelClean = config.newLabel.takeIf { it.isNotBlank() && it != config.originalLabel }
                val manifestResult = xmlEngine.rewriteManifestWithReferences(
                    rawManifest,
                    BinaryXmlEngine.RewriteConfig(
                        oldPackageName = config.originalPackageId,
                        newPackageName = config.newPackageId,
                        rewriteAuthorities = config.rewriteAuthorities,
                        stripSplitMetadata = true,
                        customLabel = customLabelClean,
                        newVersionName = config.newVersionName.takeIf { it.isNotBlank() && it != config.originalVersionName },
                        newVersionCode = config.newVersionCode.takeIf { it != config.originalVersionCode },
                        stripSharedUserId = true,
                        removePermissions = config.removePermissions,
                        expandRelativeClasses = true,
                        remapCustomActions = true,
                        forcedAuthorityRemaps = config.forcedAuthorityRemaps,
                        forcedPermissionRemaps = config.forcedPermissionRemaps
                    )
                )
                val rewrittenManifest = manifestResult.bytes

                val allReferencedStringIds = LinkedHashSet<Int>(manifestResult.referencedStringIds)
                val allAuthorityStringIds = LinkedHashSet<Int>(manifestResult.authorityStringIds)
                val patchedResXmls = HashMap<String, ByteArray>()

                for (entry in entries) {
                    cancellationToken?.throwIfCancelled()
                    if (entry.isDirectory) continue
                    if (entry.name.startsWith("res/xml/") && entry.name.endsWith(".xml", ignoreCase = true)) {
                        val rawXml = inZip.getInputStream(entry).use {
                            ZipSafety.readBytesBounded(it, 4 * 1024 * 1024, entry.compressedSize, cancellationToken)
                        }
                        val xmlRes = xmlEngine.rewriteResXmlWithReferences(
                            xmlBytes = rawXml,
                            oldPackageName = config.originalPackageId,
                            newPackageName = config.newPackageId,
                            forcedAuthorityRemaps = config.forcedAuthorityRemaps,
                            forcedPermissionRemaps = config.forcedPermissionRemaps
                        )
                        allReferencedStringIds.addAll(xmlRes.referencedStringIds)
                        allAuthorityStringIds.addAll(xmlRes.authorityStringIds)
                        if (xmlRes.bytes != null) {
                            patchedResXmls[entry.name] = xmlRes.bytes
                        }
                    }
                }

                onProgress?.invoke(
                    StageResult.Progress(
                        stageName = "Rewriting & Aligning Archive",
                        currentProgress = 2,
                        totalProgress = 4,
                        details = "Remapping '${config.originalPackageId}' -> '${config.newPackageId}' in single streaming pass..."
                    )
                )

                val customImageBytes = if (config.iconLookMode == IconLookMode.CUSTOM_IMAGE && !config.customIconPath.isNullOrBlank()) {
                    val f = File(config.customIconPath)
                    if (f.exists() && f.length() > 0) f.readBytes() else null
                } else {
                    null
                }

                val sourcePreviewBytes = config.sourceIconPreviewPath?.takeIf { it.isNotBlank() }?.let { path ->
                    val f = File(path)
                    if (f.exists() && f.length() > 0) f.readBytes() else null
                }

                val badgeColor = parseHexColor(config.badgeColorHex)
                val customBgColor = parseHexColor(config.backgroundColorHex)
                val effectiveTint = config.tintIntensity.coerceIn(0.15f, 1.0f)
                val iconMode = when {
                    config.iconLookMode == IconLookMode.CUSTOM_IMAGE && customImageBytes != null -> IconLookMode.CUSTOM_IMAGE
                    badgeColor != null && (config.iconLookMode == IconLookMode.SAFE_ZONE_BADGE || config.iconLookMode == IconLookMode.TINT_RECOLOR) ->
                        config.iconLookMode
                    else -> IconLookMode.NONE
                }
                val hasIconCustomization = iconMode != IconLookMode.NONE ||
                    config.iconShape != IconShape.ORIGINAL ||
                    customBgColor != null

                val iconPlan = if (hasIconCustomization) {
                    LauncherIconEngine.buildTransformPlan(
                        inZip = inZip,
                        iconResIds = parsedOrig.iconResIds,
                        arscBytes = origArscBytes,
                        mode = iconMode,
                        accentColorArgb = badgeColor ?: 0xFF22D3EE.toInt(),
                        tintIntensity = effectiveTint,
                        customBgColorArgb = customBgColor,
                        shape = config.iconShape
                    )
                } else {
                    null
                }

                val cachedFgRasterBytes = iconPlan?.primaryForegroundRasterPath?.let { p ->
                    inZip.getEntry(p)?.let { e -> inZip.getInputStream(e).use { ZipSafety.readBytesBounded(it) } }
                } ?: sourcePreviewBytes
                val cachedBgRasterBytes = iconPlan?.primaryBackgroundRasterPath?.let { p ->
                    inZip.getEntry(p)?.let { e -> inZip.getInputStream(e).use { ZipSafety.readBytesBounded(it) } }
                }

                StreamingApkWriter(
                    outputFile = alignedApk,
                    enable16KbSoAlignment = config.enable16KbAlignment,
                    cancellationToken = cancellationToken
                ).use { writer ->
                    writer.writeBytesEntry("AndroidManifest.xml", rewrittenManifest, forceStored = false)

                    val combinedPathOverrides = LinkedHashMap<String, String>().apply {
                        if (iconPlan != null) {
                            putAll(iconPlan.xmlToCustomPngPaths)
                            putAll(iconPlan.xmlToShapedPngPaths)
                        }
                    }

                    for (entry in entries) {
                        cancellationToken?.throwIfCancelled()
                        if (entry.isDirectory) continue
                        if (entry.name == "AndroidManifest.xml") continue
                        if (isSignatureMetaInfEntry(entry.name)) continue

                        if (entry.name == "resources.arsc") {
                            val arscRaw = origArscBytes ?: inZip.getInputStream(entry).use { ZipSafety.readBytesBounded(it) }
                            origArscBytes = null
                            val colorOverrides = iconPlan?.colorOverrides ?: emptyMap()
                            val rewrittenArsc = xmlEngine.rewriteArscForClone(
                                arscBytes = arscRaw,
                                oldPackage = config.originalPackageId,
                                newPackage = config.newPackageId,
                                customLabel = customLabelClean,
                                labelResId = parsedOrig.labelResId.takeIf { it != 0 },
                                colorOverrides = colorOverrides,
                                filePathOverrides = combinedPathOverrides,
                                referencedIdentityStringIds = allReferencedStringIds,
                                authorityStringIds = allAuthorityStringIds,
                                forcedAuthorityRemaps = config.forcedAuthorityRemaps,
                                forcedPermissionRemaps = config.forcedPermissionRemaps
                            )
                            badgedCount += colorOverrides.size
                            writer.writeBytesEntry("resources.arsc", rewrittenArsc, forceStored = true)
                        } else if (patchedResXmls.containsKey(entry.name)) {
                            val patchedXml = patchedResXmls[entry.name] ?: continue
                            writer.writeBytesEntry(
                                entryName = entry.name,
                                bytes = patchedXml,
                                forceStored = (entry.method == java.util.zip.ZipEntry.STORED)
                            )
                        } else if (iconPlan != null &&
                            iconRasterizer != null &&
                            iconPlan.xmlToShapedPngPaths.containsKey(entry.name)
                        ) {
                            val targetPngPath = iconPlan.xmlToShapedPngPaths[entry.name] ?: entry.name
                            val bakedPng = iconRasterizer.bakeShapedIcon(
                                foregroundBytes = cachedFgRasterBytes,
                                backgroundBytes = cachedBgRasterBytes,
                                backgroundColorArgb = iconPlan.primaryAdaptiveBgColorArgb,
                                mode = iconMode,
                                accentColorArgb = badgeColor ?: 0xFF22D3EE.toInt(),
                                tintIntensity = effectiveTint,
                                shape = config.iconShape,
                                targetSizePx = 192,
                                customImageBytes = customImageBytes
                            )
                            if (bakedPng != null) {
                                badgedCount++
                                writer.writeBytesEntry(
                                    entryName = targetPngPath,
                                    bytes = bakedPng,
                                    forceStored = true
                                )
                            } else {
                                writer.copyFromZip(inZip, entry, forceStoredForSo = config.enable16KbAlignment)
                            }
                        } else if (iconPlan != null &&
                            iconMode == IconLookMode.CUSTOM_IMAGE &&
                            customImageBytes != null &&
                            iconRasterizer != null &&
                            iconPlan.xmlToCustomPngPaths.containsKey(entry.name)
                        ) {
                            val targetPngPath = iconPlan.xmlToCustomPngPaths[entry.name] ?: entry.name
                            val renderedPng = iconRasterizer.renderCustomIcon(
                                customImageBytes = customImageBytes,
                                entryName = targetPngPath,
                                origEntryBytes = null,
                                shape = config.iconShape
                            )
                            if (renderedPng != null) {
                                badgedCount++
                                writer.writeBytesEntry(
                                    entryName = targetPngPath,
                                    bytes = renderedPng,
                                    forceStored = true
                                )
                            } else {
                                writer.copyFromZip(inZip, entry, forceStoredForSo = config.enable16KbAlignment)
                            }
                        } else if (iconPlan != null &&
                            entry.name.endsWith(".xml", ignoreCase = true) &&
                            (entry.name in iconPlan.vectorBadgePaths ||
                                entry.name in iconPlan.vectorTintPaths ||
                                entry.name in iconPlan.adaptiveXmlTintPaths)
                        ) {
                            val rawIconXml = inZip.getInputStream(entry).use { ZipSafety.readBytesBounded(it) }
                            val patchedIconXml = LauncherIconEngine.transformVectorOrAdaptiveXml(
                                xmlBytes = rawIconXml,
                                entryName = entry.name,
                                plan = iconPlan,
                                mode = iconMode,
                                accentColorArgb = badgeColor ?: 0xFF22D3EE.toInt(),
                                tintIntensity = effectiveTint,
                                customBgColorArgb = customBgColor
                            )
                            if (patchedIconXml != null) {
                                badgedCount++
                                writer.writeBytesEntry(
                                    entryName = entry.name,
                                    bytes = patchedIconXml,
                                    forceStored = (entry.method == java.util.zip.ZipEntry.STORED)
                                )
                            } else {
                                writer.copyFromZip(inZip, entry, forceStoredForSo = config.enable16KbAlignment)
                            }
                        } else if (iconPlan != null &&
                            iconMode == IconLookMode.CUSTOM_IMAGE &&
                            customImageBytes != null &&
                            iconRasterizer != null &&
                            entry.name in iconPlan.rasterIconPaths
                        ) {
                            val origBytes = inZip.getInputStream(entry).use { ZipSafety.readBytesBounded(it) }
                            val rendered = iconRasterizer.renderCustomIcon(
                                customImageBytes = customImageBytes,
                                entryName = entry.name,
                                origEntryBytes = origBytes,
                                shape = config.iconShape
                            )
                            if (rendered != null) {
                                badgedCount++
                                writer.writeBytesEntry(
                                    entryName = entry.name,
                                    bytes = rendered,
                                    forceStored = (entry.method == java.util.zip.ZipEntry.STORED)
                                )
                            } else {
                                writer.copyFromZip(inZip, entry, forceStoredForSo = config.enable16KbAlignment)
                            }
                        } else if (iconPlan != null &&
                            iconRasterizer != null &&
                            entry.name in iconPlan.rasterIconPaths &&
                            (badgeColor != null || config.iconShape != IconShape.ORIGINAL)
                        ) {
                            val rawIcon = inZip.getInputStream(entry).use { ZipSafety.readBytesBounded(it) }
                            val transformed = iconRasterizer.transformIcon(
                                rawBytes = rawIcon,
                                entryName = entry.name,
                                mode = iconMode,
                                colorArgb = badgeColor ?: 0xFF22D3EE.toInt(),
                                tintIntensity = effectiveTint,
                                shape = config.iconShape
                            )
                            if (transformed != null) {
                                badgedCount++
                                writer.writeBytesEntry(
                                    entryName = entry.name,
                                    bytes = transformed,
                                    forceStored = (entry.method == java.util.zip.ZipEntry.STORED)
                                )
                            } else {
                                writer.copyFromZip(inZip, entry, forceStoredForSo = config.enable16KbAlignment)
                            }
                        } else {
                            writer.copyFromZip(inZip, entry, forceStoredForSo = config.enable16KbAlignment)
                        }
                    }

                    writer.finish()
                }
            }

            onProgress?.invoke(
                StageResult.Progress(
                    stageName = "Signing & Verifying",
                    currentProgress = 3,
                    totalProgress = 4,
                    details = "Cryptographically signing with Google apksig (${
                        listOfNotNull(
                            "v1".takeIf { config.enableV1Signing || parsedMinSdk < 24 },
                            "v2".takeIf { config.enableV2Signing },
                            "v3".takeIf { config.enableV3Signing }
                        ).joinToString("+")
                    })..."
                )
            )
            val signReport = signerService.sign(
                ApkSignerService.SignParams(
                    inputApk = alignedApk,
                    outputApk = finalApk,
                    privateKey = privateKey,
                    certificate = certificate,
                    keyAlias = config.signingKeyAlias,
                    minSdk = parsedMinSdk,
                    enableV1 = config.enableV1Signing,
                    enableV2 = config.enableV2Signing,
                    enableV3 = config.enableV3Signing
                )
            )

            onProgress?.invoke(
                StageResult.Progress(
                    stageName = "Post-Build Verification",
                    currentProgress = 4,
                    totalProgress = 4,
                    details = "Verifying package structure and signature schemes..."
                )
            )

            val verification = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = finalApk,
                expectedPackage = config.newPackageId,
                oldPackage = config.originalPackageId,
                expectAuthoritiesRemapped = config.rewriteAuthorities
            )
            if (!verification.isPassed) {
                finalApk.delete()
                throw IllegalStateException("Post-build verification failed: ${verification.diagnostics}")
            }

            return CloneResult(
                outputApk = finalApk,
                originalPackageId = config.originalPackageId,
                clonedPackageId = config.newPackageId,
                newLabel = config.newLabel,
                originalSizeBytes = sourceApk.length(),
                finalSizeBytes = finalApk.length(),
                signerFingerprint = signReport.certSha256Fingerprint,
                verificationMessage = verification.diagnostics,
                v1Verified = signReport.v1Verified,
                v2Verified = signReport.v2Verified,
                v3Verified = signReport.v3Verified,
                badgedIconCount = badgedCount
            )
        } finally {
            stageDir.deleteRecursively()
        }
    }

    /**
     * Chains SplitMergerEngine (AntiSplit merge + manifest/ARSC consolidation) into CloneWizardEngine
     * so split bundles (.apks/.apkm/.xapk) or split installed apps clone cleanly in one pipeline.
     */
    fun cloneSplitSet(
        splitInfo: SplitMergerEngine.SplitSetInfo,
        splitConfig: SplitMergeConfig,
        cloneConfig: CloneConfig,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        outputDir: File,
        cancellationToken: CancellationToken? = null,
        onProgress: ((StageResult.Progress) -> Unit)? = null
    ): CloneResult {
        outputDir.mkdirs()
        val stageDir = File(outputDir, "stage_bundle_clone_${System.currentTimeMillis()}").apply { mkdirs() }
        val mergedStagingApk = File(stageDir, "merged_universal_unsigned.apk")

        return try {
            val merger = SplitMergerEngine()
            merger.mergeToAlignedStagingApk(
                splitInfo = splitInfo,
                config = splitConfig.copy(removeSplitMetadata = true),
                stagingApkOut = mergedStagingApk,
                cancellationToken = cancellationToken
            ) { mergeProg ->
                onProgress?.invoke(
                    StageResult.Progress(
                        stageName = "Consolidating Split Bundle",
                        currentProgress = 1,
                        totalProgress = 5,
                        details = mergeProg.details
                    )
                )
            }

            cloneApk(
                sourceApk = mergedStagingApk,
                config = cloneConfig,
                privateKey = privateKey,
                certificate = certificate,
                outputDir = outputDir,
                cancellationToken = cancellationToken
            ) { cloneProg ->
                onProgress?.invoke(
                    StageResult.Progress(
                        stageName = cloneProg.stageName,
                        currentProgress = (cloneProg.currentProgress + 1).coerceAtMost(5),
                        totalProgress = 5,
                        details = cloneProg.details
                    )
                )
            }
        } finally {
            stageDir.deleteRecursively()
        }
    }

    /**
     * Quick Re-Sign & 16KB Align utility in a single streaming ZIP pass + single apksig sign pass.
     */
    fun resignAndAlignApk(
        sourceApk: File,
        packageIdHint: String,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        keyAlias: String,
        outputDir: File,
        cancellationToken: CancellationToken? = null,
        onProgress: ((StageResult.Progress) -> Unit)? = null
    ): ResignResult {
        outputDir.mkdirs()
        val stageDir = File(outputDir, "stage_resign_${System.currentTimeMillis()}").apply { mkdirs() }
        val alignedApk = File(stageDir, "aligned.apk")
        val safePkg = packageIdHint.ifBlank { sourceApk.nameWithoutExtension }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val finalApk = resolveUniqueOutputFile(outputDir, "${safePkg}_resigned.apk")

        try {
            onProgress?.invoke(
                StageResult.Progress("Stripping Signatures & 16KB Aligning", 1, 3, "Streaming entries without legacy META-INF signatures...")
            )
            var minSdk = 26
            var resolvedPkg = packageIdHint

            val alignSummary = ZipCompat.openZip(sourceApk).use { inZip ->
                inZip.getEntry("AndroidManifest.xml")?.let { m ->
                    val parsed = inZip.getInputStream(m).use { xmlEngine.parse(it) }
                    minSdk = parsed.minSdk.coerceIn(1, 36)
                    if (parsed.packageName.isNotBlank()) resolvedPkg = parsed.packageName
                }
                StreamingApkWriter(
                    outputFile = alignedApk,
                    enable16KbSoAlignment = true,
                    cancellationToken = cancellationToken
                ).use { writer ->
                    for (entry in inZip.entries) {
                        cancellationToken?.throwIfCancelled()
                        if (entry.isDirectory || isSignatureMetaInfEntry(entry.name)) continue
                        writer.copyFromZip(inZip, entry, forceStoredForSo = true)
                    }
                    writer.finish()
                }
            }

            onProgress?.invoke(
                StageResult.Progress("Signing (v1 + v2 + v3)", 2, 3, "Signing with key '$keyAlias' via Google apksig...")
            )
            val signReport = signerService.sign(
                ApkSignerService.SignParams(
                    inputApk = alignedApk,
                    outputApk = finalApk,
                    privateKey = privateKey,
                    certificate = certificate,
                    keyAlias = keyAlias,
                    minSdk = minSdk,
                    enableV1 = true,
                    enableV2 = true,
                    enableV3 = true
                )
            )

            val postVerify = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = finalApk,
                expectedPackage = resolvedPkg
            )
            if (!postVerify.isPassed) {
                finalApk.delete()
                throw IllegalStateException("Post-build verification failed: ${postVerify.diagnostics}")
            }

            onProgress?.invoke(
                StageResult.Progress("Verified", 3, 3, postVerify.diagnostics)
            )

            return ResignResult(
                outputApk = finalApk,
                packageId = resolvedPkg,
                finalSizeBytes = finalApk.length(),
                signerFingerprint = signReport.certSha256Fingerprint,
                verificationMessage = postVerify.diagnostics,
                aligned16kEntries = alignSummary.aligned16kEntries,
                aligned4bEntries = alignSummary.aligned4bEntries
            )
        } finally {
            stageDir.deleteRecursively()
        }
    }

    private fun isSignatureMetaInfEntry(name: String): Boolean {
        return name.startsWith("META-INF/") &&
            (name.endsWith(".SF", ignoreCase = true) ||
                name.endsWith(".RSA", ignoreCase = true) ||
                name.endsWith(".DSA", ignoreCase = true) ||
                name.endsWith(".EC", ignoreCase = true) ||
                name.endsWith(".MF", ignoreCase = true))
    }

    private fun resolveUniqueOutputFile(dir: File, desiredName: String): File {
        var candidate = File(dir, desiredName)
        if (!candidate.exists()) return candidate
        val stem = desiredName.substringBeforeLast('.')
        var n = 2
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$n.apk")
            n++
        }
        return candidate
    }

    private fun parseHexColor(hex: String?): Int? {
        if (hex.isNullOrBlank()) return null
        return try {
            val clean = hex.removePrefix("#")
            val parsed = clean.toLong(16)
            if (clean.length == 6) (0xFF000000L or parsed).toInt() else parsed.toInt()
        } catch (_: Throwable) {
            null
        }
    }
}
