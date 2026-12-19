package com.example.apkforge.tools

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.engine.ApkSignerService
import com.example.apkforge.engine.ArchiveDetector
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.engine.BinaryXmlEngine
import com.example.apkforge.engine.BouncyCertificateGenerator
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.PackageInstallerHelper
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.engine.ZipAlignEngine
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.SplitMergeConfig
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class ArchiveEntryRow(
    val name: String,
    val sizeBytes: Long,
    val compressedBytes: Long,
    val method: String,
    val crcHex: String,
    val isTextPreviewable: Boolean,
    val isImagePreviewable: Boolean
)

data class ApkInspectorReport(
    val fileName: String,
    val fileSizeBytes: Long,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val md5: String,
    val sha1: String,
    val sha256: String,
    val signerSha256: String,
    val signerScheme: String,
    val signerSubject: String,
    val permissions: List<String>,
    val activitiesCount: Int,
    val servicesCount: Int,
    val receiversCount: Int,
    val providersCount: Int,
    val nativeAbis: List<String>,
    val splitEntries: List<String>,
    val isZip16KbAligned: Boolean,
    val isElf16KbAligned: Boolean,
    val nonAlignedSoLibs: List<String>,
    val isDebuggable: Boolean,
    val manifestXml: String
)

data class ResignAlignOutcome(
    val outputFile: File,
    val beforeSha256: String,
    val afterSha256: String,
    val schemeLabel: String,
    val is16KbAligned: Boolean,
    val is4ByteAligned: Boolean
)

object ApkToolsEngine {

    private const val MAX_TEXT_PREVIEW_BYTES = 128 * 1024
    private const val MAX_IMAGE_PREVIEW_BYTES = 2 * 1024 * 1024

    fun copyUriToTempFile(
        context: Context,
        uri: Uri,
        prefix: String,
        suffix: String,
        cancelToken: AtomicCancellationToken = AtomicCancellationToken()
    ): File {
        val dir = File(context.cacheDir, "tools_tmp").apply { mkdirs() }
        val safeSuffix = suffix.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val out = File(dir, "${prefix}_${System.currentTimeMillis()}_$safeSuffix")
        val buf = ByteArray(64 * 1024)
        context.contentResolver.openInputStream(uri)?.use { inp ->
            BufferedOutputStream(FileOutputStream(out), 64 * 1024).use { bos ->
                while (true) {
                    cancelToken.throwIfCancelled()
                    val read = inp.read(buf)
                    if (read == -1) break
                    bos.write(buf, 0, read)
                }
                bos.flush()
            }
        } ?: throw IllegalStateException("Unable to open selected file.")
        return out
    }

    fun copyFileToUri(context: Context, source: File, destUri: Uri): Long {
        var total = 0L
        val buf = ByteArray(64 * 1024)
        val outStream = try {
            context.contentResolver.openOutputStream(destUri, "wt")
        } catch (_: IllegalArgumentException) {
            context.contentResolver.openOutputStream(destUri, "w")
        } catch (_: java.io.FileNotFoundException) {
            context.contentResolver.openOutputStream(destUri, "w")
        }
        outStream?.use { out ->
            source.inputStream().use { inp ->
                while (true) {
                    val read = inp.read(buf)
                    if (read == -1) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.flush()
            }
        } ?: throw IllegalStateException("Unable to write to destination.")
        return total
    }

    fun computeHashes(file: File, cancelToken: AtomicCancellationToken? = null): Triple<String, String, String> {
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        val sha256 = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { inp ->
            while (true) {
                cancelToken?.throwIfCancelled()
                val read = inp.read(buf)
                if (read == -1) break
                md5.update(buf, 0, read)
                sha1.update(buf, 0, read)
                sha256.update(buf, 0, read)
            }
        }
        return Triple(
            md5.digest().toHex(),
            sha1.digest().toHex(),
            sha256.digest().toHex()
        )
    }

    /**
     * Tool 1: Merge splits only (AntiSplit) — does not modify package name/label/icon.
     */
    suspend fun mergeSplitsOnly(
        context: Context,
        bundleFile: File,
        displayName: String,
        cancelToken: AtomicCancellationToken,
        onStatus: (String) -> Unit
    ): File {
        val workDir = File(context.cacheDir, "tools_merge_${System.currentTimeMillis()}").apply { mkdirs() }
        val outDir = File(context.cacheDir, "tools_out").apply { mkdirs() }
        val splitEngine = SplitMergerEngine()
        val detected = FileChannel.open(bundleFile.toPath(), StandardOpenOption.READ).use { ch ->
            ArchiveDetector.detect(ch, displayName)
        }
        if (detected.isAndroidAppBundle || detected.archiveType == ArchiveType.UNKNOWN) {
            throw IllegalArgumentException(detected.reason)
        }
        onStatus("Scanning split bundle...")
        val inspected = FileChannel.open(bundleFile.toPath(), StandardOpenOption.READ).use { ch ->
            splitEngine.inspectSplitContainerInPlace(
                containerChannel = ch,
                containerDisplayName = displayName,
                containerSourceRef = bundleFile.absolutePath,
                workDir = workDir,
                detectedType = detected.archiveType,
                cancellationToken = cancelToken
            )
        }
        val autoAbis = if (inspected.availableAbis.isNotEmpty()) {
            CloneWizardEngine.autoSelectTargetAbis(Build.SUPPORTED_ABIS.toList(), inspected.availableAbis)
        } else emptySet()
        val extracted = FileChannel.open(bundleFile.toPath(), StandardOpenOption.READ).use { ch ->
            splitEngine.extractLazySplitsForBuild(
                containerChannel = ch,
                splitInfo = inspected,
                targetAbis = autoAbis,
                selectedNames = emptySet(),
                destDir = File(workDir, "extracted").apply { mkdirs() },
                cancellationToken = cancelToken
            )
        }
        val keyManager = KeyManager(context)
        val creds = keyManager.ensureKeyForPackage(inspected.packageName.ifBlank { "tool.merged" })
        val cfg = SplitMergeConfig(
            sourceArchiveType = extracted.archiveType,
            selectedSplits = emptySet(),
            targetAbis = autoAbis,
            removeSplitMetadata = true,
            outputName = "${inspected.packageName.ifBlank { "merged" }}_universal",
            signingKeyAlias = creds.alias
        )
        val result = splitEngine.mergeUniversalApk(
            splitInfo = extracted,
            config = cfg,
            privateKey = creds.privateKey,
            certificate = creds.certificate,
            outputDir = outDir,
            cancellationToken = cancelToken
        ) { p -> onStatus(p.details) }
        workDir.deleteRecursively()
        return result.outputApk
    }

    /**
     * Tool 2: Extract installed app as either base APK or full `.apks` bundle zip.
     */
    fun extractInstalledApp(
        context: Context,
        packageName: String,
        asBundle: Boolean,
        cancelToken: AtomicCancellationToken
    ): File {
        val pm = context.packageManager
        val info = pm.getPackageInfo(packageName, 0)
        val appInfo = info.applicationInfo ?: throw IllegalStateException("App info unavailable for $packageName")
        val baseApk = File(appInfo.sourceDir)
        val splitFiles = appInfo.splitSourceDirs?.map { File(it) }?.filter { it.exists() }.orEmpty()
        val outDir = File(context.cacheDir, "tools_out").apply { mkdirs() }
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val buf = ByteArray(64 * 1024)

        if (!asBundle || splitFiles.isEmpty()) {
            val out = File(outDir, "$safePkg.apk")
            baseApk.inputStream().use { inp ->
                BufferedOutputStream(FileOutputStream(out), 64 * 1024).use { bos ->
                    while (true) {
                        cancelToken.throwIfCancelled()
                        val read = inp.read(buf)
                        if (read == -1) break
                        bos.write(buf, 0, read)
                    }
                    bos.flush()
                }
            }
            return out
        }

        val outZip = File(outDir, "$safePkg.apks")
        ZipOutputStream(BufferedOutputStream(FileOutputStream(outZip), 64 * 1024)).use { zos ->
            zos.setLevel(0) // STORE for fast split bundling
            val all = listOf(baseApk to "base.apk") + splitFiles.map { it to it.name }
            for ((file, entryName) in all) {
                cancelToken.throwIfCancelled()
                val entry = ZipEntry(entryName)
                zos.putNextEntry(entry)
                file.inputStream().use { inp ->
                    while (true) {
                        cancelToken.throwIfCancelled()
                        val read = inp.read(buf)
                        if (read == -1) break
                        zos.write(buf, 0, read)
                    }
                }
                zos.closeEntry()
            }
        }
        return outZip
    }

    /**
     * Tool 3: Install `.apks`/`.xapk`/`.apkm` bundle via PackageInstaller multi-APK session
     * with automatic ABI/density/language filtering.
     */
    fun installSplitBundle(
        context: Context,
        bundleFile: File,
        displayName: String,
        cancelToken: AtomicCancellationToken,
        onStatus: (String) -> Unit
    ) {
        val workDir = File(context.cacheDir, "tools_install_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val splitEngine = SplitMergerEngine()
            val detected = FileChannel.open(bundleFile.toPath(), StandardOpenOption.READ).use { ch ->
                ArchiveDetector.detect(ch, displayName)
            }
            val inspected = FileChannel.open(bundleFile.toPath(), StandardOpenOption.READ).use { ch ->
                splitEngine.inspectSplitContainerInPlace(
                    containerChannel = ch,
                    containerDisplayName = displayName,
                    containerSourceRef = bundleFile.absolutePath,
                    workDir = workDir,
                    detectedType = detected.archiveType,
                    cancellationToken = cancelToken
                )
            }
            val deviceAbis = Build.SUPPORTED_ABIS.toList()
            val autoAbis = if (inspected.availableAbis.isNotEmpty()) {
                CloneWizardEngine.autoSelectTargetAbis(deviceAbis, inspected.availableAbis)
            } else emptySet()
            onStatus("Extracting matching splits...")
            val extracted = FileChannel.open(bundleFile.toPath(), StandardOpenOption.READ).use { ch ->
                splitEngine.extractLazySplitsForBuild(
                    containerChannel = ch,
                    splitInfo = inspected,
                    targetAbis = autoAbis,
                    selectedNames = emptySet(),
                    destDir = File(workDir, "extracted").apply { mkdirs() },
                    cancellationToken = cancelToken
                )
            }
            val userLang = Locale.getDefault().language.lowercase(Locale.US)
            val apksToInstall = buildList {
                add(extracted.baseApk)
                addAll((extracted.configSplits + extracted.featureSplits).filter { f ->
                    val lower = f.name.lowercase(Locale.US)
                    if (lower.startsWith("split_config.") || lower.startsWith("config.")) {
                        val token = lower.substringAfter("config.").removeSuffix(".apk")
                        val isLangSplit = token.length in 2..3 && token.all { it in 'a'..'z' }
                        !isLangSplit || token == userLang || token == "en"
                    } else true
                })
            }
            onStatus("Staging ${apksToInstall.size} APKs in PackageInstaller...")
            PackageInstallerHelper(context).installViaSession(
                apkFiles = apksToInstall,
                targetPackageName = inspected.packageName,
                onStagingProgress = { pct ->
                    onStatus("Installing... ${(pct * 100).toInt()}%")
                }
            )
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    /**
     * Tool 4: Align (4B / 16KB) and re-sign an APK (v1/v2/v3), returning before/after SHA-256 fingerprints.
     */
    fun resignAndAlignApk(
        inputApk: File,
        outputApk: File,
        enable16Kb: Boolean,
        enableV1: Boolean,
        enableV2: Boolean,
        enableV3: Boolean,
        keyAlias: String = "apkforge_tool_key",
        cancelToken: AtomicCancellationToken? = null
    ): ResignAlignOutcome {
        val signer = ApkSignerService()
        val aligner = ZipAlignEngine()
        val beforeFp = runCatching { signer.verify(inputApk).certSha256Fingerprint }.getOrDefault("")
        val tempAligned = File(outputApk.parentFile, "${outputApk.name}.aligned.tmp")
        try {
            aligner.alignApk(
                inputFile = inputApk,
                outputFile = tempAligned,
                enable16KbSoAlignment = enable16Kb,
                cancellationToken = cancelToken
            )
            val keyOpts = BouncyCertificateGenerator.KeyOptions(
                alias = keyAlias,
                keySize = 2048,
                commonName = "APK Forge Tool",
                validityYears = 10
            )
            val keyPair = BouncyCertificateGenerator.generateKeyPair(keyOpts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(keyPair, keyOpts)
            val signReport = signer.sign(
                ApkSignerService.SignParams(
                    inputApk = tempAligned,
                    outputApk = outputApk,
                    privateKey = keyPair.private,
                    certificate = cert,
                    keyAlias = keyAlias,
                    minSdk = 24,
                    enableV1 = enableV1,
                    enableV2 = enableV2,
                    enableV3 = enableV3
                )
            )
            val audit = aligner.auditAlignment(outputApk)
            val scheme = buildList {
                if (signReport.v1Verified) add("v1")
                if (signReport.v2Verified) add("v2")
                if (signReport.v3Verified) add("v3")
            }.joinToString(" + ").ifBlank { "Verified" }
            return ResignAlignOutcome(
                outputFile = outputApk,
                beforeSha256 = beforeFp.ifBlank { "Unsigned / Unknown" },
                afterSha256 = signReport.certSha256Fingerprint,
                schemeLabel = scheme,
                is16KbAligned = audit.is16KbPageAligned,
                is4ByteAligned = audit.is4ByteAligned
            )
        } finally {
            tempAligned.delete()
        }
    }

    /**
     * Tool 5: Full APK Inspector (hashes, signers, perms, components, splits, native libs, 16KB align, readable manifest).
     */
    fun inspectApk(apkFile: File, displayName: String = apkFile.name, cancelToken: AtomicCancellationToken? = null): ApkInspectorReport {
        val (md5, sha1, sha256) = computeHashes(apkFile, cancelToken)
        val sig = runCatching { ApkSignerService().verify(apkFile) }.getOrNull()
        val align = runCatching { ZipAlignEngine().auditAlignment(apkFile) }.getOrNull()
        val xmlEngine = BinaryXmlEngine()

        var manifestBytes: ByteArray? = null
        var arscBytes: ByteArray? = null
        val abis = sortedSetOf<String>()
        val splits = sortedSetOf<String>()

        ZipCompat.openZip(apkFile).use { zip ->
            for (entry in zip.entries) {
                cancelToken?.throwIfCancelled()
                val n = entry.name
                if (n == "AndroidManifest.xml") {
                    manifestBytes = zip.getInputStream(entry).use { it.readBytes() }
                } else if (n == "resources.arsc") {
                    arscBytes = zip.getInputStream(entry).use { it.readBytes() }
                } else if (n.startsWith("lib/") && n.endsWith(".so")) {
                    val seg = n.removePrefix("lib/").substringBefore('/')
                    if (seg.isNotBlank()) abis.add(seg)
                } else if (n.endsWith(".apk")) {
                    splits.add(n)
                }
            }
        }

        val parsed = manifestBytes?.let { runCatching { xmlEngine.parse(it.inputStream(), arscBytes) }.getOrNull() }
        val decodedXml = manifestBytes?.let { runCatching { xmlEngine.decodeToXml(it, arscBytes) }.getOrNull() }
            ?: "<!-- Could not decode AndroidManifest.xml -->"
        val schemeLabel = if (sig != null) {
            buildList {
                if (sig.v1Verified) add("v1")
                if (sig.v2Verified) add("v2")
                if (sig.v3Verified) add("v3")
            }.joinToString(" + ").ifBlank { if (sig.isVerified) "Verified" else "Unverified" }
        } else "Unsigned"

        return ApkInspectorReport(
            fileName = displayName,
            fileSizeBytes = apkFile.length(),
            packageName = parsed?.packageName.orEmpty().ifBlank { "unknown" },
            appLabel = parsed?.appLabel.orEmpty().ifBlank { displayName },
            versionName = parsed?.versionName.orEmpty(),
            versionCode = parsed?.versionCode ?: 0L,
            minSdk = parsed?.minSdk ?: 0,
            targetSdk = parsed?.targetSdk ?: 0,
            md5 = md5,
            sha1 = sha1,
            sha256 = sha256,
            signerSha256 = sig?.certSha256Fingerprint.orEmpty(),
            signerScheme = schemeLabel,
            signerSubject = sig?.signerSubjectDn.orEmpty(),
            permissions = parsed?.permissions.orEmpty(),
            activitiesCount = parsed?.activities?.size ?: 0,
            servicesCount = parsed?.services?.size ?: 0,
            receiversCount = parsed?.receivers?.size ?: 0,
            providersCount = parsed?.providers?.size ?: 0,
            nativeAbis = abis.toList(),
            splitEntries = splits.toList(),
            isZip16KbAligned = align?.zip16KbAligned ?: false,
            isElf16KbAligned = align?.elf16KbAligned ?: true,
            nonAlignedSoLibs = align?.elfNonAlignedLibs.orEmpty(),
            isDebuggable = decodedXml.contains("debuggable=\"true\""),
            manifestXml = decodedXml
        )
    }

    /**
     * Tool 6: Read-only Archive Browser (entry sizes/method/CRC, text/image preview, safe extract).
     */
    fun listArchiveEntries(archiveFile: File, query: String = ""): List<ArchiveEntryRow> {
        val needle = query.trim().lowercase(Locale.US)
        val rows = ArrayList<ArchiveEntryRow>()
        ZipCompat.openZip(archiveFile).use { zip ->
            for (e in zip.entries) {
                if (e.isDirectory) continue
                val n = e.name
                if (needle.isNotBlank() && !n.lowercase(Locale.US).contains(needle)) continue
                val lower = n.lowercase(Locale.US)
                val method = when (e.method) {
                    ZipEntry.STORED -> "STORE"
                    ZipEntry.DEFLATED -> "DEFLATE"
                    else -> "M${e.method}"
                }
                val isText = lower.endsWith(".txt") || lower.endsWith(".xml") || lower.endsWith(".json") ||
                    lower.endsWith(".properties") || lower.endsWith(".mf") || lower.endsWith(".sf") ||
                    lower.endsWith(".version") || lower.endsWith(".kotlin_module")
                val isImg = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")
                rows.add(
                    ArchiveEntryRow(
                        name = n,
                        sizeBytes = e.size.coerceAtLeast(0L),
                        compressedBytes = e.compressedSize.coerceAtLeast(0L),
                        method = method,
                        crcHex = "%08X".format(e.crc and 0xFFFFFFFFL),
                        isTextPreviewable = isText,
                        isImagePreviewable = isImg
                    )
                )
            }
        }
        return rows.sortedBy { it.name }
    }

    fun readEntryBytesSafe(archiveFile: File, entryName: String, maxBytes: Int = MAX_IMAGE_PREVIEW_BYTES): ByteArray {
        require(!entryName.contains("..") && !entryName.startsWith("/")) { "Unsafe archive entry path." }
        ZipCompat.openZip(archiveFile).use { zip ->
            val entry = zip.getEntry(entryName) ?: throw IllegalArgumentException("Entry not found: $entryName")
            val cap = maxBytes.coerceAtMost(MAX_IMAGE_PREVIEW_BYTES)
            return zip.getInputStream(entry).use { inp ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (total < cap) {
                    val toRead = minOf(buf.size, cap - total)
                    val read = inp.read(buf, 0, toRead)
                    if (read == -1) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toByteArray()
            }
        }
    }

    fun readEntryTextPreview(archiveFile: File, entryName: String): String {
        val bytes = readEntryBytesSafe(archiveFile, entryName, MAX_TEXT_PREVIEW_BYTES)
        return bytes.toString(Charsets.UTF_8)
    }

    fun extractSelectedEntriesToZip(archiveFile: File, entryNames: Set<String>, destZipFile: File): Int {
        var count = 0
        ZipCompat.openZip(archiveFile).use { zip ->
            ZipOutputStream(BufferedOutputStream(FileOutputStream(destZipFile), 64 * 1024)).use { zos ->
                val buf = ByteArray(32 * 1024)
                for (name in entryNames) {
                    if (name.contains("..") || name.startsWith("/")) continue
                    val entry = zip.getEntry(name) ?: continue
                    if (entry.isDirectory) continue
                    val safeLeaf = name.trimStart('/')
                    zos.putNextEntry(ZipEntry(safeLeaf))
                    zip.getInputStream(entry).use { inp ->
                        while (true) {
                            val read = inp.read(buf)
                            if (read == -1) break
                            zos.write(buf, 0, read)
                        }
                    }
                    zos.closeEntry()
                    count++
                }
            }
        }
        return count
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
