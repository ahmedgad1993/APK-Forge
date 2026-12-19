package com.example.apkforge.engine

import com.example.apkforge.model.CompatibilityVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StressFixtureAndCatalogTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun knownAppBehaviorCatalogIdentifiesPopularFamiliesAndLeavesUnknownNull() {
        assertTrue(KnownAppBehaviorCatalog.schemaVersion >= 1)
        assertTrue(KnownAppBehaviorCatalog.entries.isNotEmpty())

        val wa = KnownAppBehaviorCatalog.findForPackage("com.whatsapp")
        assertNotNull(wa)
        assertEquals(CompatibilityVerdict.UNLIKELY, wa!!.parsedVerdict())
        assertTrue(wa.alternativeEn.contains("multi-account", ignoreCase = true))

        val w4b = KnownAppBehaviorCatalog.findForPackage("com.whatsapp.w4b")
        assertNotNull(w4b)
        assertEquals("WhatsApp", w4b!!.family)

        val ig = KnownAppBehaviorCatalog.findForPackage("com.instagram.android")
        assertNotNull(ig)
        assertEquals(CompatibilityVerdict.WORKS_WITH_LIMITS, ig!!.parsedVerdict())

        assertNull(KnownAppBehaviorCatalog.findForPackage("com.custom.owned.tool"))
    }

    @Test
    fun stressFixture16KbAlignedStoredSoAndMultiDexAlignsAndSigns() {
        val apkFile = tempFolder.newFile("stress_fixture_raw.apk")
        val alignedFile = tempFolder.newFile("stress_fixture_aligned.apk")

        // Build a synthetic WhatsApp-class multi-dex APK with stored 16KB-aligned ELF .so
        val fakeElf = ByteArray(4096)
        fakeElf[0] = 0x7F; fakeElf[1] = 'E'.code.toByte(); fakeElf[2] = 'L'.code.toByte(); fakeElf[3] = 'F'.code.toByte()
        fakeElf[4] = 2 // 64-bit
        fakeElf[5] = 1 // little-endian
        // Little-endian e_type=ET_DYN(3), e_machine=EM_AARCH64(183)
        val hdr = ByteBuffer.wrap(fakeElf).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(16, 3)
        hdr.putShort(18, 183)
        hdr.putLong(32, 64L) // e_phoff
        hdr.putShort(54, 56) // e_phentsize
        hdr.putShort(56, 1)  // e_phnum
        // PT_LOAD program header at offset 64 with p_align=16384
        hdr.putInt(64, 1)        // p_type = PT_LOAD
        hdr.putLong(64 + 48, 16384L) // p_align = 16 KB

        ZipOutputStream(FileOutputStream(apkFile)).use { zos ->
            // Multi-dex
            for (d in 1..3) {
                val name = if (d == 1) "classes.dex" else "classes$d.dex"
                zos.putNextEntry(ZipEntry(name))
                zos.write(("dex\n039\u0000" + "payload_$d".repeat(64)).toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            // Stored resources.arsc
            val arscBytes = ByteArray(256) { 0x02 }
            val arscEntry = ZipEntry("resources.arsc").apply {
                method = ZipEntry.STORED
                size = arscBytes.size.toLong()
                compressedSize = arscBytes.size.toLong()
                crc = CRC32().apply { update(arscBytes) }.value
            }
            zos.putNextEntry(arscEntry)
            zos.write(arscBytes)
            zos.closeEntry()

            // Stored arm64-v8a .so
            val soEntry = ZipEntry("lib/arm64-v8a/libstress.so").apply {
                method = ZipEntry.STORED
                size = fakeElf.size.toLong()
                compressedSize = fakeElf.size.toLong()
                crc = CRC32().apply { update(fakeElf) }.value
            }
            zos.putNextEntry(soEntry)
            zos.write(fakeElf)
            zos.closeEntry()

            // Minimal placeholder manifest entry for align test
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(ByteArrayOutputStream().apply { write(byteArrayOf(0x03, 0x00, 0x08, 0x00)) }.toByteArray())
            zos.closeEntry()
        }

        val alignResult = ZipAlignEngine().alignApk(apkFile, alignedFile, enable16KbSoAlignment = true)
        assertTrue("Expected alignment to succeed", alignResult.outputSizeBytes > 0L)

        val verify = ZipAlignEngine().auditAlignment(alignedFile)
        assertTrue("Expected 4-byte/16KB alignment check to pass: $verify", verify.is4ByteAligned && verify.is16KbPageAligned)

        // Sign with a fresh per-package key via BouncyCertificateGenerator + ApkSignerService
        val keyOpts = BouncyCertificateGenerator.KeyOptions(
            alias = "stress_test_key",
            isEc = false,
            keySize = 2048,
            commonName = "Stress Test",
            organization = "APK Forge",
            validityYears = 10
        )
        val kp = BouncyCertificateGenerator.generateKeyPair(keyOpts)
        val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(kp, keyOpts)
        val signedFile = tempFolder.newFile("stress_fixture_signed.apk")
        val sigReport = ApkSignerService().sign(
            ApkSignerService.SignParams(
                inputApk = alignedFile,
                outputApk = signedFile,
                privateKey = kp.private,
                certificate = cert,
                keyAlias = "stress_test_key",
                minSdk = 26,
                enableV1 = true,
                enableV2 = true,
                enableV3 = true
            )
        )
        assertTrue(signedFile.exists() && signedFile.length() > 0L)
        assertTrue("Expected signed stress fixture to verify", sigReport.isVerified)
        assertTrue("Expected v2 signature", sigReport.v2Verified)
    }
}
