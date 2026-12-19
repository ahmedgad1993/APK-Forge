package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.engine.BinaryXmlEngine
import com.example.apkforge.engine.BouncyCertificateGenerator
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.engine.ZipAlignEngine
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.SplitMergeConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Reproduce-first audit tests documenting verified P0/P1 defects against real aapt2-built fixtures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditDefectReproductionTest {

    private fun loadFixture(name: String, destDir: File): File {
        val out = File(destDir, name)
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "Missing fixture fixtures/$name"
        }
        stream.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    @Test
    fun verifyP0_2_splitMergerAndChainedBundleClone() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "verify_p0_2_${System.nanoTime()}").apply { mkdirs() }
        try {
            val bundle = loadFixture("sample_bundle.apks", tempDir)
            val merger = SplitMergerEngine()
            val workDir = File(tempDir, "work")
            val splitInfo = merger.extractAndValidateSplitSet(bundle, workDir, ArchiveType.APKS)

            assertTrue("Base APK must be base-master.apk, not base-arm64_v8a.apk", splitInfo.baseApk.name.contains("master"))
            assertTrue(splitInfo.hasTocPb)
            assertTrue(splitInfo.signerFingerprints.size == 1)

            val opts = BouncyCertificateGenerator.KeyOptions(alias = "repro", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)

            val splitConfig = SplitMergeConfig(
                sourceArchiveType = ArchiveType.APKS,
                selectedSplits = (splitInfo.configSplits + splitInfo.featureSplits).map { it.name }.toSet(),
                targetAbis = setOf("arm64-v8a"),
                removeSplitMetadata = true,
                outputName = "verified_merged",
                signingKeyAlias = "repro"
            )
            val merged = merger.mergeUniversalApk(
                splitInfo = splitInfo,
                config = splitConfig,
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            ZipCompat.openZip(merged.outputApk).use { z ->
                // Preserves non-signature META-INF/services/*
                assertTrue(z.getEntry("META-INF/services/com.demo.notes.Plugin") != null)
                // Consolidates both base & feature DEX without collision
                assertTrue(z.getEntry("classes.dex") != null)
                assertTrue(z.getEntry("classes2.dex") != null)
                // Keeps requested arm64-v8a native library
                assertTrue(z.getEntry("lib/arm64-v8a/libdemo.so") != null)

                val manifestBytes = z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes()
                val arscBytes = z.getInputStream(z.getEntry("resources.arsc")).readBytes()
                val decoded = BinaryXmlEngine().decodeToXml(manifestBytes, arscBytes)
                assertTrue("Expected ExtraFeatureActivity in merged manifest: $decoded", decoded.contains("ExtraFeatureActivity"))
                assertTrue("Expected MainActivity in merged manifest: $decoded", decoded.contains("MainActivity"))
                assertFalse("Expected vending derived metadata stripped: $decoded", decoded.contains("com.android.vending.derived.apk.id"))
                assertTrue("Expected feature ARSC string resolved: $decoded", decoded.contains("Extra Feature"))
            }

            // Chained Merge -> Clone test on sample_bundle.apks
            val chainedClone = CloneWizardEngine().cloneSplitSet(
                splitInfo = splitInfo,
                splitConfig = splitConfig,
                cloneConfig = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.bundled",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes Bundled Clone",
                    originalVersionCode = 42L,
                    newVersionCode = 43L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0-clone",
                    signingKeyAlias = "repro"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            ZipCompat.openZip(chainedClone.outputApk).use { z ->
                assertTrue(z.getEntry("META-INF/services/com.demo.notes.Plugin") != null)
                assertTrue(z.getEntry("classes.dex") != null)
                assertTrue(z.getEntry("classes2.dex") != null)
                val decoded = BinaryXmlEngine().decodeToXml(
                    z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes(),
                    z.getInputStream(z.getEntry("resources.arsc")).readBytes()
                )
                assertTrue(decoded.contains("com.demo.notes.bundled"))
                assertTrue(decoded.contains("ExtraFeatureActivity"))
                assertTrue(decoded.contains("MainActivity"))
            }

            // Mode A: filtered & uniformly signed split set
            val modeADir = File(tempDir, "mode_a").apply { mkdirs() }
            val prepared = merger.prepareSignedSplitSet(
                splitInfo = splitInfo,
                config = splitConfig,
                privateKey = pair.private,
                certificate = cert,
                outputDir = modeADir
            )
            assertTrue(prepared.baseApk.exists())
            assertTrue(prepared.splitApks.size >= 2)

            // Verify merged & chained clone outputs with external aapt2 / zipalign / apksigner
            val buildTools = File("/opt/android/sdk/build-tools/36.0.0")
            if (buildTools.exists()) {
                for (apkToCheck in listOf(merged.outputApk, chainedClone.outputApk)) {
                    val za = ProcessBuilder(File(buildTools, "zipalign").absolutePath, "-c", "-P", "16", "-v", "4", apkToCheck.absolutePath)
                        .redirectErrorStream(true).start()
                    val zaOut = za.inputStream.bufferedReader().readText()
                    assertTrue("zipalign failed for ${apkToCheck.name}: $zaOut", za.waitFor() == 0)

                    val sig = ProcessBuilder(File(buildTools, "apksigner").absolutePath, "verify", "--verbose", apkToCheck.absolutePath)
                        .redirectErrorStream(true).start()
                    val sigOut = sig.inputStream.bufferedReader().readText()
                    assertTrue("apksigner failed for ${apkToCheck.name}: $sigOut", sig.waitFor() == 0)

                    val aapt = ProcessBuilder(File(buildTools, "aapt2").absolutePath, "dump", "badging", apkToCheck.absolutePath)
                        .redirectErrorStream(true).start()
                    val aaptOut = aapt.inputStream.bufferedReader().readText()
                    assertTrue("aapt2 failed for ${apkToCheck.name}: $aaptOut", aapt.waitFor() == 0)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifyP0_4_cloneWizardFullIdentityTransform() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "verify_p0_4_${System.nanoTime()}").apply { mkdirs() }
        try {
            val source = loadFixture("sample_universal.apk", tempDir)
            val opts = BouncyCertificateGenerator.KeyOptions(alias = "repro_clone", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)

            val res = CloneWizardEngine().cloneApk(
                sourceApk = source,
                config = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes1",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes Clone",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    rewriteAuthorities = true,
                    signingKeyAlias = "repro_clone"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            ZipCompat.openZip(res.outputApk).use { z ->
                val manifestBytes = z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes()
                val arscBytes = z.getInputStream(z.getEntry("resources.arsc")).readBytes()
                val decoded = BinaryXmlEngine().decodeToXml(manifestBytes, arscBytes)

                // Non-package-prefix custom permission is remapped everywhere
                assertFalse("Old custom permission leaked: $decoded", decoded.contains("org.shared.permission.READ_VAULT"))
                assertTrue(decoded.contains("com.demo.notes1.cloned_perm_READ_VAULT"))
                // Relative class names across backupAgent / manageSpaceActivity / parentActivityName are expanded to original package
                assertTrue(decoded.contains("com.demo.notes.NotesBackupAgent"))
                assertTrue(decoded.contains("com.demo.notes.ManageSpaceActivity"))
                assertTrue(decoded.contains("com.demo.notes.RootActivity"))
                // Split/derived metadata stripped
                assertFalse(decoded.contains("com.android.vending.derived.apk.id"))
                // Process & taskAffinity scoped (taskAffinity was com.demo.notes.main; :app stays relative)
                assertTrue(decoded.contains("com.demo.notes1.main"))
                assertTrue(decoded.contains(":app"))
                // Label updated on application and parsed label reflects Notes Clone
                val parsed = BinaryXmlEngine().parse(manifestBytes.inputStream(), arscBytes)
                assertTrue(parsed.appLabel == "Notes Clone")
                assertTrue(parsed.packageName == "com.demo.notes1")
                // ARSC package updated
                val arscText = String(arscBytes, Charsets.UTF_16LE)
                assertTrue(arscText.contains("com.demo.notes1"))
                // res/xml/file_paths.xml compiled package refs rewritten
                val filePathsBytes = z.getInputStream(z.getEntry("res/xml/file_paths.xml")).readBytes()
                val decodedFilePaths = BinaryXmlEngine().decodeToXml(filePathsBytes, arscBytes)
                assertTrue(decodedFilePaths.contains("com.demo.notes1/exports/"))
                assertFalse(decodedFilePaths.contains("com.demo.notes/exports/"))
            }

            // Verify cloned APK externally with unzip -t, zipalign -P 16, apksigner verify, aapt2 dump badging
            val buildTools = File("/opt/android/sdk/build-tools/36.0.0")
            if (buildTools.exists()) {
                val aapt2Proc = ProcessBuilder(
                    File(buildTools, "aapt2").absolutePath,
                    "dump", "badging", res.outputApk.absolutePath
                ).redirectErrorStream(true).start()
                val badgingOut = aapt2Proc.inputStream.bufferedReader().readText()
                assertTrue("aapt2 dump badging failed: $badgingOut", aapt2Proc.waitFor() == 0)
                assertTrue(badgingOut.contains("package: name='com.demo.notes1'"))
                assertTrue(badgingOut.contains("application-label:'Notes Clone'"))

                val zipalignProc = ProcessBuilder(
                    File(buildTools, "zipalign").absolutePath,
                    "-c", "-P", "16", "-v", "4", res.outputApk.absolutePath
                ).redirectErrorStream(true).start()
                val zaOut = zipalignProc.inputStream.bufferedReader().readText()
                assertTrue("zipalign -c -P 16 failed: $zaOut", zipalignProc.waitFor() == 0)

                val apksignerProc = ProcessBuilder(
                    File(buildTools, "apksigner").absolutePath,
                    "verify", "--verbose", res.outputApk.absolutePath
                ).redirectErrorStream(true).start()
                val signOut = apksignerProc.inputStream.bufferedReader().readText()
                assertTrue("apksigner verify failed: $signOut", apksignerProc.waitFor() == 0)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifyP1_11_zipAlignDetectsElf4KbPtLoadAlignment() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "repro_elf_${System.nanoTime()}").apply { mkdirs() }
        try {
            val elf4kApk = loadFixture("sample_elf4k.apk", tempDir)
            val alignedOut = File(tempDir, "aligned_out.apk")
            ZipAlignEngine().alignApk(elf4kApk, alignedOut, enable16KbSoAlignment = true)

            val audit = ZipAlignEngine().auditAlignment(alignedOut)
            assertTrue(audit.zip16KbAligned)
            assertFalse(audit.elf16KbAligned)
            assertFalse(audit.is16KbPageAligned)
            assertTrue(audit.elfNonAlignedLibs.contains("lib/arm64-v8a/libdemo.so"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifyM4_launcherIconResolutionVectorBadgeAndArscRecolor() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "verify_m4_icon_${System.nanoTime()}").apply { mkdirs() }
        try {
            val source = loadFixture("sample_universal.apk", tempDir)
            val opts = BouncyCertificateGenerator.KeyOptions(alias = "m4_icon", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)
            val engine = CloneWizardEngine(com.example.apkforge.engine.AndroidIconRasterizer())

            val origFgBytes: ByteArray
            val origRasterBytes: ByteArray
            ZipCompat.openZip(source).use { z ->
                val fgEntry = z.entries.toList().first { it.name.endsWith("ic_fg.xml") }
                val pngEntry = z.entries.toList().first { it.name.endsWith("ic_launcher.png") }
                origFgBytes = z.getInputStream(fgEntry).readBytes()
                origRasterBytes = z.getInputStream(pngEntry).readBytes()
            }

            // 1. SAFE_ZONE_BADGE mode transforms vector foreground + multi-density raster PNGs
            val badgeRes = engine.cloneApk(
                sourceApk = source,
                config = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.badge",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes Badge",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    badgeColorHex = "#F59E0B",
                    iconLookMode = com.example.apkforge.model.IconLookMode.SAFE_ZONE_BADGE,
                    signingKeyAlias = "m4_icon"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )
            assertTrue("Expected raster + vector icons to be badged", badgeRes.badgedIconCount >= 3)

            ZipCompat.openZip(badgeRes.outputApk).use { z ->
                val fgEntry = z.entries.toList().first { it.name.endsWith("ic_fg.xml") }
                val pngEntry = z.entries.toList().first { it.name.endsWith("ic_launcher.png") }
                val badgedFgBytes = z.getInputStream(fgEntry).readBytes()
                val badgedPngBytes = z.getInputStream(pngEntry).readBytes()

                assertFalse("Expected raster icon PNG to change", badgedPngBytes.contentEquals(origRasterBytes))
                assertFalse("Expected adaptive vector foreground XML to change", badgedFgBytes.contentEquals(origFgBytes))

                val decodedFg = BinaryXmlEngine().decodeToXml(badgedFgBytes)
                assertTrue("Expected safe-zone badge halo color in vector: $decodedFg", decodedFg.contains("080c1e", ignoreCase = true))
                assertTrue("Expected badge accent color in vector: $decodedFg", decodedFg.contains("f59e0b", ignoreCase = true))
            }

            // 2. TINT_RECOLOR mode recolors @color/ic_bg in ARSC + vector + raster PNGs
            val tintRes = engine.cloneApk(
                sourceApk = source,
                config = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.tint",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes Tint",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    badgeColorHex = "#EC4899",
                    iconLookMode = com.example.apkforge.model.IconLookMode.TINT_RECOLOR,
                    signingKeyAlias = "m4_icon"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )
            assertTrue("Expected ARSC color + vector + raster icons recolored", tintRes.badgedIconCount >= 4)

            // Verify both icon-transformed APKs pass real Android aapt2 / zipalign / apksigner
            val buildTools = File("/opt/android/sdk/build-tools/36.0.0")
            if (buildTools.exists()) {
                for (apk in listOf(badgeRes.outputApk, tintRes.outputApk)) {
                    val za = ProcessBuilder(File(buildTools, "zipalign").absolutePath, "-c", "-P", "16", "-v", "4", apk.absolutePath)
                        .redirectErrorStream(true).start()
                    val zaOut = za.inputStream.bufferedReader().readText()
                    assertTrue("zipalign failed for ${apk.name}: $zaOut", za.waitFor() == 0)

                    val sig = ProcessBuilder(File(buildTools, "apksigner").absolutePath, "verify", "--verbose", apk.absolutePath)
                        .redirectErrorStream(true).start()
                    val sigOut = sig.inputStream.bufferedReader().readText()
                    assertTrue("apksigner failed for ${apk.name}: $sigOut", sig.waitFor() == 0)

                    val aapt = ProcessBuilder(File(buildTools, "aapt2").absolutePath, "dump", "badging", apk.absolutePath)
                        .redirectErrorStream(true).start()
                    val aaptOut = aapt.inputStream.bufferedReader().readText()
                    assertTrue("aapt2 failed for ${apk.name}: $aaptOut", aapt.waitFor() == 0)
                }
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifyM5_deepCompatibilityAnalyzerAndDeviceVerification() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "verify_m5_${System.nanoTime()}").apply { mkdirs() }
        try {
            val source = loadFixture("sample_universal.apk", tempDir)
            val analyzer = com.example.apkforge.engine.PackageAnalyzer(context)
            val report = analyzer.analyzeApk(source, source.absolutePath)

            assertTrue("Expected DEX hardcoded package refs to be detected", report.dexHardcodedPackageRefs >= 1)
            assertFalse("Fixture has no Play Integrity", report.hasPlayIntegrityOrLicensing)
            // Providers exist in sample_universal.apk and are auto-remapped -> LOW risk, no false HIGH alarm
            val providerRisks = report.cloneRisks.filter { it.title.contains("Provider", ignoreCase = true) }
            assertTrue(providerRisks.isNotEmpty())
            assertTrue(providerRisks.all { it.level == com.example.apkforge.model.RiskLevel.LOW })

            val opts = BouncyCertificateGenerator.KeyOptions(alias = "m5_dev", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)
            val cloneRes = CloneWizardEngine().cloneApk(
                sourceApk = source,
                config = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.m5",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes M5",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    signingKeyAlias = "m5_dev"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            val devVerify = analyzer.verifyOutputAgainstDevice(cloneRes.outputApk, "com.demo.notes.m5")
            assertTrue("Expected Robolectric PackageManager to parse cloned APK cleanly: ${devVerify.diagnostics}", devVerify.isClean)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifyM6_workManagerBuildWorkerWorkspaceAndInstallerFlow() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "verify_m6_${System.nanoTime()}").apply { mkdirs() }
        try {
            // 1. Arabic/Unicode SAF filename preservation & path-traversal stripping
            val arabicSafe = com.example.apkforge.engine.ArchiveDetector.sanitizeFileName("تطبيق_النسخة_١.apk")
            assertTrue("Arabic letters must be preserved: $arabicSafe", arabicSafe == "تطبيق_النسخة_١.apk")
            val traversalClean = com.example.apkforge.engine.ArchiveDetector.sanitizeFileName("../../etc/أداة:test?.apk")
            assertFalse(traversalClean.contains(".."))
            assertFalse(traversalClean.contains("/"))
            assertFalse(traversalClean.contains(":"))

            // 2. WorkspaceManager per-job sandbox, stale TTL pruning, and StatFs check
            val freshSandbox = com.example.apkforge.engine.WorkspaceManager.createJobSandbox(context, "m6_fresh")
            assertTrue(freshSandbox.exists())
            val staleSandbox = com.example.apkforge.engine.WorkspaceManager.createJobSandbox(context, "m6_stale")
            staleSandbox.setLastModified(System.currentTimeMillis() - 48L * 60L * 60L * 1000L)
            com.example.apkforge.engine.WorkspaceManager.pruneStaleWorkspaces(context)
            assertFalse("Expected stale sandbox older than 24h to be deleted", staleSandbox.exists())
            assertTrue("Expected fresh sandbox to remain", freshSandbox.exists())
            com.example.apkforge.engine.WorkspaceManager.cleanupSandbox(freshSandbox)
            assertFalse(freshSandbox.exists())

            val tooBig = com.example.apkforge.engine.WorkspaceManager.checkDiskSpace(context, Long.MAX_VALUE / 4)
            assertFalse("Expected absurdly large size to trigger low-space preflight failure", tooBig.hasEnoughSpace)

            // 3. Manifest-declared InstallSessionReceiver & status mapping
            var receivedDone = false
            var receivedSuccess = false
            var receivedMsg = ""
            val token = "test_token_m6"
            com.example.apkforge.engine.InstallSessionBus.registerListener(token) { done, ok, msg ->
                receivedDone = done
                receivedSuccess = ok
                receivedMsg = msg
            }
            val receiver = com.example.apkforge.engine.InstallSessionReceiver()
            receiver.onReceive(
                context,
                android.content.Intent(com.example.apkforge.engine.InstallSessionReceiver.ACTION_INSTALL_COMMIT).apply {
                    putExtra(com.example.apkforge.engine.InstallSessionReceiver.EXTRA_SESSION_TOKEN, token)
                    putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS, android.content.pm.PackageInstaller.STATUS_FAILURE_CONFLICT)
                    putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_CONFLICTING_PROVIDER")
                }
            )
            assertTrue(receivedDone)
            assertFalse(receivedSuccess)
            assertTrue("Expected provider conflict explanation: $receivedMsg", receivedMsg.contains("Content Provider", ignoreCase = true))

            // 4. ApkBuildWorker executes real clone & verification inside WorkManager worker
            val source = loadFixture("sample_universal.apk", tempDir)
            val km = com.example.apkforge.data.keystore.KeyManager(context)
            kotlinx.coroutines.runBlocking { km.ensureDefaultKey() }

            val req = com.example.apkforge.worker.BuildWorkRequest(
                jobType = "CLONE",
                sourcePath = source.absolutePath,
                appLabel = "Notes Sample",
                versionName = "4.2.0",
                versionCode = 42L,
                signingKeyAlias = "apkforge_debug",
                originalPackageId = "com.demo.notes",
                newPackageId = "com.demo.notes.worker",
                newLabel = "Notes Worker Clone",
                newVersionCode = 43L,
                newVersionName = "4.2.0-w"
            )
            val worker = androidx.work.testing.TestListenableWorkerBuilder<com.example.apkforge.worker.ApkBuildWorker>(context)
                .setInputData(
                    androidx.work.workDataOf(
                        com.example.apkforge.worker.ApkBuildWorker.KEY_REQUEST_JSON to
                            com.example.apkforge.worker.ApkBuildWorker.encodeRequest(req)
                    )
                )
                .build()

            val result = kotlinx.coroutines.runBlocking { worker.doWork() }
            assertTrue("Expected ApkBuildWorker.doWork() success, got $result", result is androidx.work.ListenableWorker.Result.Success)
            val outPath = result.outputData.getString(com.example.apkforge.worker.ApkBuildWorker.KEY_OUTPUT_PATH)
            assertTrue("Expected output APK path in Result", !outPath.isNullOrBlank() && File(outPath).exists())
            val postVerify = com.example.apkforge.engine.ApkPostBuildVerifier.verifyOutputApk(
                apkFile = File(outPath!!),
                expectedPackage = "com.demo.notes.worker",
                oldPackage = "com.demo.notes",
                expectAuthoritiesRemapped = true
            )
            assertTrue("Expected worker output APK to pass PostBuildVerifier: ${postVerify.diagnostics}", postVerify.isPassed)
            File(outPath).delete()
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
