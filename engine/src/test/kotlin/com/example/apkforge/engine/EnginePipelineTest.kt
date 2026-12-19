package com.example.apkforge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class EnginePipelineTest {

    private fun newTempDir(prefix: String): File =
        File(System.getProperty("java.io.tmpdir"), "${prefix}_${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun zipSafetyRejectsZipSlipAndCancellationAndRatio() {
        val tempDir = newTempDir("zipsafety")
        try {
            var threwSlip = false
            try {
                ZipSafety.resolveSafeEntryPath(tempDir, "../../etc/passwd")
            } catch (_: ZipSafetyException) {
                threwSlip = true
            }
            assertTrue("Expected ZipSafetyException on ../ traversal", threwSlip)

            var threwAbs = false
            try {
                ZipSafety.validateEntryName("/absolute/path.apk")
            } catch (_: ZipSafetyException) {
                threwAbs = true
            }
            assertTrue("Expected ZipSafetyException on leading slash", threwAbs)

            var threwRatio = false
            try {
                ZipSafety.checkEntryLimits(
                    entryIndex = 0,
                    entryName = "bomb.bin",
                    declaredUncompressedSize = 500L * 1024 * 1024,
                    compressedSize = 1024L,
                    runningTotalUncompressed = 0L
                )
            } catch (_: ZipSafetyException) {
                threwRatio = true
            }
            assertTrue("Expected ZipSafetyException on extreme compression ratio", threwRatio)

            val token = AtomicCancellationToken()
            token.cancel()
            var threwCancel = false
            try {
                ZipSafety.copyBounded(
                    input = ByteArrayInputStream(ByteArray(1024)),
                    output = ByteArrayOutputStream(),
                    cancellationToken = token
                )
            } catch (_: CancellationException) {
                threwCancel = true
            }
            assertTrue("Expected CancellationException when token is cancelled", threwCancel)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun elfInspectorDistinguishes4KbAnd16KbPtLoad() {
        val elf4k = buildMinimalElf64(ptLoadAlign = 0x1000L)
        val res4k = ElfAlignmentInspector.inspectBytes(elf4k)
        assertTrue(res4k.isValidElf)
        assertTrue(res4k.is64Bit)
        assertEquals(0x1000L, res4k.minLoadAlign)
        assertFalse(res4k.is16KbElfAligned)

        val elf16k = buildMinimalElf64(ptLoadAlign = 0x4000L)
        val res16k = ElfAlignmentInspector.inspectBytes(elf16k)
        assertTrue(res16k.isValidElf)
        assertEquals(0x4000L, res16k.minLoadAlign)
        assertTrue(res16k.is16KbElfAligned)
    }

    @Test
    fun streamingApkWriterAligns4bAnd16KbSinglePassAndSignsCleanly() {
        val tempDir = newTempDir("stream_writer")
        try {
            val outApk = File(tempDir, "streamed.apk")
            val signedApk = File(tempDir, "signed.apk")
            val elf16k = buildMinimalElf64(ptLoadAlign = 0x4000L)

            StreamingApkWriter(outApk, enable16KbSoAlignment = true).use { writer ->
                writer.writeBytesEntry("AndroidManifest.xml", byteArrayOf(3, 0, 8, 0, 8, 0, 0, 0), forceStored = false)
                writer.writeBytesEntry("resources.arsc", "RES_TABLE_PAYLOAD".toByteArray(), forceStored = true)
                writer.writeBytesEntry("lib/arm64-v8a/libgood16k.so", elf16k, forceStored = true)
                writer.writeBytesEntry("classes.dex", "DEX_BYTES_TEST".toByteArray(), forceStored = false)
                val summary = writer.finish()
                assertEquals(4, summary.totalEntries)
                assertEquals(2, summary.storedEntries)
                assertEquals(1, summary.aligned16kEntries)
                assertEquals(1, summary.aligned4bEntries)
            }

            val opts = BouncyCertificateGenerator.KeyOptions(alias = "jvm_test", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)
            val sigReport = ApkSignerService().sign(
                ApkSignerService.SignParams(
                    inputApk = outApk,
                    outputApk = signedApk,
                    privateKey = pair.private,
                    certificate = cert,
                    keyAlias = "jvm_test",
                    minSdk = 24
                )
            )
            assertTrue(sigReport.isVerified)

            val audit = ZipAlignEngine().auditAlignment(signedApk)
            assertTrue(audit.arscStoredAndAligned)
            assertTrue(audit.is4ByteAligned)
            assertTrue(audit.zip16KbAligned)
            assertTrue(audit.elf16KbAligned)
            assertTrue(audit.is16KbPageAligned)

            ZipCompat.openZip(signedApk).use { zip ->
                val soEntry = zip.getEntry("lib/arm64-v8a/libgood16k.so")
                assertEquals(0L, soEntry.dataOffset % 16384L)
                val arscEntry = zip.getEntry("resources.arsc")
                assertEquals(0L, arscEntry.dataOffset % 4L)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun buildMinimalElf64(ptLoadAlign: Long): ByteArray {
        val total = 64 + 56
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x7F)
        buf.put('E'.code.toByte())
        buf.put('L'.code.toByte())
        buf.put('F'.code.toByte())
        buf.put(2) // ELFCLASS64
        buf.put(1) // ELFDATA2LSB
        buf.put(1) // EV_CURRENT
        buf.position(16)
        buf.putShort(3) // ET_DYN
        buf.putShort(183.toShort()) // EM_AARCH64
        buf.putInt(1)
        buf.putLong(0L) // e_entry
        buf.putLong(64L) // e_phoff
        buf.putLong(0L) // e_shoff
        buf.putInt(0)
        buf.putShort(64) // e_ehsize
        buf.putShort(56) // e_phentsize
        buf.putShort(1) // e_phnum
        buf.position(64)
        buf.putInt(1) // PT_LOAD
        buf.putInt(5) // PF_R | PF_X
        buf.putLong(0L) // p_offset
        buf.putLong(0L) // p_vaddr
        buf.putLong(0L) // p_paddr
        buf.putLong(total.toLong()) // p_filesz
        buf.putLong(total.toLong()) // p_memsz
        buf.putLong(ptLoadAlign) // p_align
        return buf.array()
    }

    @Test
    fun arscPackageMismatchThrowsAndResXmlPackageRefsRewriteCleanly() {
        val sampleApk = File("app/src/test/resources/fixtures/sample_universal.apk")
            .takeIf { it.exists() }
            ?: File("../app/src/test/resources/fixtures/sample_universal.apk")
        assertTrue("Expected fixture sample_universal.apk to exist", sampleApk.exists())

        val engine = BinaryXmlEngine()
        ZipCompat.openZip(sampleApk).use { z ->
            val arscBytes = z.getInputStream(z.getEntry("resources.arsc")).readBytes()
            val filePathsBytes = z.getInputStream(z.getEntry("res/xml/file_paths.xml")).readBytes()
            val manifestBytes = z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes()

            // 1. Mismatched package name in resources.arsc must throw rather than silently succeed
            var threwMismatch = false
            try {
                engine.rewriteArscForClone(
                    arscBytes = arscBytes,
                    oldPackage = "com.nonexistent.pkg",
                    newPackage = "com.clone.pkg"
                )
            } catch (e: IllegalStateException) {
                threwMismatch = e.message?.contains("ARSC package mismatch") == true
            }
            assertTrue("Expected ARSC package mismatch IllegalStateException", threwMismatch)

            // 2. ARSC label override + package rename works cleanly
            val parsedOrig = engine.parse(manifestBytes.inputStream(), arscBytes)
            val clonedArsc = engine.rewriteArscForClone(
                arscBytes = arscBytes,
                oldPackage = "com.demo.notes",
                newPackage = "com.demo.notes1",
                customLabel = "Notes Cloned Label",
                labelResId = null
            )
            assertTrue(String(clonedArsc, Charsets.UTF_16LE).contains("com.demo.notes1"))
            assertEquals("Notes Sample", parsedOrig.appLabel)

            // 3. res/xml/file_paths.xml literal package ref rewritten
            val patchedFilePaths = engine.rewriteResXmlPackageReferences(
                xmlBytes = filePathsBytes,
                oldPackageName = "com.demo.notes",
                newPackageName = "com.demo.notes1"
            )
            assertTrue("Expected res/xml/file_paths.xml to be modified", patchedFilePaths != null)
            val decodedPaths = engine.decodeToXml(patchedFilePaths!!, clonedArsc)
            assertTrue(decodedPaths.contains("com.demo.notes1/exports/"))
            assertFalse(decodedPaths.contains("com.demo.notes/exports/"))
        }
    }

    @Test
    fun dexCompatibilityScannerDetectsHardcodedPackageAndSecuritySignals() {
        val sampleApk = File("app/src/test/resources/fixtures/sample_universal.apk")
            .takeIf { it.exists() }
            ?: File("../app/src/test/resources/fixtures/sample_universal.apk")
        assertTrue(sampleApk.exists())

        val realReport = DexCompatibilityScanner.scanApk(sampleApk, "com.demo.notes", hasNativeLibs = false)
        assertEquals(1, realReport.dexFilesScanned)
        assertTrue(realReport.totalStringsScanned > 5)
        assertTrue("Expected hardcoded package string refs in sample_universal classes.dex", realReport.hardcodedPackageCount >= 1)
        assertFalse(realReport.hasPlayIntegrityOrLicensing)

        // Synthetic DEX string pool containing security & GMS signals
        val syntheticDex = buildMinimalDexWithStrings(
            listOf(
                "Lcom/google/firebase/FirebaseApp;",
                "Lcom/google/android/play/core/integrity/IntegrityManager;",
                "GET_SIGNING_CERTIFICATES",
                "SHA-256",
                "com.orig.app.provider"
            )
        )
        val tempApk = File.createTempFile("dex_scan_", ".apk")
        try {
            StreamingApkWriter(tempApk, enable16KbSoAlignment = false).use { w ->
                w.writeBytesEntry("AndroidManifest.xml", byteArrayOf(3, 0, 8, 0, 8, 0, 0, 0), forceStored = false)
                w.writeBytesEntry("classes.dex", syntheticDex, forceStored = false)
                w.finish()
            }
            val secReport = DexCompatibilityScanner.scanApk(tempApk, "com.orig.app", hasNativeLibs = true)
            assertTrue(secReport.hasFirebaseOrGms)
            assertTrue(secReport.hasPlayIntegrityOrLicensing)
            assertTrue(secReport.hasSignatureSelfCheck)
            assertEquals(1, secReport.hardcodedPackageCount)
            assertTrue(secReport.risks.any { it.level == com.example.apkforge.model.RiskLevel.CRITICAL })
        } finally {
            tempApk.delete()
        }
    }

    @Test
    fun postBuildVerifierPassesCleanCloneAndRejectsMismatch() {
        val sampleApk = File("app/src/test/resources/fixtures/sample_universal.apk")
            .takeIf { it.exists() }
            ?: File("../app/src/test/resources/fixtures/sample_universal.apk")
        assertTrue(sampleApk.exists())

        val tempDir = newTempDir("verify_post_m5")
        try {
            val opts = BouncyCertificateGenerator.KeyOptions(alias = "m5_v", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)

            val res = CloneWizardEngine().cloneApk(
                sourceApk = sampleApk,
                config = com.example.apkforge.model.CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.verified",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes Verified",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    signingKeyAlias = "m5_v"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            val ok = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = res.outputApk,
                expectedPackage = "com.demo.notes.verified",
                oldPackage = "com.demo.notes",
                expectAuthoritiesRemapped = true
            )
            assertTrue("Expected PostBuildVerifier to pass: ${ok.diagnostics}", ok.isPassed)
            assertTrue(ok.zipIntegrityOk)
            assertTrue(ok.signatureOk)
            assertTrue(ok.alignmentOk)
            assertTrue(ok.manifestOk)
            assertTrue(ok.arscOk)

            val mismatch = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = res.outputApk,
                expectedPackage = "com.demo.wrongpkg",
                oldPackage = "com.demo.notes",
                expectAuthoritiesRemapped = false
            )
            assertFalse(mismatch.isPassed)
            assertFalse(mismatch.manifestOk)
            assertFalse(mismatch.arscOk)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun buildMinimalDexWithStrings(strings: List<String>): ByteArray {
        val stringDataOut = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        val stringIdsOff = 0x70
        val dataStart = stringIdsOff + strings.size * 4
        for (i in strings.indices) {
            offsets[i] = dataStart + stringDataOut.size()
            val utf8 = strings[i].toByteArray(Charsets.UTF_8)
            // Single-byte ULEB128 length (tests keep strings < 127 chars)
            stringDataOut.write(strings[i].length)
            stringDataOut.write(utf8)
            stringDataOut.write(0)
        }
        val strData = stringDataOut.toByteArray()
        val totalSize = dataStart + strData.size
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("dex\n035\u0000".toByteArray(Charsets.US_ASCII))
        buf.putInt(0x20, totalSize) // file_size
        buf.putInt(0x24, 0x70) // header_size
        buf.putInt(0x28, 0x12345678) // endian_tag
        buf.putInt(0x38, strings.size) // string_ids_size
        buf.putInt(0x3C, stringIdsOff) // string_ids_off
        buf.position(stringIdsOff)
        offsets.forEach { buf.putInt(it) }
        buf.put(strData)
        return buf.array()
    }
}
