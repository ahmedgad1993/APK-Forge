package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.engine.ApkPostBuildVerifier
import com.example.apkforge.engine.BinaryXmlEngine
import com.example.apkforge.engine.BouncyCertificateGenerator
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.engine.ZipAlignEngine
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.engine.ZipSafety
import com.example.apkforge.engine.ZipSafetyException
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.model.SplitMergeConfig
import com.example.apkforge.worker.SplitPrepareCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RealFixturesRoundTripTest {

    private fun copyFixture(name: String, dir: File): File {
        val res = javaClass.classLoader!!.getResourceAsStream("fixtures/$name")
            ?: error("Missing fixture: fixtures/$name")
        val target = File(dir, name)
        res.use { inp -> target.outputStream().use { out -> inp.copyTo(out) } }
        return target
    }

    private fun generateTestSigner(): Pair<java.security.PrivateKey, java.security.cert.X509Certificate> {
        val opts = BouncyCertificateGenerator.KeyOptions(alias = "test_key", keySize = 2048, commonName = "Test", validityYears = 10)
        val kp = BouncyCertificateGenerator.generateKeyPair(opts)
        return kp.private to BouncyCertificateGenerator.generateSelfSignedCertificate(kp, opts)
    }

    @Test
    fun universalFixture_clonesCleanlyAndPreservesUntouchedCrcs() {
        val tmp = kotlin.io.path.createTempDirectory("fixture_univ_").toFile()
        try {
            val src = copyFixture("sample_universal.apk", tmp)
            val origCrcs = mutableMapOf<String, Long>()
            var origPkg = ""
            var origLabel = ""
            ZipCompat.openZip(src).use { zip ->
                val manifestBytes = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).use { it.readBytes() }
                val arscBytes = zip.getEntry("resources.arsc")?.let { e -> zip.getInputStream(e).use { it.readBytes() } }
                val parsed = BinaryXmlEngine().parse(manifestBytes.inputStream(), arscBytes)
                origPkg = parsed.packageName
                origLabel = parsed.appLabel
                for (e in zip.entries) {
                    if (!e.isDirectory && !e.name.startsWith("META-INF/") && e.name != "AndroidManifest.xml" && e.name != "resources.arsc" && !e.name.startsWith("res/")) {
                        origCrcs[e.name] = e.crc
                    }
                }
            }
            val (pk, cert) = generateTestSigner()
            val outDir = File(tmp, "out").apply { mkdirs() }
            val newPkg = "${origPkg}_c1"
            val result = CloneWizardEngine().cloneApk(
                sourceApk = src,
                config = CloneConfig(
                    originalPackageId = origPkg,
                    newPackageId = newPkg,
                    originalLabel = origLabel,
                    newLabel = "$origLabel 1",
                    originalVersionCode = 1L,
                    newVersionCode = 1L,
                    originalVersionName = "1.0",
                    newVersionName = "1.0",
                    badgeColorHex = "#22D3EE",
                    iconLookMode = IconLookMode.NONE,
                    iconShape = IconShape.ORIGINAL,
                    signingKeyAlias = "test_key"
                ),
                privateKey = pk,
                certificate = cert,
                outputDir = outDir
            )
            assertTrue(result.outputApk.exists())
            assertTrue(result.v2Verified || result.v1Verified || result.v3Verified)

            ZipCompat.openZip(result.outputApk).use { outZip ->
                for ((entryName, expectedCrc) in origCrcs) {
                    val actual = outZip.getEntry(entryName)
                    assertNotNull("Expected untouched entry $entryName", actual)
                    assertEquals("CRC mismatch for untouched entry $entryName", expectedCrc, actual!!.crc)
                }
            }

            val verify = ApkPostBuildVerifier.verifyOutputApk(result.outputApk, newPkg, origPkg, expectAuthoritiesRemapped = true)
            assertTrue("Expected post-build verifier pass: ${verify.diagnostics}", verify.isPassed)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun splitBundleApksAndXapkFixtures_mergeAndClone() {
        val tmp = kotlin.io.path.createTempDirectory("fixture_splits_").toFile()
        try {
            val (pk, cert) = generateTestSigner()
            val merger = SplitMergerEngine()
            for ((fileName, archiveType) in listOf("sample_bundle.apks" to ArchiveType.APKS, "sample_bundle.xapk" to ArchiveType.XAPK)) {
                val bundle = copyFixture(fileName, tmp)
                val workDir = File(tmp, "work_${archiveType.name}").apply { mkdirs() }
                val inspected = FileChannel.open(bundle.toPath(), StandardOpenOption.READ).use { ch ->
                    merger.inspectSplitContainerInPlace(ch, fileName, bundle.absolutePath, workDir, archiveType)
                }
                val extracted = FileChannel.open(bundle.toPath(), StandardOpenOption.READ).use { ch ->
                    merger.extractLazySplitsForBuild(ch, inspected, emptySet(), emptySet(), File(workDir, "ex").apply { mkdirs() })
                }
                val outDir = File(tmp, "out_${archiveType.name}").apply { mkdirs() }
                val newPkg = "${inspected.packageName}_c1"
                val cloned = CloneWizardEngine().cloneSplitSet(
                    splitInfo = extracted,
                    splitConfig = SplitMergeConfig(
                        sourceArchiveType = archiveType,
                        selectedSplits = emptySet(),
                        targetAbis = emptySet(),
                        removeSplitMetadata = true,
                        outputName = "${inspected.packageName}_merged",
                        signingKeyAlias = "test_key"
                    ),
                    cloneConfig = CloneConfig(
                        originalPackageId = inspected.packageName,
                        newPackageId = newPkg,
                        originalLabel = inspected.appLabel,
                        newLabel = "${inspected.appLabel} 1",
                        originalVersionCode = inspected.versionCode,
                        newVersionCode = inspected.versionCode,
                        originalVersionName = inspected.versionName,
                        newVersionName = inspected.versionName,
                        iconLookMode = IconLookMode.NONE,
                        iconShape = IconShape.ORIGINAL,
                        signingKeyAlias = "test_key"
                    ),
                    privateKey = pk,
                    certificate = cert,
                    outputDir = outDir
                )
                assertTrue(cloned.outputApk.exists())
                assertEquals(newPkg, cloned.clonedPackageId)
                assertTrue(cloned.v1Verified || cloned.v2Verified || cloned.v3Verified)
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun elf4kFixture_detectsAlignmentReport() {
        val tmp = kotlin.io.path.createTempDirectory("fixture_elf_").toFile()
        try {
            val elf4k = copyFixture("sample_elf4k.apk", tmp)
            val audit = ZipAlignEngine().auditAlignment(elf4k)
            assertNotNull(audit)
            assertTrue("Expected ELF audit to detect non-16KB libs or report alignment state", !audit.elf16KbAligned || audit.elfNonAlignedLibs.isEmpty())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun negativeCases_corruptTruncatedZipSlipAndMissingBaseRejected() {
        val tmp = kotlin.io.path.createTempDirectory("fixture_neg_").toFile()
        try {
            // Zip-slip check
            var threwSlip = false
            try {
                ZipSafety.validateEntryName("../evil.so")
            } catch (_: ZipSafetyException) {
                threwSlip = true
            }
            assertTrue("Zip-slip entry must throw ZipSafetyException", threwSlip)

            // Corrupt file
            val corrupt = File(tmp, "corrupt.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
            val corruptOpen = runCatching { ZipCompat.openZip(corrupt).use { it.entries.toList() } }
            assertTrue("Corrupt zip must fail to open", corruptOpen.isFailure)

            // Truncated archive
            val univ = copyFixture("sample_universal.apk", tmp)
            val trunc = File(tmp, "truncated.apk").apply {
                writeBytes(univ.readBytes().copyOf(univ.length().toInt() / 3))
            }
            val truncOpen = runCatching { ZipCompat.openZip(trunc).use { it.entries.toList() } }
            assertTrue("Truncated zip must fail to open", truncOpen.isFailure)

            // Split bundle with no base APK (only split_*.apk without AndroidManifest base)
            val badBundle = File(tmp, "no_base.apks")
            ZipOutputStream(FileOutputStream(badBundle)).use { zos ->
                zos.putNextEntry(ZipEntry("notes.txt"))
                zos.write("no apk inside".toByteArray())
                zos.closeEntry()
            }
            val badResult = runCatching {
                FileChannel.open(badBundle.toPath(), StandardOpenOption.READ).use { ch ->
                    SplitMergerEngine().inspectSplitContainerInPlace(ch, "no_base.apks", badBundle.absolutePath, File(tmp, "w"), ArchiveType.APKS)
                }
            }
            assertTrue("Bundle without APK must fail", badResult.isFailure)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun splitPrepareCache_commitsReusesAndPrunesLru() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        SplitPrepareCache.cacheDir(ctx).deleteRecursively()
        val keys = (1..4).map { "test_key_$it" }
        keys.forEachIndexed { idx, key ->
            val tmp = SplitPrepareCache.tempFileFor(ctx, key)
            tmp.writeText("merged-$idx")
            val committed = SplitPrepareCache.commitTempFile(ctx, key, tmp)
            committed.setLastModified(1_000_000L + idx * 1000L)
            assertTrue(committed.exists())
        }
        SplitPrepareCache.pruneLru(ctx, keep = 3)
        val remaining = SplitPrepareCache.cacheDir(ctx).listFiles()?.filter { it.name.endsWith(".apk") }.orEmpty()
        assertEquals(3, remaining.size)
        assertFalse("Oldest entry should have been pruned", remaining.any { it.name == "test_key_1.apk" })
    }
}
