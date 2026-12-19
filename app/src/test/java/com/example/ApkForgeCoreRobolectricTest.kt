package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.engine.ApkSignerService
import com.example.apkforge.engine.ArscParser
import com.example.apkforge.engine.BinaryXmlEngine
import com.example.apkforge.engine.BouncyCertificateGenerator
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.PackageAnalyzer
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.engine.ZipAlignEngine
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.SplitMergeConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApkForgeCoreRobolectricTest {

    @Test
    fun readStringFromContext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("APK Forge", appName)
    }

    @Test
    fun packageIdValidationTests() {
        assertNull(CloneWizardEngine.validatePackageId("com.example.app"))
        assertNull(CloneWizardEngine.validatePackageId("com.google.kr1"))
        assertNull(CloneWizardEngine.validatePackageId("org.apkforge.dual_app"))

        assertNotNull(CloneWizardEngine.validatePackageId(""))
        assertNotNull(CloneWizardEngine.validatePackageId("singleword"))
        assertNotNull(CloneWizardEngine.validatePackageId("com..emptysegment"))
        assertNotNull(CloneWizardEngine.validatePackageId("123.starts.with.number"))
        assertNotNull(CloneWizardEngine.validatePackageId("com.hyphen-not-allowed.app"))
    }

    @Test
    fun archiveTypeDetectionTests() {
        assertEquals(ArchiveType.APK, ArchiveType.fromFileName("myapp.apk"))
        assertEquals(ArchiveType.APKS, ArchiveType.fromFileName("bundle.apks"))
        assertEquals(ArchiveType.APKM, ArchiveType.fromFileName("installer.apkm"))
        assertEquals(ArchiveType.XAPK, ArchiveType.fromFileName("game.xapk"))
        assertEquals(ArchiveType.ZIP, ArchiveType.fromFileName("splits.zip"))
        assertEquals(ArchiveType.UNKNOWN, ArchiveType.fromFileName("document.pdf"))
    }

    @Test
    fun bouncyCertificateGeneratorRsaAndEcTest() {
        val rsaOptions = BouncyCertificateGenerator.KeyOptions(
            alias = "test_rsa_key",
            isEc = false,
            keySize = 3072,
            commonName = "Test Developer",
            organization = "Test Org",
            validityYears = 10
        )
        val rsaPair = BouncyCertificateGenerator.generateKeyPair(rsaOptions)
        val rsaCert = BouncyCertificateGenerator.generateSelfSignedCertificate(rsaPair, rsaOptions)

        assertNotNull(rsaCert)
        assertEquals("RSA", rsaCert.publicKey.algorithm)
        assertTrue(rsaCert.subjectDN.name.contains("CN=Test Developer"))
        rsaCert.verify(rsaPair.public)

        val ecOptions = BouncyCertificateGenerator.KeyOptions(
            alias = "test_ec_key",
            isEc = true,
            keySize = 256,
            commonName = "EC Developer",
            organization = "EC Org",
            validityYears = 15
        )
        val ecPair = BouncyCertificateGenerator.generateKeyPair(ecOptions)
        val ecCert = BouncyCertificateGenerator.generateSelfSignedCertificate(ecPair, ecOptions)
        assertEquals("EC", ecCert.publicKey.algorithm)
        ecCert.verify(ecPair.public)
    }

    @Test
    fun binaryXmlStructuralRewriteAndDecodeTest() {
        val xmlEngine = BinaryXmlEngine()
        val rawAxml = buildRichBinaryXml(
            packageName = "com.orig.app",
            appLabel = "Original Label",
            versionCode = 42,
            versionName = "2.1.0",
            sharedUserId = "com.orig.shared",
            isSplitRequired = true
        )

        val parsedOrig = rawAxml.inputStream().use { xmlEngine.parse(it) }
        assertEquals("com.orig.app", parsedOrig.packageName)
        assertEquals("Original Label", parsedOrig.appLabel)
        assertEquals(42L, parsedOrig.versionCode)
        assertEquals("2.1.0", parsedOrig.versionName)
        assertEquals("com.orig.shared", parsedOrig.sharedUserId)
        assertTrue(parsedOrig.isSplitRequired)
        assertTrue(parsedOrig.permissions.contains("android.permission.CAMERA"))
        assertTrue(parsedOrig.permissions.contains("com.orig.app.permission.CUSTOM"))

        val decodedXml = xmlEngine.decodeToXml(rawAxml)
        assertTrue(decodedXml.contains("<manifest"))
        assertTrue(decodedXml.contains("package=\"com.orig.app\""))
        assertTrue(decodedXml.contains("<provider"))

        val rewritten = xmlEngine.rewriteManifest(
            rawAxml,
            BinaryXmlEngine.RewriteConfig(
                oldPackageName = "com.orig.app",
                newPackageName = "com.clone.app",
                rewriteAuthorities = true,
                stripSplitMetadata = true,
                customLabel = "Cloned App",
                newVersionName = "2.2.0-clone",
                newVersionCode = 99L,
                stripSharedUserId = true,
                removePermissions = setOf("android.permission.CAMERA"),
                expandRelativeClasses = true
            )
        )

        val parsedNew = rewritten.inputStream().use { xmlEngine.parse(it) }
        assertEquals("com.clone.app", parsedNew.packageName)
        assertEquals("Cloned App", parsedNew.appLabel)
        assertEquals(99L, parsedNew.versionCode)
        assertEquals("2.2.0-clone", parsedNew.versionName)
        assertNull(parsedNew.sharedUserId)
        assertFalse(parsedNew.isSplitRequired)
        assertFalse(parsedNew.permissions.contains("android.permission.CAMERA"))
        assertTrue(parsedNew.permissions.contains("com.clone.app.permission.CUSTOM"))
        assertTrue(parsedNew.activities.contains("com.orig.app.MainActivity"))
        assertEquals(1, parsedNew.providers.size)
        assertEquals(
            "com.clone.app.fileprovider;com.clone.app.workmanager",
            parsedNew.providers.first().authority
        )
    }

    @Test
    fun arscParserResolutionTest() {
        val arscBytes = buildMinimalArsc(pkgId = 0x7F, typeId = 0x01, resolvedLabel = "Galaxy Note App")
        val resolved = ArscParser.resolveStringResource(arscBytes, 0x7F010000)
        assertEquals("Galaxy Note App", resolved)
    }

    @Test
    fun zipAlign16KbAndAuditTest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "zipalign_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val rawApk = File(tempDir, "raw.apk")
            val alignedApk = File(tempDir, "aligned.apk")

            FileOutputStream(rawApk).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                    zos.write(byteArrayOf(1, 2, 3, 4))
                    zos.closeEntry()

                    zos.putNextEntry(ZipEntry("resources.arsc"))
                    zos.write("ARSC_TABLE".toByteArray())
                    zos.closeEntry()

                    val soData = ByteArray(128) { 0x7F }
                    val soEntry = ZipEntry("lib/arm64-v8a/libnative.so").apply {
                        method = ZipEntry.STORED
                        size = soData.size.toLong()
                        compressedSize = soData.size.toLong()
                        crc = CRC32().apply { update(soData) }.value
                    }
                    zos.putNextEntry(soEntry)
                    zos.write(soData)
                    zos.closeEntry()
                }
            }

            val alignEngine = ZipAlignEngine()
            val preAudit = alignEngine.auditAlignment(rawApk)
            assertTrue(preAudit.arscPresent)
            assertFalse(preAudit.arscStoredAndAligned)

            val result = alignEngine.alignApk(rawApk, alignedApk, enable16KbSoAlignment = true)
            assertTrue(result.aligned16kEntries >= 1)

            val postAudit = alignEngine.auditAlignment(alignedApk)
            assertTrue(postAudit.arscStoredAndAligned)
            assertTrue(postAudit.is4ByteAligned)
            assertTrue(postAudit.is16KbPageAligned)
            assertEquals(1, postAudit.aligned16KbLibCount)
            assertEquals(0, postAudit.unalignedStoredCount)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cloneAndResignPipelineTest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "clone_resign_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val sourceApk = File(tempDir, "source.apk")
            val axml = buildRichBinaryXml(
                packageName = "com.source.demo",
                appLabel = "Demo App",
                versionCode = 10,
                versionName = "1.0",
                sharedUserId = null,
                isSplitRequired = false
            )
            val pngBaos = ByteArrayOutputStream()
            val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            bmp.compress(Bitmap.CompressFormat.PNG, 100, pngBaos)
            bmp.recycle()

            FileOutputStream(sourceApk).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                    zos.write(axml)
                    zos.closeEntry()

                    zos.putNextEntry(ZipEntry("res/mipmap-xxhdpi-v4/ic_launcher.png"))
                    zos.write(pngBaos.toByteArray())
                    zos.closeEntry()

                    zos.putNextEntry(ZipEntry("classes.dex"))
                    zos.write("DEX_PAYLOAD".toByteArray())
                    zos.closeEntry()
                }
            }

            val opts = BouncyCertificateGenerator.KeyOptions(alias = "clone_test_key", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)

            val cloneEngine = CloneWizardEngine(com.example.apkforge.engine.AndroidIconRasterizer())
            val cloneRes = cloneEngine.cloneApk(
                sourceApk = sourceApk,
                config = CloneConfig(
                    originalPackageId = "com.source.demo",
                    newPackageId = "com.source.demo2",
                    originalLabel = "Demo App",
                    newLabel = "Demo Two",
                    originalVersionCode = 10,
                    newVersionCode = 12,
                    originalVersionName = "1.0",
                    newVersionName = "1.2",
                    badgeColorHex = "#22D3EE",
                    removePermissions = setOf("android.permission.CAMERA"),
                    rewriteAuthorities = true,
                    signingKeyAlias = "clone_test_key"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            assertTrue(cloneRes.outputApk.exists())
            assertTrue(cloneRes.v2Verified)
            assertEquals(1, cloneRes.badgedIconCount)

            val resignRes = cloneEngine.resignAndAlignApk(
                sourceApk = sourceApk,
                packageIdHint = "com.source.demo",
                privateKey = pair.private,
                certificate = cert,
                keyAlias = "clone_test_key",
                outputDir = tempDir
            )
            assertTrue(resignRes.outputApk.exists())
            val sigVerify = ApkSignerService().verify(resignRes.outputApk)
            assertTrue(sigVerify.isVerified)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun splitMergerUniversalMergeTest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "split_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val baseApk = File(tempDir, "base.apk")
            val arm64Split = File(tempDir, "config.arm64_v8a.apk")
            val x86Split = File(tempDir, "config.x86_64.apk")
            val bundleApks = File(tempDir, "bundle.apks")

            val baseAxml = buildRichBinaryXml(
                packageName = "com.split.sample",
                appLabel = "Split App",
                versionCode = 50,
                versionName = "5.0",
                sharedUserId = null,
                isSplitRequired = true
            )
            writeSimpleApk(baseApk, baseAxml, mapOf("classes.dex" to "BASE_DEX".toByteArray()))
            writeSimpleApk(
                arm64Split,
                buildSplitManifest("com.split.sample", 50, "config.arm64_v8a"),
                mapOf("lib/arm64-v8a/libengine.so" to ByteArray(64) { 1 })
            )
            writeSimpleApk(
                x86Split,
                buildSplitManifest("com.split.sample", 50, "config.x86_64"),
                mapOf("lib/x86_64/libengine.so" to ByteArray(64) { 2 })
            )

            FileOutputStream(bundleApks).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    listOf(baseApk, arm64Split, x86Split).forEach { f ->
                        zos.putNextEntry(ZipEntry(f.name))
                        zos.write(f.readBytes())
                        zos.closeEntry()
                    }
                }
            }

            val merger = SplitMergerEngine()
            val workDir = File(tempDir, "extracted")
            val splitInfo = merger.extractAndValidateSplitSet(bundleApks, workDir, ArchiveType.APKS)
            assertEquals("com.split.sample", splitInfo.packageName)
            assertEquals(listOf("arm64-v8a", "x86_64"), splitInfo.availableAbis)

            val opts = BouncyCertificateGenerator.KeyOptions(alias = "split_key", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)

            val merged = merger.mergeUniversalApk(
                splitInfo = splitInfo,
                config = SplitMergeConfig(
                    sourceArchiveType = ArchiveType.APKS,
                    selectedSplits = setOf("config.arm64_v8a.apk", "config.x86_64.apk"),
                    targetAbis = setOf("arm64-v8a"),
                    removeSplitMetadata = true,
                    outputName = "split_sample_arm64",
                    signingKeyAlias = "split_key"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            assertTrue(merged.outputApk.exists())
            assertEquals(listOf("arm64-v8a"), merged.mergedAbis)
            val verify = ApkSignerService().verify(merged.outputApk)
            assertTrue(verify.isVerified)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun keyManagerPerPackageDeterminismAndIsolationTest() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km1 = KeyManager(context)
        km1.keystoreDir.listFiles()?.forEach { it.delete() }

        val credA1 = km1.ensureKeyForPackage("com.demo.alpha")
        val credB = km1.ensureKeyForPackage("com.demo.beta")

        assertNotEquals(credA1.alias, credB.alias)
        assertNotEquals(credA1.sha256Fingerprint, credB.sha256Fingerprint)
        assertNotEquals(credA1.fileName, credB.fileName)
        assertTrue(credA1.certificate.subjectX500Principal.name.contains("com.demo.alpha"))
        assertTrue(credB.certificate.subjectX500Principal.name.contains("com.demo.beta"))

        // Cold restart: same target package ID must deterministically reload the exact same certificate
        val km2 = KeyManager(context)
        val credA2 = km2.ensureKeyForPackage("COM.DEMO.ALPHA")
        assertEquals(credA1.alias, credA2.alias)
        assertEquals(credA1.sha256Fingerprint, credA2.sha256Fingerprint)
        assertEquals(credA1.certificate.serialNumber, credA2.certificate.serialNumber)
    }

    @Test
    fun manifestMetadataPermissionRemappingAndUniqueCloneOutputTest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "meta_clone_test_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val strings = mutableListOf(
                "http://schemas.android.com/apk/res/android", // 0
                "android", // 1
                "package", // 2
                "versionCode", // 3
                "versionName", // 4
                "compileSdkVersion", // 5
                "installLocation", // 6
                "minSdkVersion", // 7
                "targetSdkVersion", // 8
                "name", // 9
                "label", // 10
                "debuggable", // 11
                "allowBackup", // 12
                "usesCleartextTraffic", // 13
                "authorities", // 14
                "permission", // 15
                "readPermission", // 16
                "writePermission", // 17
                "exported", // 18
                "manifest", // 19
                "uses-sdk", // 20
                "uses-feature", // 21
                "uses-permission-sdk-23", // 22
                "permission-tree", // 23
                "application", // 24
                "provider", // 25
                "com.meta.orig", // 26
                "3.4.5", // 27
                "Meta Scanner", // 28
                "android.hardware.nfc", // 29
                "android.permission.POST_NOTIFICATIONS", // 30
                "com.meta.orig.permission.INTERNAL", // 31
                "com.meta.orig.permission.READ_VAULT", // 32
                "com.meta.orig.permission.WRITE_VAULT", // 33
                "com.meta.orig.vaultprovider", // 34
                ".VaultProvider" // 35
            )

            val axml = assembleAxml(strings) { baos ->
                baos.write(startNs(0, 1))
                baos.write(
                    startElem(
                        19,
                        listOf(
                            Triple(-1, 2, strAttr(26)),
                            Triple(0, 3, intAttr(345)),
                            Triple(0, 4, strAttr(27)),
                            Triple(0, 5, intAttr(35)),
                            Triple(0, 6, intAttr(0))
                        )
                    )
                )
                baos.write(
                    startElem(
                        20,
                        listOf(
                            Triple(0, 7, intAttr(26)),
                            Triple(0, 8, intAttr(35))
                        )
                    )
                )
                baos.write(endElem(20))

                baos.write(startElem(21, listOf(Triple(0, 9, strAttr(29)))))
                baos.write(endElem(21))

                baos.write(startElem(22, listOf(Triple(0, 9, strAttr(30)))))
                baos.write(endElem(22))

                baos.write(startElem(15, listOf(Triple(0, 9, strAttr(31)))))
                baos.write(endElem(15))

                baos.write(
                    startElem(
                        24,
                        listOf(
                            Triple(0, 10, strAttr(28)),
                            Triple(0, 11, boolAttr(true)),
                            Triple(0, 12, boolAttr(false)),
                            Triple(0, 13, boolAttr(false))
                        )
                    )
                )

                baos.write(
                    startElem(
                        25,
                        listOf(
                            Triple(0, 9, strAttr(35)),
                            Triple(0, 14, strAttr(34)),
                            Triple(0, 15, strAttr(31)),
                            Triple(0, 16, strAttr(32)),
                            Triple(0, 17, strAttr(33)),
                            Triple(0, 18, boolAttr(false))
                        )
                    )
                )
                baos.write(endElem(25))
                baos.write(endElem(24))
                baos.write(endElem(19))
                baos.write(endNs(0, 1))
            }

            val apkFile = File(tempDir, "meta_orig.apk")
            writeSimpleApk(apkFile, axml, mapOf("classes.dex" to "DEX".toByteArray()))

            val report = PackageAnalyzer(context).analyzeApk(apkFile, apkFile.absolutePath)
            assertEquals("com.meta.orig", report.packageName)
            assertEquals("3.4.5", report.versionName)
            assertEquals(345L, report.versionCode)
            assertEquals(26, report.minSdk)
            assertEquals(35, report.targetSdk)
            assertTrue(report.minSdkDeclared)
            assertEquals(35, report.compileSdkVersion)
            assertTrue(report.debuggable)
            assertFalse(report.allowBackup)
            assertEquals(false, report.usesCleartextTraffic)
            assertEquals("auto", report.installLocation)
            assertTrue(report.usesFeatures.contains("android.hardware.nfc"))
            assertTrue(report.permissions.contains("android.permission.POST_NOTIFICATIONS"))

            val xmlEngine = BinaryXmlEngine()
            val rewritten = xmlEngine.rewriteManifest(
                axml,
                BinaryXmlEngine.RewriteConfig(
                    oldPackageName = "com.meta.orig",
                    newPackageName = "com.meta.clone2",
                    rewriteAuthorities = true,
                    stripSharedUserId = true,
                    expandRelativeClasses = true
                )
            )
            val decodedNew = xmlEngine.decodeToXml(rewritten)
            assertTrue(decodedNew.contains("com.meta.clone2.permission.INTERNAL"))
            assertTrue(decodedNew.contains("com.meta.clone2.permission.READ_VAULT"))
            assertTrue(decodedNew.contains("com.meta.clone2.permission.WRITE_VAULT"))
            assertFalse(decodedNew.contains("com.meta.orig.permission."))

            val opts = BouncyCertificateGenerator.KeyOptions(alias = "meta_key", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)
            val cloneEngine = CloneWizardEngine()
            val cfg = CloneConfig(
                originalPackageId = "com.meta.orig",
                newPackageId = "com.meta.clone2",
                originalLabel = "Meta Scanner",
                newLabel = "Meta Clone 2",
                originalVersionCode = 345,
                newVersionCode = 346,
                originalVersionName = "3.4.5",
                newVersionName = "3.4.5-c2",
                badgeColorHex = null,
                rewriteAuthorities = true,
                signingKeyAlias = "meta_key"
            )
            val firstOut = cloneEngine.cloneApk(apkFile, cfg, pair.private, cert, tempDir)
            val secondOut = cloneEngine.cloneApk(apkFile, cfg, pair.private, cert, tempDir)
            assertTrue(firstOut.outputApk.exists())
            assertTrue(secondOut.outputApk.exists())
            assertTrue(firstOut.outputApk.name != secondOut.outputApk.name)
            assertTrue(ApkSignerService().verify(secondOut.outputApk).isVerified)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cloneWizardCustomSigningConfigurationTest() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "clone_custom_sig_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val strings = mutableListOf(
                "http://schemas.android.com/apk/res/android", // 0
                "android", // 1
                "package", // 2
                "versionCode", // 3
                "versionName", // 4
                "minSdkVersion", // 5
                "targetSdkVersion", // 6
                "label", // 7
                "manifest", // 8
                "uses-sdk", // 9
                "application", // 10
                "com.orig.signer", // 11
                "2.0.0", // 12
                "Original Signer App" // 13
            )
            val axml = assembleAxml(strings) { baos ->
                baos.write(startNs(0, 1))
                baos.write(
                    startElem(
                        8,
                        listOf(
                            Triple(-1, 2, strAttr(11)),
                            Triple(0, 3, intAttr(20)),
                            Triple(0, 4, strAttr(12))
                        )
                    )
                )
                baos.write(
                    startElem(
                        9,
                        listOf(
                            Triple(0, 5, intAttr(26)),
                            Triple(0, 6, intAttr(35))
                        )
                    )
                )
                baos.write(endElem(9))
                baos.write(startElem(10, listOf(Triple(0, 7, strAttr(13)))))
                baos.write(endElem(10))
                baos.write(endElem(8))
                baos.write(endNs(0, 1))
            }

            val unsignedSource = File(tempDir, "unsigned_src.apk")
            val signedSource = File(tempDir, "signed_src.apk")
            val soBytes = ByteArray(256) { 7 }
            val soCrc = CRC32().apply { update(soBytes) }.value
            FileOutputStream(unsignedSource).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                    zos.write(axml)
                    zos.closeEntry()

                    zos.putNextEntry(ZipEntry("classes.dex"))
                    zos.write("DEX_PAYLOAD".toByteArray())
                    zos.closeEntry()

                    zos.putNextEntry(
                        ZipEntry("lib/arm64-v8a/libnative.so").apply {
                            method = ZipEntry.STORED
                            size = soBytes.size.toLong()
                            compressedSize = soBytes.size.toLong()
                            crc = soCrc
                        }
                    )
                    zos.write(soBytes)
                    zos.closeEntry()
                }
            }

            val origOpts = BouncyCertificateGenerator.KeyOptions(alias = "orig_rsa", isEc = false, keySize = 2048)
            val origPair = BouncyCertificateGenerator.generateKeyPair(origOpts)
            val origCert = BouncyCertificateGenerator.generateSelfSignedCertificate(origPair, origOpts)
            val signerService = ApkSignerService()
            val origSig = signerService.sign(
                ApkSignerService.SignParams(
                    inputApk = unsignedSource,
                    outputApk = signedSource,
                    privateKey = origPair.private,
                    certificate = origCert,
                    keyAlias = "orig_rsa",
                    minSdk = 26,
                    enableV1 = true,
                    enableV2 = true,
                    enableV3 = false
                )
            )
            assertTrue(origSig.isVerified)

            val cloneOpts = BouncyCertificateGenerator.KeyOptions(
                alias = "clone_ec_p256",
                isEc = true,
                keySize = 256,
                commonName = "Clone EC Signer"
            )
            val clonePair = BouncyCertificateGenerator.generateKeyPair(cloneOpts)
            val cloneCert = BouncyCertificateGenerator.generateSelfSignedCertificate(clonePair, cloneOpts)

            val cloneEngine = CloneWizardEngine()

            var rejectedEmptySchemes = false
            try {
                cloneEngine.cloneApk(
                    sourceApk = signedSource,
                    config = CloneConfig(
                        originalPackageId = "com.orig.signer",
                        newPackageId = "com.orig.signer.invalid",
                        originalLabel = "Original Signer App",
                        newLabel = "Clone App",
                        originalVersionCode = 20L,
                        newVersionCode = 21L,
                        originalVersionName = "2.0.0",
                        newVersionName = "2.0.1",
                        signingKeyAlias = "clone_ec_p256",
                        enableV1Signing = false,
                        enableV2Signing = false,
                        enableV3Signing = false
                    ),
                    privateKey = clonePair.private,
                    certificate = cloneCert,
                    outputDir = tempDir
                )
            } catch (e: IllegalArgumentException) {
                rejectedEmptySchemes = true
            }
            assertTrue(rejectedEmptySchemes)

            val v23OutDir = File(tempDir, "out_v23").apply { mkdirs() }
            val cloneRes = cloneEngine.cloneApk(
                sourceApk = signedSource,
                config = CloneConfig(
                    originalPackageId = "com.orig.signer",
                    newPackageId = "com.orig.signer.clone1",
                    originalLabel = "Original Signer App",
                    newLabel = "Clone One",
                    originalVersionCode = 20L,
                    newVersionCode = 21L,
                    originalVersionName = "2.0.0",
                    newVersionName = "2.0.1",
                    signingKeyAlias = "clone_ec_p256",
                    enableV1Signing = false,
                    enableV2Signing = true,
                    enableV3Signing = true,
                    enable16KbAlignment = false
                ),
                privateKey = clonePair.private,
                certificate = cloneCert,
                outputDir = v23OutDir
            )

            assertTrue(cloneRes.outputApk.exists())
            assertFalse(cloneRes.v1Verified)
            assertTrue(cloneRes.v2Verified)
            assertTrue(cloneRes.v3Verified)
            assertTrue(origSig.certSha256Fingerprint != cloneRes.signerFingerprint)
            ZipCompat.openZip(cloneRes.outputApk).use { z ->
                val hasSf = z.entries.toList().any { it.name.startsWith("META-INF/") && it.name.endsWith(".SF") }
                assertFalse(hasSf)
            }

            val analyzedClone = PackageAnalyzer(context).analyzeApk(cloneRes.outputApk, cloneRes.outputApk.absolutePath)
            assertEquals("com.orig.signer.clone1", analyzedClone.packageName)
            assertEquals(26, analyzedClone.minSdk)
            assertTrue(analyzedClone.certificates.isNotEmpty())
            assertEquals(cloneRes.signerFingerprint, analyzedClone.certificates.first().sha256Fingerprint)
            val verifiedClone = signerService.verify(cloneRes.outputApk, 26)
            assertFalse(verifiedClone.v1Verified)
            assertTrue(verifiedClone.v2Verified)
            assertTrue(verifiedClone.v3Verified)
            assertEquals(cloneRes.signerFingerprint, verifiedClone.certSha256Fingerprint)
            assertTrue(ZipAlignEngine().auditAlignment(cloneRes.outputApk).is4ByteAligned)

            val aligned16kOutDir = File(tempDir, "out_16k").apply { mkdirs() }
            val alignedCloneRes = cloneEngine.cloneApk(
                sourceApk = signedSource,
                config = CloneConfig(
                    originalPackageId = "com.orig.signer",
                    newPackageId = "com.orig.signer.clone2",
                    originalLabel = "Original Signer App",
                    newLabel = "Clone Two",
                    originalVersionCode = 20L,
                    newVersionCode = 22L,
                    originalVersionName = "2.0.0",
                    newVersionName = "2.0.2",
                    signingKeyAlias = "clone_ec_p256",
                    enableV1Signing = true,
                    enableV2Signing = true,
                    enableV3Signing = false,
                    enable16KbAlignment = true
                ),
                privateKey = clonePair.private,
                certificate = cloneCert,
                outputDir = aligned16kOutDir
            )
            assertTrue(alignedCloneRes.v2Verified)
            assertFalse(alignedCloneRes.v3Verified)
            ZipCompat.openZip(alignedCloneRes.outputApk).use { z ->
                val hasSf = z.entries.toList().any { it.name.startsWith("META-INF/") && it.name.endsWith(".SF") }
                assertTrue(hasSf)
            }
            assertTrue(ZipAlignEngine().auditAlignment(alignedCloneRes.outputApk).is16KbPageAligned)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun apkForgeDatabaseMigration1To2AndSchemaTest() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_${System.nanoTime()}.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        try {
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { sqlDb ->
                sqlDb.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `build_jobs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `jobType` TEXT NOT NULL,
                        `inputName` TEXT NOT NULL,
                        `outputName` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `startTime` INTEGER NOT NULL,
                        `finishTime` INTEGER NOT NULL,
                        `logText` TEXT NOT NULL,
                        `errorMessage` TEXT
                    )
                    """.trimIndent()
                )
                sqlDb.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `output_files` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `filePath` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `appLabel` TEXT NOT NULL,
                        `versionName` TEXT NOT NULL,
                        `versionCode` INTEGER NOT NULL,
                        `fileSizeBytes` INTEGER NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `signedScheme` TEXT NOT NULL,
                        `keyAlias` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                sqlDb.execSQL(
                    """
                    INSERT INTO `output_files` (
                        fileName, filePath, packageName, appLabel, versionName,
                        versionCode, fileSizeBytes, sha256, signedScheme, keyAlias, createdAt
                    ) VALUES (
                        'v1_clone.apk', '/tmp/v1_clone.apk', 'com.demo.v1', 'Demo V1', '1.0',
                        1, 1024, 'deadbeef', 'v2+v3', 'apkforge_debug', 1700000000
                    )
                    """.trimIndent()
                )
                sqlDb.version = 1
            }

            val migratedDb = androidx.room.Room.databaseBuilder(
                context,
                com.example.apkforge.data.db.ApkForgeDatabase::class.java,
                dbName
            )
                .addMigrations(
                    com.example.apkforge.data.db.ApkForgeDatabase.MIGRATION_1_2,
                    com.example.apkforge.data.db.ApkForgeDatabase.MIGRATION_2_3,
                    com.example.apkforge.data.db.ApkForgeDatabase.MIGRATION_3_4,
                    com.example.apkforge.data.db.ApkForgeDatabase.MIGRATION_4_5,
                    com.example.apkforge.data.db.ApkForgeDatabase.MIGRATION_5_6
                )
                .allowMainThreadQueries()
                .build()
            try {
                val outputs = migratedDb.outputFileDao().getAllOutputs().first()
                assertEquals(1, outputs.size)
                assertEquals("com.demo.v1", outputs.first().packageName)
                assertEquals("", outputs.first().sourcePackage)

                migratedDb.outputFileDao().insertOutput(
                    com.example.apkforge.data.db.OutputFileEntity(
                        fileName = "v2_clone.apk",
                        filePath = "/tmp/v2_clone.apk",
                        packageName = "com.demo.v2",
                        appLabel = "Demo V2",
                        versionName = "2.0",
                        versionCode = 2L,
                        fileSizeBytes = 2048L,
                        sha256 = "cafebabe",
                        signedScheme = "v2+v3",
                        keyAlias = "apkforge_debug",
                        createdAt = 1700000005L,
                        sourcePackage = "com.demo.orig"
                    )
                )
                val updatedOutputs = migratedDb.outputFileDao().getAllOutputs().first()
                assertEquals(2, updatedOutputs.size)
                assertEquals("com.demo.orig", updatedOutputs.first { it.fileName == "v2_clone.apk" }.sourcePackage)

                migratedDb.installedAppCacheDao().upsert(
                    com.example.apkforge.data.db.InstalledAppCacheEntity(
                        packageName = "com.demo.cached",
                        versionCode = 12L,
                        lastUpdateTime = 9999L,
                        payloadJson = "{}",
                        cachedAt = 1700002000L
                    )
                )
                val cachedRow = migratedDb.installedAppCacheDao().findFresh("com.demo.cached", 12L, 9999L)
                assertNotNull(cachedRow)
                assertEquals(12L, cachedRow?.versionCode)
            } finally {
                migratedDb.close()
            }
        } finally {
            dbFile.delete()
            File("${dbFile.absolutePath}-wal").delete()
            File("${dbFile.absolutePath}-shm").delete()
        }
    }

    @Test
    fun keyManagerEncryptedVaultProtectsSecretsTest() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km1 = KeyManager(context)
        km1.keystoreDir.listFiles()?.forEach { it.delete() }

        val defCred = km1.ensureDefaultKey()
        val pkgCred = km1.ensureKeyForPackage("com.vault.sample")

        val vaultFile = File(km1.keystoreDir, "vault.enc")
        assertTrue("Expected encrypted vault file to exist", vaultFile.exists())
        val vaultRaw = vaultFile.readText()
        assertFalse("Vault must not contain hardcoded legacy passphrase", vaultRaw.contains("apkforge"))
        assertFalse("Vault ciphertext must not leak keystore filenames in plaintext", vaultRaw.contains(pkgCred.fileName))

        val km2 = KeyManager(context)
        val reloadedDef = km2.ensureDefaultKey()
        val reloadedPkg = km2.ensureKeyForPackage("com.vault.sample")
        assertEquals(defCred.sha256Fingerprint, reloadedDef.sha256Fingerprint)
        assertEquals(pkgCred.sha256Fingerprint, reloadedPkg.sha256Fingerprint)
    }

    @Test
    fun userPreferencesRepositoryPersistenceTest() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.example.apkforge.data.prefs.UserPreferencesRepository(context)
        repo.setThemeMode(com.example.apkforge.data.prefs.ThemeMode.LIGHT)
        repo.setDynamicColor(false)
        repo.setAppLanguage(com.example.apkforge.data.prefs.AppLanguage.AR)

        val snap = repo.getSnapshot()
        assertEquals(com.example.apkforge.data.prefs.ThemeMode.LIGHT, snap.themeMode)
        assertFalse(snap.dynamicColor)
        assertEquals(com.example.apkforge.data.prefs.AppLanguage.AR, snap.appLanguage)
    }

    // ── Test Fixture Builders ──────────────────────────────────────────────────────────────────

    private fun writeSimpleApk(file: File, axml: ByteArray, extraEntries: Map<String, ByteArray>) {
        FileOutputStream(file).use { fos ->
            ZipOutputStream(fos).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zos.write(axml)
                zos.closeEntry()
                extraEntries.forEach { (name, bytes) ->
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }
    }

    private fun buildSplitManifest(pkg: String, versionCode: Int, splitName: String): ByteArray {
        val pool = mutableListOf(
            "http://schemas.android.com/apk/res/android",
            "android",
            "package",
            "versionCode",
            "split",
            "manifest",
            pkg,
            splitName
        )
        return assembleAxml(pool) { baos ->
            baos.write(startNs(0, 1))
            baos.write(
                startElem(
                    nameIdx = 5,
                    attrs = listOf(
                        Triple(-1, 2, strAttr(6)),
                        Triple(0, 3, intAttr(versionCode)),
                        Triple(-1, 4, strAttr(7))
                    )
                )
            )
            baos.write(endElem(5))
            baos.write(endNs(0, 1))
        }
    }

    private fun buildRichBinaryXml(
        packageName: String,
        appLabel: String,
        versionCode: Int,
        versionName: String,
        sharedUserId: String?,
        isSplitRequired: Boolean
    ): ByteArray {
        val strings = mutableListOf(
            "http://schemas.android.com/apk/res/android",
            "android",
            "package",
            "versionCode",
            "versionName",
            "sharedUserId",
            "isSplitRequired",
            "split",
            "name",
            "label",
            "authorities",
            "exported",
            "value",
            "manifest",
            "uses-permission",
            "application",
            "activity",
            "provider",
            "meta-data",
            packageName,
            versionName,
            appLabel,
            "android.permission.CAMERA",
            "$packageName.permission.CUSTOM",
            ".MainActivity",
            "$packageName.fileprovider;workmanager",
            ".InitProvider",
            "com.android.vending.splits.required"
        )
        val sharedIdx = if (sharedUserId != null) {
            strings.add(sharedUserId)
            strings.lastIndex
        } else -1

        return assembleAxml(strings) { baos ->
            baos.write(startNs(0, 1))

            val manifestAttrs = mutableListOf(
                Triple(-1, 2, strAttr(19)),
                Triple(0, 3, intAttr(versionCode)),
                Triple(0, 4, strAttr(20))
            )
            if (sharedIdx >= 0) {
                manifestAttrs.add(Triple(0, 5, strAttr(sharedIdx)))
            }
            if (isSplitRequired) {
                manifestAttrs.add(Triple(0, 6, boolAttr(true)))
            }
            baos.write(startElem(13, manifestAttrs))

            baos.write(startElem(14, listOf(Triple(0, 8, strAttr(22)))))
            baos.write(endElem(14))

            baos.write(startElem(14, listOf(Triple(0, 8, strAttr(23)))))
            baos.write(endElem(14))

            baos.write(startElem(15, listOf(Triple(0, 9, strAttr(21)))))

            baos.write(startElem(16, listOf(Triple(0, 8, strAttr(24)))))
            baos.write(endElem(16))

            baos.write(
                startElem(
                    17,
                    listOf(
                        Triple(0, 8, strAttr(26)),
                        Triple(0, 10, strAttr(25)),
                        Triple(0, 11, boolAttr(false))
                    )
                )
            )
            baos.write(endElem(17))

            if (isSplitRequired) {
                baos.write(
                    startElem(
                        18,
                        listOf(
                            Triple(0, 8, strAttr(27)),
                            Triple(0, 12, boolAttr(true))
                        )
                    )
                )
                baos.write(endElem(18))
            }

            baos.write(endElem(15))
            baos.write(endElem(13))
            baos.write(endNs(0, 1))
        }
    }

    private fun assembleAxml(strings: List<String>, writeTree: (ByteArrayOutputStream) -> Unit): ByteArray {
        val dataBaos = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = dataBaos.size()
            val utf8 = strings[i].toByteArray(Charsets.UTF_8)
            dataBaos.write(strings[i].length)
            dataBaos.write(utf8.size)
            dataBaos.write(utf8)
            dataBaos.write(0)
        }
        while (dataBaos.size() % 4 != 0) dataBaos.write(0)

        val strData = dataBaos.toByteArray()
        val stringsStart = 28 + strings.size * 4
        val poolSize = stringsStart + strData.size
        val poolBuf = ByteBuffer.allocate(poolSize).order(ByteOrder.LITTLE_ENDIAN)
        poolBuf.putShort(BinaryXmlEngine.RES_STRING_POOL_TYPE.toShort())
        poolBuf.putShort(28.toShort())
        poolBuf.putInt(poolSize)
        poolBuf.putInt(strings.size)
        poolBuf.putInt(0)
        poolBuf.putInt(BinaryXmlEngine.UTF8_FLAG)
        poolBuf.putInt(stringsStart)
        poolBuf.putInt(0)
        offsets.forEach { poolBuf.putInt(it) }
        poolBuf.put(strData)

        val treeBaos = ByteArrayOutputStream()
        writeTree(treeBaos)
        val treeBytes = treeBaos.toByteArray()

        val totalSize = 8 + poolSize + treeBytes.size
        val rootBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        rootBuf.putShort(BinaryXmlEngine.RES_XML_TYPE.toShort())
        rootBuf.putShort(8.toShort())
        rootBuf.putInt(totalSize)

        return ByteArrayOutputStream(totalSize).apply {
            write(rootBuf.array())
            write(poolBuf.array())
            write(treeBytes)
        }.toByteArray()
    }

    private fun startNs(uriIdx: Int, prefixIdx: Int): ByteArray =
        ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(BinaryXmlEngine.RES_XML_START_NAMESPACE_TYPE.toShort())
            putShort(16.toShort())
            putInt(24)
            putInt(1)
            putInt(-1)
            putInt(prefixIdx)
            putInt(uriIdx)
        }.array()

    private fun endNs(uriIdx: Int, prefixIdx: Int): ByteArray =
        ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(BinaryXmlEngine.RES_XML_END_NAMESPACE_TYPE.toShort())
            putShort(16.toShort())
            putInt(24)
            putInt(1)
            putInt(-1)
            putInt(prefixIdx)
            putInt(uriIdx)
        }.array()

    private fun strAttr(strIdx: Int) = Triple(strIdx, (BinaryXmlEngine.TYPE_STRING shl 24) or 8, strIdx)
    private fun intAttr(value: Int) = Triple(-1, (BinaryXmlEngine.TYPE_INT_DEC shl 24) or 8, value)
    private fun boolAttr(value: Boolean) = Triple(-1, (BinaryXmlEngine.TYPE_INT_BOOLEAN shl 24) or 8, if (value) -1 else 0)

    private fun startElem(
        nameIdx: Int,
        attrs: List<Triple<Int, Int, Triple<Int, Int, Int>>>
    ): ByteArray {
        val size = 16 + 20 + attrs.size * 20
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(BinaryXmlEngine.RES_XML_START_ELEMENT_TYPE.toShort())
            putShort(16.toShort())
            putInt(size)
            putInt(1)
            putInt(-1)
            putInt(-1)
            putInt(nameIdx)
            putShort(20.toShort())
            putShort(20.toShort())
            putShort(attrs.size.toShort())
            putShort(0)
            putShort(0)
            putShort(0)
            attrs.forEach { (nsIdx, attrNameIdx, valueTuple) ->
                putInt(nsIdx)
                putInt(attrNameIdx)
                putInt(valueTuple.first)
                putInt(valueTuple.second)
                putInt(valueTuple.third)
            }
        }.array()
    }

    private fun endElem(nameIdx: Int): ByteArray =
        ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(BinaryXmlEngine.RES_XML_END_ELEMENT_TYPE.toShort())
            putShort(16.toShort())
            putInt(24)
            putInt(1)
            putInt(-1)
            putInt(-1)
            putInt(nameIdx)
        }.array()

    private fun buildMinimalArsc(pkgId: Int, typeId: Int, resolvedLabel: String): ByteArray {
        val utf8 = resolvedLabel.toByteArray(Charsets.UTF_8)
        val strBaos = ByteArrayOutputStream().apply {
            write(resolvedLabel.length)
            write(utf8.size)
            write(utf8)
            write(0)
            while (size() % 4 != 0) write(0)
        }
        val strData = strBaos.toByteArray()
        val stringsStart = 28 + 4
        val poolSize = stringsStart + strData.size
        val poolBuf = ByteBuffer.allocate(poolSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001)
            putShort(28)
            putInt(poolSize)
            putInt(1)
            putInt(0)
            putInt(BinaryXmlEngine.UTF8_FLAG)
            putInt(stringsStart)
            putInt(0)
            putInt(0)
            put(strData)
        }.array()

        val typeHeaderSize = 84
        val entriesStart = typeHeaderSize + 4
        val typeSize = entriesStart + 16
        val typeBuf = ByteBuffer.allocate(typeSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0201)
            putShort(typeHeaderSize.toShort())
            putInt(typeSize)
            put(typeId.toByte())
            put(0)
            putShort(0)
            putInt(1)
            putInt(entriesStart)
            putInt(64)
            for (i in 0 until 60) put(0)
            putInt(0)
            putShort(8)
            putShort(0)
            putInt(0)
            putShort(8)
            put(0)
            put(0x03)
            putInt(0)
        }.array()

        val pkgHeaderSize = 288
        val pkgSize = pkgHeaderSize + typeSize
        val pkgBuf = ByteBuffer.allocate(pkgSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0200)
            putShort(pkgHeaderSize.toShort())
            putInt(pkgSize)
            putInt(pkgId)
            for (i in 0 until 276) put(0)
            put(typeBuf)
        }.array()

        val totalSize = 12 + poolSize + pkgSize
        val tableHeader = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0002)
            putShort(12)
            putInt(totalSize)
            putInt(1)
        }.array()

        return ByteArrayOutputStream(totalSize).apply {
            write(tableHeader)
            write(poolBuf)
            write(pkgBuf)
        }.toByteArray()
    }
}
