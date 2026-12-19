package com.example.apkforge.engine

import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.SplitMergeConfig
import com.example.apkforge.model.StageResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/**
 * SplitMergerEngine implementing AntiSplit single-APK consolidation (Mode B) and
 * filtered/signed split-set preparation (Mode A).
 *
 * Uses strict manifest split-attribute detection (no filename heuristics), ARSCLib
 * manifest + resources.arsc merging, non-signature META-INF preservation, DEX renumbering,
 * ZipSafety bounds, and single-pass StreamingApkWriter alignment.
 */
class SplitMergerEngine {

    private val xmlEngine = BinaryXmlEngine()
    private val signerService = ApkSignerService()
    private val json = Json { ignoreUnknownKeys = true }

    data class SplitSetInfo(
        val baseApk: File,
        val configSplits: List<File>,
        val featureSplits: List<File>,
        val packageName: String,
        val versionCode: Long,
        val availableAbis: List<String>,
        val archiveType: ArchiveType = ArchiveType.APKS,
        val appLabel: String = "",
        val versionName: String = "1.0",
        val obbFiles: List<String> = emptyList(),
        val hasTocPb: Boolean = false,
        val hasXapkManifest: Boolean = false,
        val hasApkmInfo: Boolean = false,
        val signerFingerprints: List<String> = emptyList(),
        val splitRelativePaths: Map<String, String> = emptyMap(),
        val lazyContainerPathOrUri: String? = null,
        val baseEntryName: String? = null,
        val lazyConfigSplitEntries: List<String> = emptyList(),
        val lazyFeatureSplitEntries: List<String> = emptyList(),
        val lazySplitAbisByEntry: Map<String, Set<String>> = emptyMap()
    ) {
        val totalSplitCount: Int
            get() = configSplits.size + featureSplits.size + lazyConfigSplitEntries.size + lazyFeatureSplitEntries.size
    }

    data class MergeResult(
        val outputApk: File,
        val appLabel: String,
        val versionName: String,
        val mergedDexCount: Int,
        val mergedAbis: List<String>,
        val originalTotalSize: Long,
        val finalSizeBytes: Long,
        val signerFingerprint: String,
        val verificationMessage: String
    )

    data class PreparedSplitSet(
        val baseApk: File,
        val splitApks: List<File>,
        val packageName: String,
        val versionCode: Long,
        val signerFingerprint: String,
        val diagnostics: String
    )

    internal data class MergeStagingResult(
        val alignedApk: File,
        val minSdk: Int,
        val mergedDexCount: Int,
        val mergedAbis: List<String>,
        val originalTotalSize: Long
    )

    enum class SplitKind {
        BASE,
        CONFIG,
        FEATURE
    }

    fun classifySplitManifest(parsed: BinaryXmlEngine.ParsedManifest): SplitKind {
        val splitName = parsed.splitName
        if (splitName.isNullOrBlank()) return SplitKind.BASE
        if (parsed.isFeatureSplit) return SplitKind.FEATURE
        if (parsed.configForSplit != null) return SplitKind.CONFIG
        return if (splitName.startsWith("config.") ||
            splitName.startsWith("split_config.") ||
            splitName.contains(".config.")
        ) {
            SplitKind.CONFIG
        } else {
            SplitKind.FEATURE
        }
    }

    fun buildInstalledSplitSetInfo(
        baseApk: File,
        splitApks: List<File>,
        packageName: String,
        versionCode: Long,
        appLabel: String,
        versionName: String,
        baseAbis: List<String> = emptyList()
    ): SplitSetInfo {
        val abis = LinkedHashSet<String>(baseAbis)
        val relMap = LinkedHashMap<String, String>()
        val existingSplits = splitApks.filter { it.exists() }
        existingSplits.forEach { relMap[it.absolutePath] = it.name }

        val workers = existingSplits.size.coerceIn(1, 4)
        val classified: List<Pair<File, Pair<SplitKind, Set<String>>>> = if (workers <= 1) {
            existingSplits.map { sf -> sf to classifySplitFile(sf) }
        } else {
            val pool = Executors.newFixedThreadPool(workers)
            try {
                existingSplits.map { sf ->
                    pool.submit(Callable { sf to classifySplitFile(sf) })
                }.map { it.get() }
            } finally {
                pool.shutdown()
            }
        }

        val configSplits = mutableListOf<File>()
        val featureSplits = mutableListOf<File>()
        for ((sf, info) in classified) {
            val (kind, splitAbis) = info
            abis.addAll(splitAbis)
            when (kind) {
                SplitKind.CONFIG -> configSplits.add(sf)
                SplitKind.FEATURE, SplitKind.BASE -> featureSplits.add(sf)
            }
        }

        return SplitSetInfo(
            baseApk = baseApk,
            configSplits = configSplits,
            featureSplits = featureSplits,
            packageName = packageName,
            versionCode = versionCode,
            availableAbis = abis.toList().sorted(),
            archiveType = ArchiveType.APKS,
            appLabel = appLabel,
            versionName = versionName,
            splitRelativePaths = relMap
        )
    }

    private fun classifySplitFile(sf: File): Pair<SplitKind, Set<String>> {
        val localAbis = HashSet<String>()
        var kind = SplitKind.FEATURE
        runCatching {
            ZipCompat.openZip(sf).use { z ->
                for (e in z.entries) {
                    if (!e.isDirectory && e.name.startsWith("lib/") && e.name.count { it == '/' } >= 2) {
                        val abi = e.name.substringAfter("lib/").substringBefore('/')
                        if (abi.isNotBlank()) localAbis.add(abi)
                    }
                }
                val mEntry = z.getEntry("AndroidManifest.xml")
                if (mEntry != null) {
                    val parsed = z.getInputStream(mEntry).use { xmlEngine.parse(it, null) }
                    kind = classifySplitManifest(parsed)
                }
            }
        }
        return kind to localAbis
    }

    /**
     * Stage A fast split-container inspection over a SeekableByteChannel.
     * Scans only the outer central directory and inner AndroidManifest.xml/ABI headers in-place,
     * extracting ONLY the single base APK to [workDir] and deferring non-base split extraction
     * until clone build time ([extractLazySplitsForBuild]).
     */
    fun inspectSplitContainerInPlace(
        containerChannel: SeekableByteChannel,
        containerDisplayName: String,
        containerSourceRef: String,
        workDir: File,
        detectedType: ArchiveType = ArchiveType.fromFileName(containerDisplayName),
        cancellationToken: CancellationToken? = null,
        onSplitProgress: ((current: Int, total: Int) -> Unit)? = null
    ): SplitSetInfo {
        workDir.mkdirs()
        val obbFiles = mutableListOf<String>()
        var hasTocPb = false
        var hasXapkManifest = false
        var hasApkmInfo = false
        var xapkDeclaredPkg: String? = null
        var xapkDeclaredLabel: String? = null

        val apkEntries = mutableListOf<Pair<org.apache.commons.compress.archivers.zip.ZipArchiveEntry, String>>()

        ZipCompat.openZip(containerChannel, containerDisplayName).use { outerZip ->
            var entryIndex = 0
            for (entry in outerZip.entries) {
                cancellationToken?.throwIfCancelled()
                if (entry.isDirectory) continue
                ZipSafety.checkEntryLimits(
                    entryIndex = entryIndex++,
                    entryName = entry.name,
                    declaredUncompressedSize = entry.size.coerceAtLeast(0L),
                    compressedSize = entry.compressedSize.coerceAtLeast(-1L),
                    runningTotalUncompressed = 0L
                )
                val cleanName = ZipSafety.validateEntryName(entry.name)
                when {
                    cleanName.equals("toc.pb", ignoreCase = true) -> hasTocPb = true
                    cleanName.equals("manifest.json", ignoreCase = true) -> {
                        hasXapkManifest = true
                        val jsonBytes = outerZip.getInputStream(entry).use { ZipSafety.readBytesBounded(it, maxBytes = 2 * 1024 * 1024, cancellationToken = cancellationToken) }
                        runCatching {
                            val root = json.parseToJsonElement(jsonBytes.decodeToString()).jsonObject
                            xapkDeclaredPkg = root["package_name"]?.jsonPrimitive?.content
                            xapkDeclaredLabel = root["name"]?.jsonPrimitive?.content
                            root["expansions"]?.jsonArray?.forEach { exp ->
                                val obbPath = exp.jsonObject["file"]?.jsonPrimitive?.content
                                if (!obbPath.isNullOrBlank() && !obbFiles.contains(obbPath)) {
                                    obbFiles.add(obbPath)
                                }
                            }
                        }
                    }
                    cleanName.equals("info.json", ignoreCase = true) -> hasApkmInfo = true
                    cleanName.endsWith(".apk", ignoreCase = true) -> apkEntries.add(entry to cleanName)
                    cleanName.endsWith(".obb", ignoreCase = true) -> {
                        if (!obbFiles.contains(cleanName)) obbFiles.add(cleanName)
                    }
                }
            }

            if (apkEntries.isEmpty()) {
                throw IllegalArgumentException("Archive contains no APK files: $containerDisplayName")
            }

            val totalSplits = apkEntries.size
            var expectedPackage = ""
            var expectedVersionCode = -1L
            var baseEntryPair: Pair<org.apache.commons.compress.archivers.zip.ZipArchiveEntry, String>? = null
            var baseLabel = ""
            var baseVersionName = "1.0"
            val configEntries = mutableListOf<String>()
            val featureEntries = mutableListOf<String>()
            val abis = LinkedHashSet<String>()
            val splitAbisMap = LinkedHashMap<String, Set<String>>()

            apkEntries.forEachIndexed { idx, (entry, relName) ->
                cancellationToken?.throwIfCancelled()
                onSplitProgress?.invoke(idx + 1, totalSplits)

                val meta = inspectInnerApkMetadata(
                    outerZip = outerZip,
                    outerChannel = containerChannel,
                    entry = entry,
                    relName = relName,
                    cancellationToken = cancellationToken
                )

                if (expectedPackage.isEmpty()) {
                    expectedPackage = meta.manifest.packageName
                    expectedVersionCode = meta.manifest.versionCode
                } else {
                    if (meta.manifest.packageName != expectedPackage) {
                        throw IllegalArgumentException(
                            "Mismatched package in split '$relName': expected '$expectedPackage', got '${meta.manifest.packageName}'"
                        )
                    }
                    if (meta.manifest.versionCode != expectedVersionCode) {
                        throw IllegalArgumentException(
                            "Mismatched versionCode in split '$relName': expected $expectedVersionCode, got ${meta.manifest.versionCode}"
                        )
                    }
                }

                abis.addAll(meta.abis)
                splitAbisMap[relName] = meta.abis

                when (classifySplitManifest(meta.manifest)) {
                    SplitKind.BASE -> {
                        val existingRel = baseEntryPair?.second
                        val currentIsMaster = relName.substringAfterLast('/').equals("base.apk", true) ||
                            relName.substringAfterLast('/').equals("base-master.apk", true)
                        if (baseEntryPair == null || currentIsMaster) {
                            if (existingRel != null && currentIsMaster) {
                                featureEntries.add(existingRel)
                            }
                            baseEntryPair = entry to relName
                            baseLabel = meta.manifest.appLabel
                            baseVersionName = meta.manifest.versionName
                        } else {
                            featureEntries.add(relName)
                        }
                    }
                    SplitKind.CONFIG -> configEntries.add(relName)
                    SplitKind.FEATURE -> featureEntries.add(relName)
                }
            }

            val finalBaseEntry = baseEntryPair
                ?: throw IllegalArgumentException("Split bundle '$containerDisplayName' contains no base APK (every APK declares a split= attribute)")

            if (!xapkDeclaredPkg.isNullOrBlank() && xapkDeclaredPkg != expectedPackage) {
                throw IllegalArgumentException(
                    "XAPK manifest.json package '$xapkDeclaredPkg' disagrees with APK manifest '$expectedPackage'"
                )
            }

            // Extract ONLY the base APK (skipped config/feature splits remain unextracted until build time)
            val baseFile = ZipSafety.resolveSafeEntryPath(workDir, finalBaseEntry.second)
            baseFile.parentFile?.mkdirs()
            outerZip.getInputStream(finalBaseEntry.first).use { inStream ->
                FileOutputStream(baseFile).use { outStream ->
                    ZipSafety.copyBounded(
                        input = inStream,
                        output = outStream,
                        compressedSize = finalBaseEntry.first.compressedSize.coerceAtLeast(-1L),
                        cancellationToken = cancellationToken
                    )
                }
            }

            configEntries.remove(finalBaseEntry.second)
            featureEntries.remove(finalBaseEntry.second)

            return SplitSetInfo(
                baseApk = baseFile,
                configSplits = emptyList(),
                featureSplits = emptyList(),
                packageName = expectedPackage,
                versionCode = expectedVersionCode,
                availableAbis = abis.toList().sorted(),
                archiveType = if (detectedType == ArchiveType.UNKNOWN) ArchiveType.APKS else detectedType,
                appLabel = baseLabel.ifBlank { xapkDeclaredLabel ?: expectedPackage.substringAfterLast('.') },
                versionName = baseVersionName,
                obbFiles = obbFiles,
                hasTocPb = hasTocPb,
                hasXapkManifest = hasXapkManifest,
                hasApkmInfo = hasApkmInfo,
                lazyContainerPathOrUri = containerSourceRef,
                baseEntryName = finalBaseEntry.second,
                lazyConfigSplitEntries = configEntries,
                lazyFeatureSplitEntries = featureEntries,
                lazySplitAbisByEntry = splitAbisMap
            )
        }
    }

    private data class InnerApkMeta(
        val manifest: BinaryXmlEngine.ParsedManifest,
        val abis: Set<String>
    )

    private fun inspectInnerApkMetadata(
        outerZip: ApacheZipFile,
        outerChannel: SeekableByteChannel,
        entry: org.apache.commons.compress.archivers.zip.ZipArchiveEntry,
        relName: String,
        cancellationToken: CancellationToken?
    ): InnerApkMeta {
        // Fast zero-copy path when inner APK is STORED in outer archive: inspect only its central directory + AndroidManifest.xml
        if (entry.method == ZipEntry.STORED && entry.dataOffset > 0L && entry.size >= 22L) {
            runCatching {
                SliceSeekableByteChannel(outerChannel, entry.dataOffset, entry.size).use { slice ->
                    ZipCompat.openZip(slice, relName).use { innerZip ->
                        val abis = HashSet<String>()
                        for (e in innerZip.entries) {
                            if (!e.isDirectory && e.name.startsWith("lib/") && e.name.count { it == '/' } >= 2) {
                                val abi = e.name.substringAfter("lib/").substringBefore('/')
                                if (abi.isNotBlank()) abis.add(abi)
                            }
                        }
                        val mEntry = innerZip.getEntry("AndroidManifest.xml")
                            ?: throw IllegalArgumentException("Missing AndroidManifest.xml in $relName")
                        val manifestBytes = innerZip.getInputStream(mEntry).use {
                            ZipSafety.readBytesBounded(it, maxBytes = 8 * 1024 * 1024, cancellationToken = cancellationToken)
                        }
                        val parsed = ByteArrayInputStream(manifestBytes).use { xmlEngine.parse(it, null) }
                        return InnerApkMeta(parsed, abis)
                    }
                }
            }
        }

        // Compressed inner APK fallback: scan ZipInputStream in-memory without writing split APK to disk
        val abis = HashSet<String>()
        var manifestBytes: ByteArray? = null
        outerZip.getInputStream(entry).use { raw ->
            ZipInputStream(raw).use { zis ->
                var ze = zis.nextEntry
                while (ze != null) {
                    cancellationToken?.throwIfCancelled()
                    if (!ze.isDirectory) {
                        val n = ze.name
                        if (n.startsWith("lib/") && n.count { it == '/' } >= 2) {
                            val abi = n.substringAfter("lib/").substringBefore('/')
                            if (abi.isNotBlank()) abis.add(abi)
                        } else if (n == "AndroidManifest.xml") {
                            manifestBytes = ZipSafety.readBytesBounded(zis, maxBytes = 8 * 1024 * 1024, cancellationToken = cancellationToken)
                        }
                    }
                    ze = zis.nextEntry
                }
            }
        }
        val mBytes = manifestBytes ?: throw IllegalArgumentException("Missing AndroidManifest.xml in $relName")
        val parsed = ByteArrayInputStream(mBytes).use { xmlEngine.parse(it, null) }
        return InnerApkMeta(parsed, abis)
    }

    /**
     * Build-time lazy extraction of ONLY matching ABI/feature splits from a container channel.
     */
    fun extractLazySplitsForBuild(
        containerChannel: SeekableByteChannel,
        splitInfo: SplitSetInfo,
        targetAbis: Set<String>,
        selectedNames: Set<String>,
        destDir: File,
        cancellationToken: CancellationToken? = null
    ): SplitSetInfo {
        val wantedEntries = (splitInfo.lazyConfigSplitEntries + splitInfo.lazyFeatureSplitEntries).filter { relName ->
            val shortName = relName.substringAfterLast('/')
            val nameMatch = selectedNames.isEmpty() || selectedNames.contains(shortName) || selectedNames.contains(relName)
            if (!nameMatch) return@filter false
            if (targetAbis.isEmpty()) return@filter true
            val entryAbis = splitInfo.lazySplitAbisByEntry[relName].orEmpty()
            entryAbis.isEmpty() || entryAbis.any { it in targetAbis }
        }
        if (wantedEntries.isEmpty()) return splitInfo

        destDir.mkdirs()
        val configOut = mutableListOf<File>()
        val featureOut = mutableListOf<File>()
        val relMap = LinkedHashMap<String, String>(splitInfo.splitRelativePaths)
        val configSet = splitInfo.lazyConfigSplitEntries.toSet()

        ZipCompat.openZip(containerChannel, "bundle_build").use { outerZip ->
            for (relName in wantedEntries) {
                cancellationToken?.throwIfCancelled()
                val entry = outerZip.getEntry(relName) ?: continue
                val cleanName = ZipSafety.validateEntryName(entry.name)
                val outFile = ZipSafety.resolveSafeEntryPath(destDir, cleanName)
                outFile.parentFile?.mkdirs()
                outerZip.getInputStream(entry).use { inStream ->
                    FileOutputStream(outFile).use { outStream ->
                        ZipSafety.copyBounded(
                            input = inStream,
                            output = outStream,
                            compressedSize = entry.compressedSize.coerceAtLeast(-1L),
                            cancellationToken = cancellationToken
                        )
                    }
                }
                relMap[outFile.absolutePath] = cleanName
                if (cleanName in configSet) configOut.add(outFile) else featureOut.add(outFile)
            }
        }

        return splitInfo.copy(
            configSplits = splitInfo.configSplits + configOut,
            featureSplits = splitInfo.featureSplits + featureOut,
            splitRelativePaths = relMap
        )
    }

    data class SplitExtractTimings(
        val extractEntriesMs: Long = 0L,
        val validateSplitsMs: Long = 0L,
        val totalMs: Long = 0L
    )

    @Volatile
    var lastSplitExtractTimings: SplitExtractTimings = SplitExtractTimings()
        private set

    fun extractAndValidateSplitSet(
        archiveFile: File,
        workDir: File,
        detectedType: ArchiveType = ArchiveType.fromFileName(archiveFile.name),
        cancellationToken: CancellationToken? = null
    ): SplitSetInfo {
        val tStart = System.nanoTime()
        workDir.mkdirs()
        val extractedApks = mutableListOf<Pair<File, String>>()
        val obbFiles = mutableListOf<String>()
        var hasTocPb = false
        var hasXapkManifest = false
        var hasApkmInfo = false
        var xapkDeclaredPkg: String? = null
        var xapkDeclaredLabel: String? = null
        var runningTotal = 0L
        var entryIndex = 0

        ZipCompat.openZip(archiveFile).use { zip ->
            for (entry in zip.entries) {
                cancellationToken?.throwIfCancelled()
                if (entry.isDirectory) continue
                ZipSafety.checkEntryLimits(
                    entryIndex = entryIndex++,
                    entryName = entry.name,
                    declaredUncompressedSize = entry.size.coerceAtLeast(0L),
                    compressedSize = entry.compressedSize.coerceAtLeast(-1L),
                    runningTotalUncompressed = runningTotal
                )

                val cleanName = ZipSafety.validateEntryName(entry.name)
                when {
                    cleanName.equals("toc.pb", ignoreCase = true) -> {
                        hasTocPb = true
                    }
                    cleanName.equals("manifest.json", ignoreCase = true) -> {
                        hasXapkManifest = true
                        val jsonBytes = zip.getInputStream(entry).use { ZipSafety.readBytesBounded(it, maxBytes = 2 * 1024 * 1024) }
                        runCatching {
                            val root = json.parseToJsonElement(jsonBytes.decodeToString()).jsonObject
                            xapkDeclaredPkg = root["package_name"]?.jsonPrimitive?.content
                            xapkDeclaredLabel = root["name"]?.jsonPrimitive?.content
                            root["expansions"]?.jsonArray?.forEach { exp ->
                                val obbPath = exp.jsonObject["file"]?.jsonPrimitive?.content
                                if (!obbPath.isNullOrBlank() && !obbFiles.contains(obbPath)) {
                                    obbFiles.add(obbPath)
                                }
                            }
                        }
                    }
                    cleanName.equals("info.json", ignoreCase = true) -> {
                        hasApkmInfo = true
                    }
                    cleanName.endsWith(".apk", ignoreCase = true) -> {
                        val targetFile = ZipSafety.resolveSafeEntryPath(workDir, cleanName)
                        targetFile.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { inStream ->
                            FileOutputStream(targetFile).use { outStream ->
                                val copied = ZipSafety.copyBounded(
                                    input = inStream,
                                    output = outStream,
                                    compressedSize = entry.compressedSize.coerceAtLeast(-1L),
                                    cancellationToken = cancellationToken
                                )
                                runningTotal += copied
                            }
                        }
                        extractedApks.add(targetFile to cleanName)
                    }
                    cleanName.endsWith(".obb", ignoreCase = true) -> {
                        if (!obbFiles.contains(cleanName)) obbFiles.add(cleanName)
                    }
                }
            }
        }

        val extractEntriesMs = (System.nanoTime() - tStart) / 1_000_000L
        if (extractedApks.isEmpty()) {
            throw IllegalArgumentException("Archive contains no APK files: ${archiveFile.name}")
        }

        val tValidateStart = System.nanoTime()
        var baseApk: File? = null
        val configSplits = mutableListOf<File>()
        val featureSplits = mutableListOf<File>()
        val abis = mutableSetOf<String>()
        val signerFingerprints = LinkedHashSet<String>()
        val relativePathMap = LinkedHashMap<String, String>()
        var expectedPackage = ""
        var expectedVersionCode = -1L
        var baseLabel = ""
        var baseVersionName = "1.0"

        for ((apk, relPath) in extractedApks) {
            cancellationToken?.throwIfCancelled()
            relativePathMap[apk.absolutePath] = relPath

            var parsedMinSdk = 24
            ZipCompat.openZip(apk).use { zip ->
                val manifestEntry = zip.getEntry("AndroidManifest.xml")
                    ?: throw IllegalArgumentException("Missing AndroidManifest.xml in $relPath")
                val arscBytes = zip.getEntry("resources.arsc")?.let { e ->
                    zip.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
                }
                val manifest = zip.getInputStream(manifestEntry).use { xmlEngine.parse(it, arscBytes) }
                parsedMinSdk = manifest.minSdk.coerceIn(1, 36)

                if (expectedPackage.isEmpty()) {
                    expectedPackage = manifest.packageName
                    expectedVersionCode = manifest.versionCode
                } else {
                    if (manifest.packageName != expectedPackage) {
                        throw IllegalArgumentException(
                            "Mismatched package in split '$relPath': expected '$expectedPackage', got '${manifest.packageName}'"
                        )
                    }
                    if (manifest.versionCode != expectedVersionCode) {
                        throw IllegalArgumentException(
                            "Mismatched versionCode in split '$relPath': expected $expectedVersionCode, got ${manifest.versionCode}"
                        )
                    }
                }

                for (e in zip.entries) {
                    if (!e.isDirectory && e.name.startsWith("lib/") && e.name.count { it == '/' } >= 2) {
                        val abi = e.name.substringAfter("lib/").substringBefore('/')
                        if (abi.isNotBlank()) abis.add(abi)
                    }
                }

                // Strictly classify base / config / feature splits from manifest attributes
                when (classifySplitManifest(manifest)) {
                    SplitKind.BASE -> {
                        if (baseApk == null) {
                            baseApk = apk
                            baseLabel = manifest.appLabel
                            baseVersionName = manifest.versionName
                        } else {
                            val currentIsMaster = apk.name.equals("base.apk", true) ||
                                apk.name.equals("base-master.apk", true)
                            if (currentIsMaster) {
                                baseApk = apk
                                baseLabel = manifest.appLabel
                                baseVersionName = manifest.versionName
                            }
                        }
                    }
                    SplitKind.CONFIG -> configSplits.add(apk)
                    SplitKind.FEATURE -> featureSplits.add(apk)
                }
            }

            // Check signing cert consistency across signed splits
            val sigReport = runCatching { signerService.verify(apk, parsedMinSdk) }.getOrNull()
            if (sigReport != null && sigReport.isVerified && sigReport.certSha256Fingerprint.isNotBlank()) {
                signerFingerprints.add(sigReport.certSha256Fingerprint)
            }
        }

        val finalBase = baseApk
            ?: throw IllegalArgumentException("Split bundle '${archiveFile.name}' contains no base APK (every APK declares a split= attribute)")

        if (signerFingerprints.size > 1) {
            throw IllegalArgumentException(
                "Inconsistent signing certificates across splits (${signerFingerprints.size} distinct signers found); " +
                    "cannot merge safely without uniform provenance"
            )
        }

        if (!xapkDeclaredPkg.isNullOrBlank() && xapkDeclaredPkg != expectedPackage) {
            throw IllegalArgumentException(
                "XAPK manifest.json package '$xapkDeclaredPkg' disagrees with APK manifest '$expectedPackage'"
            )
        }

        configSplits.remove(finalBase)
        featureSplits.remove(finalBase)

        val validateSplitsMs = (System.nanoTime() - tValidateStart) / 1_000_000L
        val totalMs = (System.nanoTime() - tStart) / 1_000_000L
        lastSplitExtractTimings = SplitExtractTimings(
            extractEntriesMs = extractEntriesMs,
            validateSplitsMs = validateSplitsMs,
            totalMs = totalMs
        )

        return SplitSetInfo(
            baseApk = finalBase,
            configSplits = configSplits,
            featureSplits = featureSplits,
            packageName = expectedPackage,
            versionCode = expectedVersionCode,
            availableAbis = abis.toList().sorted(),
            archiveType = if (detectedType == ArchiveType.UNKNOWN) ArchiveType.APKS else detectedType,
            appLabel = baseLabel.ifBlank { xapkDeclaredLabel ?: expectedPackage.substringAfterLast('.') },
            versionName = baseVersionName,
            obbFiles = obbFiles,
            hasTocPb = hasTocPb,
            hasXapkManifest = hasXapkManifest,
            hasApkmInfo = hasApkmInfo,
            signerFingerprints = signerFingerprints.toList(),
            splitRelativePaths = relativePathMap
        )
    }

    internal fun mergeToAlignedStagingApk(
        splitInfo: SplitSetInfo,
        config: SplitMergeConfig,
        stagingApkOut: File,
        cancellationToken: CancellationToken? = null,
        onProgress: ((StageResult.Progress) -> Unit)? = null
    ): MergeStagingResult {
        stagingApkOut.parentFile?.mkdirs()

        val allSplitsToMerge = (splitInfo.configSplits + splitInfo.featureSplits).filter { split ->
            val relName = splitInfo.splitRelativePaths[split.absolutePath] ?: split.name
            val selectedMatch = config.selectedSplits.isEmpty() ||
                config.selectedSplits.contains(split.name) ||
                config.selectedSplits.contains(relName)
            if (!selectedMatch) return@filter false
            if (config.targetAbis.isEmpty()) return@filter true

            // If this split is purely ABI-scoped (contains lib/<abi>/...), ensure at least one ABI matches targetAbis
            val splitAbis = readApkAbis(split)
            splitAbis.isEmpty() || splitAbis.any { it in config.targetAbis }
        }

        onProgress?.invoke(
            StageResult.Progress(
                stageName = "Merging Manifests & Resource Tables",
                currentProgress = 1,
                totalProgress = 4,
                details = "Consolidating ${allSplitsToMerge.size} split(s) into ${splitInfo.packageName}..."
            )
        )

        // Collect manifest & resources.arsc payloads across base + selected splits
        var baseManifestBytes: ByteArray? = null
        var baseArscBytes: ByteArray? = null
        var minSdk = 24

        ZipCompat.openZip(splitInfo.baseApk).use { baseZip ->
            val mEntry = baseZip.getEntry("AndroidManifest.xml")
                ?: throw IllegalStateException("Base APK missing AndroidManifest.xml")
            val loadedManifest = baseZip.getInputStream(mEntry).use { ZipSafety.readBytesBounded(it) }
            baseManifestBytes = loadedManifest
            baseArscBytes = baseZip.getEntry("resources.arsc")?.let { e ->
                baseZip.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
            }
            minSdk = loadedManifest.inputStream().use {
                xmlEngine.parse(it, baseArscBytes).minSdk.coerceIn(1, 36)
            }
        }

        val splitManifestList = mutableListOf<ByteArray>()
        val splitArscList = mutableListOf<ByteArray>()
        for (splitApk in allSplitsToMerge) {
            cancellationToken?.throwIfCancelled()
            ZipCompat.openZip(splitApk).use { splitZip ->
                splitZip.getEntry("AndroidManifest.xml")?.let { m ->
                    splitManifestList.add(splitZip.getInputStream(m).use { ZipSafety.readBytesBounded(it) })
                }
                splitZip.getEntry("resources.arsc")?.let { a ->
                    splitArscList.add(splitZip.getInputStream(a).use { ZipSafety.readBytesBounded(it) })
                }
            }
        }

        val mergedManifestBytes = xmlEngine.mergeManifests(
            baseManifestBytes = checkNotNull(baseManifestBytes),
            splitManifests = splitManifestList,
            packageName = splitInfo.packageName,
            stripSplitMetadata = config.removeSplitMetadata
        )
        // Release intermediate manifest byte arrays immediately before ARSC merge
        baseManifestBytes = null
        splitManifestList.clear()

        var mergedArscBytes: ByteArray? = xmlEngine.mergeArscs(
            baseArscBytes = baseArscBytes,
            splitArscs = splitArscList
        )
        // Release intermediate ARSC byte arrays immediately before ZIP entry streaming
        baseArscBytes = null
        splitArscList.clear()

        val seenEntries = HashSet<String>()
        var nextDexIndex = 1
        var mergedDexCount = 0
        val mergedAbis = mutableSetOf<String>()

        StreamingApkWriter(
            outputFile = stagingApkOut,
            enable16KbSoAlignment = true,
            cancellationToken = cancellationToken
        ).use { writer ->
            writer.writeBytesEntry("AndroidManifest.xml", mergedManifestBytes, forceStored = false)
            seenEntries.add("AndroidManifest.xml")

            val arscToWrite = mergedArscBytes
            if (arscToWrite != null) {
                writer.writeBytesEntry("resources.arsc", arscToWrite, forceStored = true)
                seenEntries.add("resources.arsc")
            }
            mergedArscBytes = null

            // 1. Stream Base APK entries (preserving non-signature META-INF/* such as META-INF/services/*)
            ZipCompat.openZip(splitInfo.baseApk).use { baseZip ->
                for (entry in baseZip.entries) {
                    cancellationToken?.throwIfCancelled()
                    if (entry.isDirectory) continue
                    if (entry.name == "AndroidManifest.xml" || entry.name == "resources.arsc") continue
                    if (isSignatureMetaInfEntry(entry.name)) continue

                    if (entry.name.startsWith("lib/")) {
                        val abi = entry.name.substringAfter("lib/").substringBefore('/')
                        if (config.targetAbis.isEmpty() || config.targetAbis.contains(abi)) {
                            writer.copyFromZip(baseZip, entry, forceStoredForSo = true)
                            seenEntries.add(entry.name)
                            mergedAbis.add(abi)
                        }
                    } else if (DEX_REGEX.matches(entry.name)) {
                        writer.copyFromZip(baseZip, entry, forceStoredForSo = false)
                        seenEntries.add(entry.name)
                        val idx = parseDexIndex(entry.name)
                        if (idx >= nextDexIndex) nextDexIndex = idx + 1
                        mergedDexCount++
                    } else if (seenEntries.add(entry.name)) {
                        writer.copyFromZip(baseZip, entry, forceStoredForSo = true)
                    }
                }
            }

            // 2. Stream Selected Splits in single pass
            for ((splitIndex, splitApk) in allSplitsToMerge.withIndex()) {
                cancellationToken?.throwIfCancelled()
                onProgress?.invoke(
                    StageResult.Progress(
                        stageName = "Merging & Aligning Splits",
                        currentProgress = (splitIndex + 2).toLong(),
                        totalProgress = (allSplitsToMerge.size + 3).coerceAtLeast(3).toLong(),
                        details = "Merging ${splitApk.name}..."
                    )
                )

                ZipCompat.openZip(splitApk).use { splitZip ->
                    for (entry in splitZip.entries) {
                        cancellationToken?.throwIfCancelled()
                        if (entry.isDirectory) continue
                        if (entry.name == "AndroidManifest.xml" || entry.name == "resources.arsc") continue
                        if (isSignatureMetaInfEntry(entry.name)) continue

                        if (entry.name.startsWith("lib/")) {
                            val abi = entry.name.substringAfter("lib/").substringBefore('/')
                            if ((config.targetAbis.isEmpty() || config.targetAbis.contains(abi)) &&
                                seenEntries.add(entry.name)
                            ) {
                                writer.copyFromZip(splitZip, entry, forceStoredForSo = true)
                                mergedAbis.add(abi)
                            }
                            continue
                        }

                        if (DEX_REGEX.matches(entry.name)) {
                            var candidateDexName = if (nextDexIndex == 1) "classes.dex" else "classes$nextDexIndex.dex"
                            while (!seenEntries.add(candidateDexName)) {
                                nextDexIndex++
                                candidateDexName = "classes$nextDexIndex.dex"
                            }
                            nextDexIndex++
                            writer.copyFromZip(splitZip, entry, targetName = candidateDexName, forceStoredForSo = false)
                            mergedDexCount++
                            continue
                        }

                        if (seenEntries.add(entry.name)) {
                            writer.copyFromZip(splitZip, entry, forceStoredForSo = true)
                        }
                    }
                }
            }

            writer.finish()
        }

        val origSize = splitInfo.baseApk.length() + allSplitsToMerge.sumOf { it.length() }
        return MergeStagingResult(
            alignedApk = stagingApkOut,
            minSdk = minSdk,
            mergedDexCount = mergedDexCount,
            mergedAbis = mergedAbis.toList().sorted(),
            originalTotalSize = origSize
        )
    }

    fun mergeUniversalApk(
        splitInfo: SplitSetInfo,
        config: SplitMergeConfig,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        outputDir: File,
        cancellationToken: CancellationToken? = null,
        onProgress: ((StageResult.Progress) -> Unit)? = null
    ): MergeResult {
        outputDir.mkdirs()
        val stageDir = File(outputDir, "staging_merge_${System.currentTimeMillis()}").apply { mkdirs() }
        val alignedApk = File(stageDir, "aligned_merged.apk")
        val safeOutName = config.outputName.ifBlank { "${splitInfo.packageName}_universal" }
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val finalApk = resolveUniqueOutputFile(outputDir, "$safeOutName.apk")

        try {
            val staged = mergeToAlignedStagingApk(
                splitInfo = splitInfo,
                config = config,
                stagingApkOut = alignedApk,
                cancellationToken = cancellationToken,
                onProgress = onProgress
            )

            onProgress?.invoke(
                StageResult.Progress(
                    stageName = "Signing & Verifying",
                    currentProgress = 4,
                    totalProgress = 4,
                    details = "Signing consolidated APK via Google apksig..."
                )
            )
            val signReport = signerService.sign(
                ApkSignerService.SignParams(
                    inputApk = staged.alignedApk,
                    outputApk = finalApk,
                    privateKey = privateKey,
                    certificate = certificate,
                    keyAlias = config.signingKeyAlias,
                    minSdk = staged.minSdk,
                    enableV1 = true,
                    enableV2 = true,
                    enableV3 = true
                )
            )

            val postVerify = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = finalApk,
                expectedPackage = splitInfo.packageName
            )
            if (!postVerify.isPassed) {
                finalApk.delete()
                throw IllegalStateException("Merged APK verification failed: ${postVerify.diagnostics}")
            }

            return MergeResult(
                outputApk = finalApk,
                appLabel = splitInfo.appLabel,
                versionName = splitInfo.versionName,
                mergedDexCount = staged.mergedDexCount,
                mergedAbis = staged.mergedAbis,
                originalTotalSize = staged.originalTotalSize,
                finalSizeBytes = finalApk.length(),
                signerFingerprint = signReport.certSha256Fingerprint,
                verificationMessage = postVerify.diagnostics
            )
        } finally {
            stageDir.deleteRecursively()
        }
    }

    /**
     * Mode A: Prepares a filtered & uniformly signed split APK set (base + selected splits)
     * aligned for 4B/16KB page boundaries and ready for atomic PackageInstaller multi-APK commit.
     */
    fun prepareSignedSplitSet(
        splitInfo: SplitSetInfo,
        config: SplitMergeConfig,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        outputDir: File,
        cancellationToken: CancellationToken? = null,
        onProgress: ((StageResult.Progress) -> Unit)? = null
    ): PreparedSplitSet {
        outputDir.mkdirs()
        val selectedSplits = (splitInfo.configSplits + splitInfo.featureSplits).filter { split ->
            val relName = splitInfo.splitRelativePaths[split.absolutePath] ?: split.name
            val selectedMatch = config.selectedSplits.isEmpty() ||
                config.selectedSplits.contains(split.name) ||
                config.selectedSplits.contains(relName)
            if (!selectedMatch) return@filter false
            if (config.targetAbis.isEmpty()) return@filter true
            val splitAbis = readApkAbis(split)
            splitAbis.isEmpty() || splitAbis.any { it in config.targetAbis }
        }

        val allApks = listOf(splitInfo.baseApk) + selectedSplits
        val stageDir = File(outputDir, "stage_mode_a_${System.currentTimeMillis()}").apply { mkdirs() }
        val signedOutputs = mutableListOf<File>()
        var lastFingerprint = ""

        try {
            for ((idx, srcApk) in allApks.withIndex()) {
                cancellationToken?.throwIfCancelled()
                onProgress?.invoke(
                    StageResult.Progress(
                        stageName = "Aligning & Signing Split Set (Mode A)",
                        currentProgress = (idx + 1).toLong(),
                        totalProgress = allApks.size.toLong(),
                        details = "Signing ${srcApk.name}..."
                    )
                )

                val alignedTmp = File(stageDir, "aligned_${idx}_${srcApk.name}")
                var minSdk = 24
                ZipCompat.openZip(srcApk).use { z ->
                    z.getEntry("AndroidManifest.xml")?.let { m ->
                        minSdk = z.getInputStream(m).use { xmlEngine.parse(it).minSdk.coerceIn(1, 36) }
                    }
                    StreamingApkWriter(
                        outputFile = alignedTmp,
                        enable16KbSoAlignment = true,
                        cancellationToken = cancellationToken
                    ).use { writer ->
                        for (entry in z.entries) {
                            cancellationToken?.throwIfCancelled()
                            if (entry.isDirectory || isSignatureMetaInfEntry(entry.name)) continue
                            writer.copyFromZip(z, entry, forceStoredForSo = true)
                        }
                        writer.finish()
                    }
                }

                val outFile = File(outputDir, if (idx == 0) "base_signed.apk" else "split_${idx}_${srcApk.name}")
                val sigReport = signerService.sign(
                    ApkSignerService.SignParams(
                        inputApk = alignedTmp,
                        outputApk = outFile,
                        privateKey = privateKey,
                        certificate = certificate,
                        keyAlias = config.signingKeyAlias,
                        minSdk = minSdk,
                        enableV1 = true,
                        enableV2 = true,
                        enableV3 = true
                    )
                )
                lastFingerprint = sigReport.certSha256Fingerprint
                signedOutputs.add(outFile)
            }

            return PreparedSplitSet(
                baseApk = signedOutputs.first(),
                splitApks = signedOutputs.drop(1),
                packageName = splitInfo.packageName,
                versionCode = splitInfo.versionCode,
                signerFingerprint = lastFingerprint,
                diagnostics = "Prepared ${signedOutputs.size} aligned & uniformly signed split APKs for Mode A install"
            )
        } finally {
            stageDir.deleteRecursively()
        }
    }

    private fun readApkAbis(apk: File): Set<String> {
        val abis = mutableSetOf<String>()
        ZipCompat.openZip(apk).use { z ->
            for (e in z.entries) {
                if (!e.isDirectory && e.name.startsWith("lib/") && e.name.count { it == '/' } >= 2) {
                    val abi = e.name.substringAfter("lib/").substringBefore('/')
                    if (abi.isNotBlank()) abis.add(abi)
                }
            }
        }
        return abis
    }

    private fun isSignatureMetaInfEntry(name: String): Boolean {
        return name.startsWith("META-INF/") &&
            (name.endsWith(".SF", ignoreCase = true) ||
                name.endsWith(".RSA", ignoreCase = true) ||
                name.endsWith(".DSA", ignoreCase = true) ||
                name.endsWith(".EC", ignoreCase = true) ||
                name.endsWith(".MF", ignoreCase = true))
    }

    private fun parseDexIndex(entryName: String): Int {
        if (entryName == "classes.dex") return 1
        return entryName.removePrefix("classes").removeSuffix(".dex").toIntOrNull() ?: 1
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

    companion object {
        private val DEX_REGEX = Regex("^classes\\d*\\.dex$")
    }
}
