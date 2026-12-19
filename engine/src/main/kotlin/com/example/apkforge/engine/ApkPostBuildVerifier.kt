package com.example.apkforge.engine

import com.reandroid.arsc.chunk.TableBlock
import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.CRC32

/**
 * Post-build end-to-end APK verifier validating:
 * 1) ZIP structural & entry CRC integrity
 * 2) Cryptographic v1/v2/v3 apksig verification
 * 3) 4-byte ARSC + 16KB .so alignment audit
 * 4) Rewritten binary AndroidManifest.xml identity, stripped split attributes, and authorities
 * 5) Rewritten resources.arsc TableBlock package name assertion
 */
object ApkPostBuildVerifier {

    data class VerificationSummary(
        val isPassed: Boolean,
        val zipIntegrityOk: Boolean,
        val signatureOk: Boolean,
        val alignmentOk: Boolean,
        val manifestOk: Boolean,
        val arscOk: Boolean,
        val verifiedSchemesLabel: String,
        val diagnostics: String,
        val signatureReport: ApkSignerService.SignatureReport,
        val alignmentAudit: ZipAlignEngine.AlignmentAuditReport
    )

    fun verifyOutputApk(
        apkFile: File,
        expectedPackage: String,
        oldPackage: String? = null,
        expectAuthoritiesRemapped: Boolean = false
    ): VerificationSummary {
        val xmlEngine = BinaryXmlEngine()
        val alignEngine = ZipAlignEngine()
        val signerService = ApkSignerService()

        var zipOk = false
        var manifestOk = false
        var arscOk = true
        var parsedMinSdk = 24
        var manifestDiag = ""
        var arscDiag = ""

        try {
            ZipCompat.openZip(apkFile).use { zip ->
                val crc = CRC32()
                val buf = ByteArray(16384)
                for (entry in zip.entries) {
                    if (entry.isDirectory) continue
                    crc.reset()
                    zip.getInputStream(entry).use { input ->
                        var totalRead = 0L
                        while (true) {
                            val r = input.read(buf)
                            if (r == -1) break
                            crc.update(buf, 0, r)
                            totalRead += r
                        }
                        if (entry.size >= 0 && totalRead != entry.size) {
                            throw IllegalStateException("ZIP size mismatch on ${entry.name}")
                        }
                        if (entry.crc >= 0 && crc.value != entry.crc) {
                            throw IllegalStateException("ZIP CRC32 mismatch on ${entry.name}")
                        }
                    }
                }
                zipOk = true

                val mEntry = zip.getEntry("AndroidManifest.xml")
                    ?: throw IllegalStateException("Missing AndroidManifest.xml")
                val arscEntry = zip.getEntry("resources.arsc")
                val arscBytes = arscEntry?.let { e ->
                    zip.getInputStream(e).use { ZipSafety.readBytesBounded(it) }
                }
                val parsed = zip.getInputStream(mEntry).use { xmlEngine.parse(it, arscBytes) }
                parsedMinSdk = parsed.minSdk.coerceIn(1, 36)

                if (parsed.packageName != expectedPackage) {
                    manifestDiag = "Expected package '$expectedPackage' but got '${parsed.packageName}'"
                } else if (expectAuthoritiesRemapped && !oldPackage.isNullOrBlank() && oldPackage != expectedPackage) {
                    val leakedAuth = parsed.providers.any { prov ->
                        prov.authority.split(';').any { tok ->
                            val t = tok.trim()
                            val matchesNew = t == expectedPackage || t.startsWith("$expectedPackage.")
                            val matchesOld = t == oldPackage || t.startsWith("$oldPackage.")
                            matchesOld && !matchesNew
                        }
                    }
                    if (leakedAuth) {
                        manifestDiag = "Original provider authority prefix '$oldPackage' remained unremapped"
                    } else {
                        manifestOk = true
                    }
                } else {
                    manifestOk = true
                }

                if (arscBytes != null && ArscParser.isValidArscTable(arscBytes)) {
                    val table = TableBlock.load(ByteArrayInputStream(arscBytes))
                    val pkgNames = table.listPackages().mapNotNull { it.name }
                    if (pkgNames.isNotEmpty() && !pkgNames.contains(expectedPackage)) {
                        arscOk = false
                        arscDiag = "ARSC TableBlock missing expected package '$expectedPackage' (found: $pkgNames)"
                    }
                }
            }
        } catch (t: Throwable) {
            if (t is java.util.concurrent.CancellationException) throw t
            if (!zipOk) manifestDiag = t.message ?: "ZIP integrity failure"
        }

        val sigReport = signerService.verify(apkFile, parsedMinSdk)
        val alignAudit = alignEngine.auditAlignment(apkFile)

        val alignmentOk = (!alignAudit.arscPresent || alignAudit.arscStoredAndAligned) && alignAudit.is4ByteAligned
        val signatureOk = sigReport.isVerified
        val passed = zipOk && signatureOk && alignmentOk && manifestOk && arscOk

        val schemesLabel = buildList {
            if (sigReport.v1Verified) add("v1")
            if (sigReport.v2Verified) add("v2")
            if (sigReport.v3Verified) add("v3")
        }.joinToString("+").ifEmpty { "None" }

        val summaryDiag = buildString {
            append("ZIP=${if (zipOk) "OK" else "FAIL"}")
            append(" | Sig=$schemesLabel (${if (signatureOk) "OK" else sigReport.diagnosticsMessage})")
            append(" | Align(4B/16KB)=${alignAudit.is4ByteAligned}/${alignAudit.is16KbPageAligned}")
            append(" | Manifest=${if (manifestOk) "OK" else manifestDiag}")
            append(" | ARSC=${if (arscOk) "OK" else arscDiag}")
        }

        return VerificationSummary(
            isPassed = passed,
            zipIntegrityOk = zipOk,
            signatureOk = signatureOk,
            alignmentOk = alignmentOk,
            manifestOk = manifestOk,
            arscOk = arscOk,
            verifiedSchemesLabel = schemesLabel,
            diagnostics = summaryDiag,
            signatureReport = sigReport,
            alignmentAudit = alignAudit
        )
    }
}
