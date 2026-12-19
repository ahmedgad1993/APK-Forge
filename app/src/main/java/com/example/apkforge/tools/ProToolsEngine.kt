package com.example.apkforge.tools

import com.example.apkforge.engine.ApkSignerService
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.engine.BinaryXmlEngine
import com.example.apkforge.engine.BouncyCertificateGenerator
import com.example.apkforge.engine.StreamingApkWriter
import com.example.apkforge.engine.ZipAlignEngine
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.engine.ZipSafety
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Locale

data class ApkDiffReport(
    val leftName: String,
    val rightName: String,
    val leftPkg: String,
    val rightPkg: String,
    val leftVersion: String,
    val rightVersion: String,
    val leftSize: Long,
    val rightSize: Long,
    val sameSigner: Boolean,
    val leftSignerFp: String,
    val rightSignerFp: String,
    val addedPermissions: List<String>,
    val removedPermissions: List<String>,
    val addedEntries: List<String>,
    val removedEntries: List<String>,
    val modifiedEntries: List<String>,
    val identicalEntriesCount: Int
)

data class SignatureAuditReport(
    val fileName: String,
    val fileSizeBytes: Long,
    val isVerified: Boolean,
    val v1Verified: Boolean,
    val v2Verified: Boolean,
    val v3Verified: Boolean,
    val hasV4IdsigSidecar: Boolean,
    val certSha256: String,
    val certSubject: String,
    val errors: List<String>
)

data class ResourceViewerSnapshot(
    val fileName: String,
    val binaryXmlPaths: List<String>,
    val arscStringsCount: Int,
    val arscSampleStrings: List<String>,
    val hasResourcesArsc: Boolean
)

data class ManifestEditRequest(
    val newLabel: String? = null,
    val newVersionName: String? = null,
    val newVersionCode: Long? = null,
    val removePermissions: Set<String> = emptySet(),
    val enable16KbAlign: Boolean = true
)

data class ManifestEditOutcome(
    val outputFile: File,
    val beforeXmlPreview: String,
    val afterXmlPreview: String,
    val signerFingerprint: String,
    val is16KbAligned: Boolean
)

data class OptimizeOutcome(
    val outputFile: File,
    val beforeSizeBytes: Long,
    val afterSizeBytes: Long,
    val removedEntriesCount: Int,
    val keptAbis: List<String>,
    val is16KbAligned: Boolean,
    val nonAlignedSoLibs: List<String>,
    val signerFingerprint: String
)

/**
 * Offline Pro Tools engine backing Compare APKs, Resource Viewer, Signature Audit,
 * Safe Manifest Editor (with before/after diff + re-sign), and APK Optimizer.
 */
object ProToolsEngine {

    private val xmlEngine = BinaryXmlEngine()
    private val signerService = ApkSignerService()
    private val alignEngine = ZipAlignEngine()

    fun compareApks(left: File, right: File, cancelToken: AtomicCancellationToken? = null): ApkDiffReport {
        val leftEntries = LinkedHashMap<String, Long>()
        val rightEntries = LinkedHashMap<String, Long>()
        var leftManifest: ByteArray? = null
        var rightManifest: ByteArray? = null
        var leftArsc: ByteArray? = null
        var rightArsc: ByteArray? = null

        ZipCompat.openZip(left).use { z ->
            for (e in z.entries) {
                cancelToken?.throwIfCancelled()
                if (e.isDirectory) continue
                leftEntries[e.name] = e.crc
                if (e.name == "AndroidManifest.xml") leftManifest = z.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
                else if (e.name == "resources.arsc") leftArsc = z.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
            }
        }
        ZipCompat.openZip(right).use { z ->
            for (e in z.entries) {
                cancelToken?.throwIfCancelled()
                if (e.isDirectory) continue
                rightEntries[e.name] = e.crc
                if (e.name == "AndroidManifest.xml") rightManifest = z.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
                else if (e.name == "resources.arsc") rightArsc = z.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
            }
        }

        val leftParsed = leftManifest?.let { runCatching { xmlEngine.parse(it.inputStream(), leftArsc) }.getOrNull() }
        val rightParsed = rightManifest?.let { runCatching { xmlEngine.parse(it.inputStream(), rightArsc) }.getOrNull() }
        val leftSig = runCatching { signerService.verify(left) }.getOrNull()
        val rightSig = runCatching { signerService.verify(right) }.getOrNull()
        val leftFp = leftSig?.certSha256Fingerprint.orEmpty()
        val rightFp = rightSig?.certSha256Fingerprint.orEmpty()

        val leftPerms = leftParsed?.permissions?.toSet().orEmpty()
        val rightPerms = rightParsed?.permissions?.toSet().orEmpty()

        val added = rightEntries.keys.filter { it !in leftEntries }.sorted()
        val removed = leftEntries.keys.filter { it !in rightEntries }.sorted()
        val modified = mutableListOf<String>()
        var identical = 0
        for ((name, crc) in leftEntries) {
            val otherCrc = rightEntries[name] ?: continue
            if (otherCrc == crc) identical++ else modified.add(name)
        }
        modified.sort()

        return ApkDiffReport(
            leftName = left.name,
            rightName = right.name,
            leftPkg = leftParsed?.packageName.orEmpty().ifBlank { "unknown" },
            rightPkg = rightParsed?.packageName.orEmpty().ifBlank { "unknown" },
            leftVersion = leftParsed?.let { "${it.versionName} (${it.versionCode})" }.orEmpty(),
            rightVersion = rightParsed?.let { "${it.versionName} (${it.versionCode})" }.orEmpty(),
            leftSize = left.length(),
            rightSize = right.length(),
            sameSigner = leftFp.isNotBlank() && leftFp.equals(rightFp, ignoreCase = true),
            leftSignerFp = leftFp,
            rightSignerFp = rightFp,
            addedPermissions = (rightPerms - leftPerms).sorted(),
            removedPermissions = (leftPerms - rightPerms).sorted(),
            addedEntries = added.take(250),
            removedEntries = removed.take(250),
            modifiedEntries = modified.take(250),
            identicalEntriesCount = identical
        )
    }

    fun inspectResources(apkFile: File, query: String = "", cancelToken: AtomicCancellationToken? = null): ResourceViewerSnapshot {
        val xmlPaths = mutableListOf<String>()
        var arscBytes: ByteArray? = null
        ZipCompat.openZip(apkFile).use { z ->
            for (e in z.entries) {
                cancelToken?.throwIfCancelled()
                if (e.isDirectory) continue
                if (e.name.endsWith(".xml", ignoreCase = true)) {
                    xmlPaths.add(e.name)
                } else if (e.name == "resources.arsc") {
                    arscBytes = z.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
                }
            }
        }
        val needle = query.trim().lowercase(Locale.US)
        val filteredXml = if (needle.isBlank()) xmlPaths.sorted()
        else xmlPaths.filter { it.lowercase(Locale.US).contains(needle) }.sorted()

        val allStrings = arscBytes?.let { readGlobalArscStrings(it, maxStrings = 600) }.orEmpty()
        val filteredStrings = if (needle.isBlank()) allStrings.take(160)
        else allStrings.filter { it.lowercase(Locale.US).contains(needle) }.take(160)

        return ResourceViewerSnapshot(
            fileName = apkFile.name,
            binaryXmlPaths = filteredXml.take(200),
            arscStringsCount = allStrings.size,
            arscSampleStrings = filteredStrings,
            hasResourcesArsc = arscBytes != null
        )
    }

    fun decodeBinaryXmlEntry(apkFile: File, entryPath: String): String {
        val safePath = ZipSafety.validateEntryName(entryPath)
        ZipCompat.openZip(apkFile).use { z ->
            val e = z.getEntry(safePath) ?: throw IllegalArgumentException("Entry not found: $safePath")
            val arscBytes = z.getEntry("resources.arsc")?.let { ae ->
                z.getInputStream(ae).use { ZipSafety.readBytesBounded(it) }
            }
            val xmlBytes = z.getInputStream(e).use { ZipSafety.readBytesBounded(it, maxBytes = 4 * 1024 * 1024) }
            return runCatching { xmlEngine.decodeToXml(xmlBytes, arscBytes) }
                .getOrElse { xmlBytes.toString(Charsets.UTF_8) }
        }
    }

    fun inspectSignatures(apkFile: File): SignatureAuditReport {
        val sidecar = File(apkFile.parentFile, "${apkFile.name}.idsig")
        return runCatching {
            val r = signerService.verify(apkFile)
            SignatureAuditReport(
                fileName = apkFile.name,
                fileSizeBytes = apkFile.length(),
                isVerified = r.isVerified,
                v1Verified = r.v1Verified,
                v2Verified = r.v2Verified,
                v3Verified = r.v3Verified,
                hasV4IdsigSidecar = sidecar.exists(),
                certSha256 = r.certSha256Fingerprint,
                certSubject = r.signerSubjectDn,
                errors = if (r.isVerified) emptyList() else listOf(r.diagnosticsMessage)
            )
        }.getOrElse { t ->
            SignatureAuditReport(
                fileName = apkFile.name,
                fileSizeBytes = apkFile.length(),
                isVerified = false,
                v1Verified = false,
                v2Verified = false,
                v3Verified = false,
                hasV4IdsigSidecar = sidecar.exists(),
                certSha256 = "",
                certSubject = "",
                errors = listOf(t.message ?: "Signature verification failed")
            )
        }
    }

    fun editManifestAndResign(
        inputApk: File,
        outputApk: File,
        request: ManifestEditRequest,
        privateKey: PrivateKey? = null,
        certificate: X509Certificate? = null,
        keyAlias: String = "apkforge_manifest_tool",
        cancelToken: AtomicCancellationToken? = null
    ): ManifestEditOutcome {
        val tmpAligned = File(outputApk.parentFile, "${outputApk.name}.aligned.tmp")
        try {
            var beforeXml = ""
            var afterXml = ""
            var minSdk = 26
            ZipCompat.openZip(inputApk).use { inZip ->
                val mEntry = inZip.getEntry("AndroidManifest.xml")
                    ?: throw IllegalStateException("APK missing AndroidManifest.xml")
                val arscBytes = inZip.getEntry("resources.arsc")?.let { ae ->
                    inZip.getInputStream(ae).use { ZipSafety.readBytesBounded(it) }
                }
                val rawManifest = inZip.getInputStream(mEntry).use { ZipSafety.readBytesBounded(it) }
                val parsed = xmlEngine.parse(rawManifest.inputStream(), arscBytes)
                minSdk = parsed.minSdk.coerceIn(1, 36)
                beforeXml = runCatching { xmlEngine.decodeToXml(rawManifest, arscBytes) }.getOrDefault("")

                val rewritten = xmlEngine.rewriteManifestWithReferences(
                    rawManifest,
                    BinaryXmlEngine.RewriteConfig(
                        oldPackageName = parsed.packageName,
                        newPackageName = parsed.packageName,
                        rewriteAuthorities = false,
                        stripSplitMetadata = false,
                        customLabel = request.newLabel?.takeIf { it.isNotBlank() && it != parsed.appLabel },
                        newVersionName = request.newVersionName?.takeIf { it.isNotBlank() && it != parsed.versionName },
                        newVersionCode = request.newVersionCode?.takeIf { it > 0L && it != parsed.versionCode },
                        stripSharedUserId = false,
                        removePermissions = request.removePermissions,
                        expandRelativeClasses = false,
                        remapCustomActions = false
                    )
                ).bytes
                afterXml = runCatching { xmlEngine.decodeToXml(rewritten, arscBytes) }.getOrDefault("")

                StreamingApkWriter(
                    outputFile = tmpAligned,
                    enable16KbSoAlignment = request.enable16KbAlign,
                    cancellationToken = cancelToken
                ).use { writer ->
                    writer.writeBytesEntry("AndroidManifest.xml", rewritten, forceStored = false)
                    for (entry in inZip.entries) {
                        cancelToken?.throwIfCancelled()
                        if (entry.isDirectory || entry.name == "AndroidManifest.xml" || isMetaInfSig(entry.name)) continue
                        writer.copyFromZip(inZip, entry, forceStoredForSo = true)
                    }
                    writer.finish()
                }
            }
            val (pk, cert) = if (privateKey != null && certificate != null) {
                privateKey to certificate
            } else {
                val opts = BouncyCertificateGenerator.KeyOptions(alias = keyAlias, keySize = 2048, commonName = "APK Forge", validityYears = 10)
                val kp = BouncyCertificateGenerator.generateKeyPair(opts)
                kp.private to BouncyCertificateGenerator.generateSelfSignedCertificate(kp, opts)
            }
            val sigReport = signerService.sign(
                ApkSignerService.SignParams(
                    inputApk = tmpAligned,
                    outputApk = outputApk,
                    privateKey = pk,
                    certificate = cert,
                    keyAlias = keyAlias,
                    minSdk = minSdk,
                    enableV1 = true,
                    enableV2 = true,
                    enableV3 = true
                )
            )
            val align = alignEngine.auditAlignment(outputApk)
            return ManifestEditOutcome(
                outputFile = outputApk,
                beforeXmlPreview = beforeXml.take(6000),
                afterXmlPreview = afterXml.take(6000),
                signerFingerprint = sigReport.certSha256Fingerprint,
                is16KbAligned = align.is16KbPageAligned
            )
        } finally {
            tmpAligned.delete()
        }
    }

    fun listNativeAbis(apkFile: File): List<String> {
        val abis = sortedSetOf<String>()
        ZipCompat.openZip(apkFile).use { z ->
            for (e in z.entries) {
                if (!e.isDirectory && e.name.startsWith("lib/") && e.name.endsWith(".so")) {
                    val seg = e.name.removePrefix("lib/").substringBefore('/')
                    if (seg.isNotBlank()) abis.add(seg)
                }
            }
        }
        return abis.toList()
    }

    fun optimizeApk(
        inputApk: File,
        outputApk: File,
        keepAbis: Set<String>,
        enable16KbAlign: Boolean = true,
        keyAlias: String = "apkforge_opt_tool",
        cancelToken: AtomicCancellationToken? = null
    ): OptimizeOutcome {
        val beforeSize = inputApk.length()
        val tmpAligned = File(outputApk.parentFile, "${outputApk.name}.opt.tmp")
        var removedCount = 0
        var minSdk = 26
        try {
            ZipCompat.openZip(inputApk).use { inZip ->
                inZip.getEntry("AndroidManifest.xml")?.let { m ->
                    minSdk = runCatching { xmlEngine.parse(inZip.getInputStream(m)).minSdk.coerceIn(1, 36) }.getOrDefault(26)
                }
                StreamingApkWriter(
                    outputFile = tmpAligned,
                    enable16KbSoAlignment = enable16KbAlign,
                    cancellationToken = cancelToken
                ).use { writer ->
                    for (entry in inZip.entries) {
                        cancelToken?.throwIfCancelled()
                        if (entry.isDirectory || isMetaInfSig(entry.name)) continue
                        if (keepAbis.isNotEmpty() && entry.name.startsWith("lib/") && entry.name.endsWith(".so")) {
                            val abi = entry.name.removePrefix("lib/").substringBefore('/')
                            if (abi !in keepAbis) {
                                removedCount++
                                continue
                            }
                        }
                        writer.copyFromZip(inZip, entry, forceStoredForSo = true)
                    }
                    writer.finish()
                }
            }
            val opts = BouncyCertificateGenerator.KeyOptions(alias = keyAlias, keySize = 2048, commonName = "APK Forge", validityYears = 10)
            val kp = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(kp, opts)
            val sigReport = signerService.sign(
                ApkSignerService.SignParams(
                    inputApk = tmpAligned,
                    outputApk = outputApk,
                    privateKey = kp.private,
                    certificate = cert,
                    keyAlias = keyAlias,
                    minSdk = minSdk,
                    enableV1 = true,
                    enableV2 = true,
                    enableV3 = true
                )
            )
            val align = alignEngine.auditAlignment(outputApk)
            return OptimizeOutcome(
                outputFile = outputApk,
                beforeSizeBytes = beforeSize,
                afterSizeBytes = outputApk.length(),
                removedEntriesCount = removedCount,
                keptAbis = keepAbis.sorted(),
                is16KbAligned = align.is16KbPageAligned,
                nonAlignedSoLibs = align.elfNonAlignedLibs,
                signerFingerprint = sigReport.certSha256Fingerprint
            )
        } finally {
            tmpAligned.delete()
        }
    }

    private fun isMetaInfSig(name: String): Boolean {
        if (!name.startsWith("META-INF/")) return false
        val upper = name.uppercase(Locale.US)
        return upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC") ||
            upper.endsWith(".SF") || upper.endsWith(".MF")
    }

    private fun readGlobalArscStrings(arscBytes: ByteArray, maxStrings: Int): List<String> {
        if (arscBytes.size < 28) return emptyList()
        return runCatching<List<String>> {
            val buf = ByteBuffer.wrap(arscBytes).order(ByteOrder.LITTLE_ENDIAN)
            val rootType = buf.short.toInt() and 0xFFFF
            val rootHeader = buf.short.toInt() and 0xFFFF
            val rootSize = buf.int
            if (rootType != 0x0002 || rootHeader < 12) return@runCatching emptyList()
            val end = arscBytes.size.coerceAtMost(rootSize)
            var pos = rootHeader
            while (pos + 8 <= end) {
                buf.position(pos)
                val type = buf.short.toInt() and 0xFFFF
                buf.short
                val size = buf.int
                if (size < 8 || pos + size > end) break
                if (type == 0x0001 && pos + 28 <= end) {
                    buf.position(pos + 8)
                    val count = buf.int.coerceIn(0, 50_000)
                    buf.int
                    val flags = buf.int
                    val stringsStart = buf.int
                    val isUtf8 = (flags and (1 shl 8)) != 0
                    val offsetsStart = pos + 28
                    val poolBase = pos + stringsStart
                    val out = ArrayList<String>(minOf(count, maxStrings))
                    for (i in 0 until minOf(count, maxStrings)) {
                        if (offsetsStart + i * 4 + 4 > end) break
                        val rel = buf.getInt(offsetsStart + i * 4)
                        val p = poolBase + rel
                        if (p < 0 || p + 2 >= end) continue
                        val str = if (isUtf8) {
                            var cur = p
                            val u16Len = arscBytes[cur].toInt() and 0xFF
                            cur += if ((u16Len and 0x80) != 0) 2 else 1
                            if (cur >= end) continue
                            var u8Len = arscBytes[cur].toInt() and 0xFF
                            if ((u8Len and 0x80) != 0 && cur + 1 < end) {
                                u8Len = ((u8Len and 0x7F) shl 8) or (arscBytes[cur + 1].toInt() and 0xFF)
                                cur += 2
                            } else {
                                cur += 1
                            }
                            if (cur + u8Len <= end) String(arscBytes, cur, u8Len, Charsets.UTF_8) else ""
                        } else {
                            var len = buf.getShort(p).toInt() and 0xFFFF
                            var cur = p + 2
                            if ((len and 0x8000) != 0 && cur + 2 <= end) {
                                len = ((len and 0x7FFF) shl 16) or (buf.getShort(cur).toInt() and 0xFFFF)
                                cur += 2
                            }
                            val byteLen = len * 2
                            if (cur + byteLen <= end) String(arscBytes, cur, byteLen, Charsets.UTF_16LE) else ""
                        }
                        if (str.isNotBlank()) out.add(str)
                    }
                    return@runCatching out
                }
                pos += size
            }
            emptyList()
        }.getOrDefault(emptyList())
    }
}
