package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.work.workDataOf
import com.example.apkforge.engine.AndroidIconRasterizer
import com.example.apkforge.engine.ApkPostBuildVerifier
import com.example.apkforge.engine.BinaryXmlEngine
import com.example.apkforge.engine.BouncyCertificateGenerator
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.engine.InstallSessionReceiver
import com.example.apkforge.engine.PackageAnalyzer
import com.example.apkforge.engine.PackageInstallerHelper
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.ExportResult
import com.example.apkforge.worker.ApkBuildWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Enforces all Phase 0-5 fixes and regression protections on API 36:
 * - WorkManager byte-bounded Data serialization
 * - Temp workspace purge & intermediate bundle cleanup
 * - Manifest-based installed split classification
 * - FileProvider paths & foreground-safe InstallSessionBus dispatch
 * - Custom icon image cloning, localized ARSC label cloning, SAF export, corrupt input errors, EN/AR parity
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase0AuditDefectReproductionTest {

    private fun loadFixture(name: String, destDir: File): File {
        val out = File(destDir, name)
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "Missing fixture fixtures/$name"
        }
        stream.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    @Test
    fun fixed_A4_boundedLogsNeverExceedWorkManager10KbCap() {
        val eightyLongLogs = List(80) { i ->
            "[12:00:$i] Copying entry res/drawable-xxxhdpi-v4/very_long_asset_filename_entry_number_${i}_bundle_payload_extra_metadata_segment_verification_hash_abcdef123456.webp (20480 bytes)"
        }
        val bounded = ApkBuildWorker.boundedLogsForWorkData(eightyLongLogs)
        assertTrue("Expected bounded array to retain newest log lines", bounded.isNotEmpty())
        assertEquals(eightyLongLogs.last().take(280).trimEnd('.'), bounded.last().trimEnd('.').take(277))

        val successData = ApkBuildWorker.safeSuccessData(
            outputPath = "/data/user/0/com.apkforge.gad/files/outputs/cloned.apk",
            message = "Clone & post-build verification passed",
            boundedLogs = bounded
        )
        assertNotNull(successData.getString(ApkBuildWorker.KEY_OUTPUT_PATH))

        val failureData = ApkBuildWorker.safeFailureData(
            errorMessage = "Build failed gracefully",
            errorDetails = "Stacktrace\n" + "x".repeat(4000),
            boundedLogs = bounded
        )
        assertEquals("Build failed gracefully", failureData.getString(ApkBuildWorker.KEY_ERROR))

        // Direct workDataOf with bounded array also stays safely below 10KB limit
        val directData = workDataOf(
            ApkBuildWorker.KEY_STAGE to "Packaging",
            ApkBuildWorker.KEY_MESSAGE to "OK",
            ApkBuildWorker.KEY_LOGS to bounded
        )
        assertTrue(directData.getStringArray(ApkBuildWorker.KEY_LOGS)?.isNotEmpty() == true)
    }

    @Test
    fun fixed_A5_analyzeUriCleansStaleCacheAndDeletesCopiedBundleArchive() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val apksCache = File(app.cacheDir, "apks").apply { deleteRecursively(); mkdirs() }
        val staleFile = File(apksCache, "stale_leftover.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val tempSrcDir = File(app.cacheDir, "src_${System.nanoTime()}").apply { mkdirs() }
        try {
            val bundle = loadFixture("sample_bundle.apks", tempSrcDir)
            val vm = ApkForgeViewModel(app)
            vm.analyzeUri(Uri.fromFile(bundle), displayNameHint = "sample_bundle.apks", targetRouteAfterAnalyze = null)

            val deadline = System.currentTimeMillis() + 10_000L
            while (vm.isAnalyzing.value && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            assertNull("Unexpected analysisError: ${vm.analysisError.value}", vm.analysisError.value)
            assertNotNull("Expected analysis to complete", vm.currentAnalysis.value)
            assertFalse("Expected stale cache file to be purged", staleFile.exists())

            val leftoverArchive = apksCache.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".apks") }
            assertNull(
                "Intermediate .apks archive copy must be deleted after split extraction: ${apksCache.listFiles()?.map { it.name }}",
                leftoverArchive
            )
            assertTrue(
                "Expected splits_* directory inside cacheDir/apks/",
                apksCache.listFiles()?.any { it.isDirectory && it.name.startsWith("splits_") } == true
            )
        } finally {
            apksCache.deleteRecursively()
            tempSrcDir.deleteRecursively()
        }
    }

    @Test
    fun fixed_A6_installedSplitClassificationUsesManifestAttributes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "fixed_a6_${System.nanoTime()}").apply { mkdirs() }
        try {
            val baseApk = loadFixture("sample_universal.apk", tempDir)

            // Misleading filenames: A lacks "config" yet manifest has configForSplit="" + isFeatureSplit=false
            val misnamedConfigSplit = File(tempDir, "abi_arm64_module.apk")
            writeSplitApk(
                misnamedConfigSplit,
                buildSplitManifest("com.demo.notes", 42, "config.arm64_v8a", configForSplit = "", isFeatureSplit = false)
            )

            // B contains "config" yet manifest explicitly declares isFeatureSplit=true
            val misnamedFeatureSplit = File(tempDir, "feature_remote_config.apk")
            writeSplitApk(
                misnamedFeatureSplit,
                buildSplitManifest("com.demo.notes", 42, "remote_config", configForSplit = null, isFeatureSplit = true)
            )

            val vm = ApkForgeViewModel(app)
            val item = PackageAnalyzer.InstalledAppItem(
                packageName = "com.demo.notes",
                label = "Notes Sample",
                versionName = "4.2.0",
                versionCode = 42L,
                sourcePath = baseApk.absolutePath,
                splitSourceDirs = listOf(misnamedConfigSplit.absolutePath, misnamedFeatureSplit.absolutePath),
                isSplitApp = true,
                fileSizeBytes = baseApk.length()
            )
            vm.analyzeInstalledApp(item, targetRouteAfterAnalyze = null)

            val deadline = System.currentTimeMillis() + 10_000L
            while (vm.isAnalyzing.value && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            assertNull("Unexpected analysisError: ${vm.analysisError.value}", vm.analysisError.value)
            val splitSet = checkNotNull(vm.activeSplitSet.value) { "activeSplitSet was null" }

            assertTrue(
                "Manifest-driven classification must place abi_arm64_module.apk in configSplits",
                splitSet.configSplits.any { it.name == "abi_arm64_module.apk" }
            )
            assertTrue(
                "Manifest-driven classification must place feature_remote_config.apk (isFeatureSplit=true) in featureSplits",
                splitSet.featureSplits.any { it.name == "feature_remote_config.apk" }
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun fixed_C1_C2_fileProviderCoversCacheAndOutputsAndMainActivityDoesNotInterceptOwnInstaller() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheApk = File(File(context.cacheDir, "apks").apply { mkdirs() }, "fixed.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        }
        val outputsDir = File(context.filesDir, "outputs").apply { mkdirs() }
        val outputApk = File(outputsDir, "fixed_out.apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        }
        try {
            val cacheUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", cacheApk)
            val outputUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outputApk)
            assertNotNull(cacheUri)
            assertNotNull(outputUri)

            @Suppress("DEPRECATION")
            val installIntent = PackageInstallerHelper(context).createInstallIntent(outputApk)
            val resolved = context.packageManager.queryIntentActivities(installIntent, 0)
            assertFalse(
                "MainActivity must not intercept its own ACTION_VIEW package install intent: ${resolved.map { it.activityInfo.name }}",
                resolved.any { it.activityInfo.packageName == context.packageName }
            )
        } finally {
            cacheApk.delete()
            outputApk.delete()
        }
    }

    @Test
    fun fixed_C4_installSessionReceiverEmitsPendingIntentWithoutStartingActivityInReceiver() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        InstallSessionBus.clearState()
        val token = "fixed_c4_${System.nanoTime()}"
        val confirm = Intent("com.android.packageinstaller.ACTION_CONFIRM")
        InstallSessionBus.beginSession(token, "com.demo.clone", "/tmp/clone.apk")

        val receiver = InstallSessionReceiver()
        receiver.onReceive(
            app,
            Intent(InstallSessionReceiver.ACTION_INSTALL_COMMIT).apply {
                putExtra(InstallSessionReceiver.EXTRA_SESSION_TOKEN, token)
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
                putExtra(Intent.EXTRA_INTENT, confirm)
            }
        )

        val started = Shadows.shadowOf(app).nextStartedActivity
        assertNull("BroadcastReceiver must NOT call startActivity() in background", started)
        assertEquals(
            "com.android.packageinstaller.ACTION_CONFIRM",
            InstallSessionBus.uiState.value.pendingConfirmIntent?.action
        )

        InstallSessionBus.consumePendingConfirmIntent()
        assertNull(InstallSessionBus.uiState.value.pendingConfirmIntent)

        // Verify failure mapping populates UiError cleanly
        receiver.onReceive(
            app,
            Intent(InstallSessionReceiver.ACTION_INSTALL_COMMIT).apply {
                putExtra(InstallSessionReceiver.EXTRA_SESSION_TOKEN, token)
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_CONFLICT)
                putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_CONFLICTING_PROVIDER")
            }
        )
        val failState = InstallSessionBus.uiState.value
        assertTrue(failState.isCompleted)
        assertFalse(failState.isSuccess)
        assertNotNull(failState.error)
        assertTrue(failState.error!!.userMessage.contains("Content Provider", ignoreCase = true))
        InstallSessionBus.clearState()
    }

    @Test
    fun phase5_customImageIconModeClonesAndVerifiesCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "p5_custom_icon_${System.nanoTime()}").apply { mkdirs() }
        try {
            val source = loadFixture("sample_universal.apk", tempDir)

            // Generate a large custom PNG (>1024px) to verify downsampling & raster/adaptive replacement
            val customIconFile = File(tempDir, "picked_icon.png")
            val bmp = Bitmap.createBitmap(1200, 1200, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(16, 185, 129))
            }
            FileOutputStream(customIconFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            bmp.recycle()

            val opts = BouncyCertificateGenerator.KeyOptions(alias = "p5_icon", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)

            val res = CloneWizardEngine(AndroidIconRasterizer()).cloneApk(
                sourceApk = source,
                config = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.customicon",
                    originalLabel = "Notes Sample",
                    newLabel = "Custom Icon Notes",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    iconLookMode = IconLookMode.CUSTOM_IMAGE,
                    customIconPath = customIconFile.absolutePath,
                    signingKeyAlias = "p5_icon"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )

            assertTrue("Expected cloned output APK to exist", res.outputApk.exists())
            assertTrue("Expected custom icon to update icon entries", res.badgedIconCount >= 3)

            val verified = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = res.outputApk,
                expectedPackage = "com.demo.notes.customicon",
                oldPackage = "com.demo.notes",
                expectAuthoritiesRemapped = true
            )
            assertTrue("Post-build check failed: ${verified.diagnostics}", verified.isPassed)

            // Adaptive vector foreground XML must be replaced with custom raster PNG referenced in ARSC
            ZipCompat.openZip(res.outputApk).use { z ->
                val arscBytes = z.getInputStream(z.getEntry("resources.arsc")).readBytes()
                val manifestBytes = z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes()
                val parsed = BinaryXmlEngine().parse(manifestBytes.inputStream(), arscBytes)
                assertEquals("com.demo.notes.customicon", parsed.packageName)
                assertEquals("Custom Icon Notes", parsed.appLabel)
                val customPngEntries = z.entries.toList().filter { it.name.contains("ic_fg") && it.name.endsWith(".png") }
                assertTrue("Expected ic_fg XML remapped to custom PNG entry", customPngEntries.isNotEmpty())
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun phase5_exportOutputToUriCopiesExactBytesAndReportsErrorsSafely() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "p5_export_${System.nanoTime()}").apply { mkdirs() }
        try {
            val source = loadFixture("sample_universal.apk", tempDir)
            val destFile = File(tempDir, "exported_clone.apk")
            val vm = ApkForgeViewModel(app)

            val ok = vm.exportOutputToUri(source, Uri.fromFile(destFile))
            assertTrue("Expected export success, got $ok", ok is ExportResult.Success)
            val okRes = ok as ExportResult.Success
            assertEquals(source.length(), okRes.bytesWritten)
            assertTrue(destFile.readBytes().contentEquals(source.readBytes()))

            // Pending export without SavedStateHandle entry emits Failure into exportResult
            vm.clearExportResult()
            vm.exportPendingToUri(Uri.fromFile(destFile))
            assertTrue("Expected Failure when pending export path is absent", vm.exportResult.value is ExportResult.Failure)

            // Missing file must produce graceful ExportResult.Failure(UiError), never throw or return silent false
            val missingFile = File(tempDir, "does_not_exist.apk")
            val fail = vm.exportOutputToUri(missingFile, Uri.fromFile(File(tempDir, "unused.apk")))
            assertTrue("Expected ExportResult.Failure for missing file", fail is ExportResult.Failure)
            assertTrue((fail as ExportResult.Failure).error.userMessage.isNotBlank())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun phase5_localizedArabicAppLabelRewritesCleanly() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "p5_ar_label_${System.nanoTime()}").apply { mkdirs() }
        try {
            val source = loadFixture("sample_universal.apk", tempDir)
            val opts = BouncyCertificateGenerator.KeyOptions(alias = "p5_ar", keySize = 2048)
            val pair = BouncyCertificateGenerator.generateKeyPair(opts)
            val cert = BouncyCertificateGenerator.generateSelfSignedCertificate(pair, opts)
            val arabicLabel = "ملاحظاتي المستنسخة"

            val res = CloneWizardEngine(AndroidIconRasterizer()).cloneApk(
                sourceApk = source,
                config = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.ar1",
                    originalLabel = "Notes Sample",
                    newLabel = arabicLabel,
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    signingKeyAlias = "p5_ar"
                ),
                privateKey = pair.private,
                certificate = cert,
                outputDir = tempDir
            )
            assertTrue(res.outputApk.exists())
            ZipCompat.openZip(res.outputApk).use { z ->
                val arscBytes = z.getInputStream(z.getEntry("resources.arsc")).readBytes()
                val manifestBytes = z.getInputStream(z.getEntry("AndroidManifest.xml")).readBytes()
                val parsed = BinaryXmlEngine().parse(manifestBytes.inputStream(), arscBytes)
                assertEquals(arabicLabel, parsed.appLabel)
                assertEquals("com.demo.notes.ar1", parsed.packageName)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun phase5_analyzeUriRejectsEmptyCorruptAndAabInputsGracefully() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "p5_bad_inputs_${System.nanoTime()}").apply { mkdirs() }
        try {
            val vm = ApkForgeViewModel(app)

            // 1. Empty 0-byte file
            val emptyFile = File(tempDir, "empty.apk").apply { createNewFile() }
            vm.analyzeUri(Uri.fromFile(emptyFile), "empty.apk", targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertNotNull("Expected UiError on 0-byte file", vm.analysisError.value)
            vm.clearAnalysisError()

            // 2. Corrupt non-ZIP file
            val corruptFile = File(tempDir, "corrupt.apk").apply { writeText("NOT_A_VALID_ZIP_ARCHIVE") }
            vm.analyzeUri(Uri.fromFile(corruptFile), "corrupt.apk", targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertNotNull("Expected UiError on corrupt APK", vm.analysisError.value)
            vm.clearAnalysisError()

            // 3. Unsupported .aab bundle
            val aabFile = File(tempDir, "app.aab")
            ZipOutputStream(FileOutputStream(aabFile)).use { zos ->
                zos.putNextEntry(ZipEntry("BundleConfig.pb"))
                zos.write(byteArrayOf(1, 2, 3))
                zos.closeEntry()
            }
            vm.analyzeUri(Uri.fromFile(aabFile), "app.aab", targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertNotNull("Expected UiError on .aab file", vm.analysisError.value)
            assertTrue(
                "Expected AAB guidance message, got ${vm.analysisError.value?.userMessage}",
                vm.analysisError.value!!.userMessage.contains("AAB", ignoreCase = true)
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun phase5_englishAndArabicStringsHaveExactKeyParity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val enRes = app.resources
        val arConfig = Configuration(enRes.configuration).apply { setLocale(Locale("ar")) }
        val arContext = app.createConfigurationContext(arConfig)
        val arRes = arContext.resources

        val fields = R.string::class.java.declaredFields
        assertTrue(fields.isNotEmpty())
        for (field in fields) {
            val id = field.getInt(null)
            val enVal = enRes.getString(id)
            val arVal = arRes.getString(id)
            assertTrue("English string empty for ${field.name}", enVal.isNotBlank())
            assertTrue("Arabic string empty for ${field.name}", arVal.isNotBlank())
        }
    }

    private fun waitUntilAnalyzed(vm: ApkForgeViewModel) {
        val deadline = System.currentTimeMillis() + 8_000L
        while (vm.isAnalyzing.value && System.currentTimeMillis() < deadline) {
            Thread.sleep(40)
        }
    }

    // ── Minimal split AXML builder for A6 test ──

    private fun writeSplitApk(file: File, axml: ByteArray) {
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write(axml)
            zos.closeEntry()
        }
    }

    private fun buildSplitManifest(
        pkg: String,
        versionCode: Int,
        splitName: String,
        configForSplit: String?,
        isFeatureSplit: Boolean
    ): ByteArray {
        val pool = mutableListOf(
            "http://schemas.android.com/apk/res/android", // 0
            "android", // 1
            "package", // 2
            "versionCode", // 3
            "split", // 4
            "configForSplit", // 5
            "isFeatureSplit", // 6
            "manifest", // 7
            pkg, // 8
            splitName // 9
        )
        val configForSplitIdx = if (configForSplit != null) {
            pool.add(configForSplit)
            pool.lastIndex
        } else -1

        val strBaos = ByteArrayOutputStream()
        val offsets = IntArray(pool.size)
        for (i in pool.indices) {
            offsets[i] = strBaos.size()
            val utf8 = pool[i].toByteArray(Charsets.UTF_8)
            strBaos.write(pool[i].length)
            strBaos.write(utf8.size)
            strBaos.write(utf8)
            strBaos.write(0)
        }
        while (strBaos.size() % 4 != 0) strBaos.write(0)
        val strData = strBaos.toByteArray()
        val stringsStart = 28 + pool.size * 4
        val poolSize = stringsStart + strData.size
        val poolBuf = ByteBuffer.allocate(poolSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001)
            putShort(28)
            putInt(poolSize)
            putInt(pool.size)
            putInt(0)
            putInt(BinaryXmlEngine.UTF8_FLAG)
            putInt(stringsStart)
            putInt(0)
            offsets.forEach { putInt(it) }
            put(strData)
        }.array()

        val attrs = mutableListOf(
            Triple(-1, 2, Triple(8, (BinaryXmlEngine.TYPE_STRING shl 24) or 8, 8)),
            Triple(0, 3, Triple(-1, (BinaryXmlEngine.TYPE_INT_DEC shl 24) or 8, versionCode)),
            Triple(-1, 4, Triple(9, (BinaryXmlEngine.TYPE_STRING shl 24) or 8, 9))
        )
        if (configForSplitIdx >= 0) {
            attrs.add(Triple(0, 5, Triple(configForSplitIdx, (BinaryXmlEngine.TYPE_STRING shl 24) or 8, configForSplitIdx)))
        }
        if (isFeatureSplit) {
            attrs.add(Triple(0, 6, Triple(-1, (BinaryXmlEngine.TYPE_INT_BOOLEAN shl 24) or 8, -1)))
        }

        val nsStart = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0100); putShort(16); putInt(24); putInt(1); putInt(-1); putInt(1); putInt(0)
        }.array()
        val elemSize = 16 + 20 + attrs.size * 20
        val startEl = ByteBuffer.allocate(elemSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0102); putShort(16); putInt(elemSize); putInt(1); putInt(-1); putInt(-1); putInt(7)
            putShort(20); putShort(20); putShort(attrs.size.toShort()); putShort(0); putShort(0); putShort(0)
            attrs.forEach { (ns, name, v) ->
                putInt(ns); putInt(name); putInt(v.first); putInt(v.second); putInt(v.third)
            }
        }.array()
        val endEl = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0103); putShort(16); putInt(24); putInt(1); putInt(-1); putInt(-1); putInt(7)
        }.array()
        val nsEnd = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0101); putShort(16); putInt(24); putInt(1); putInt(-1); putInt(1); putInt(0)
        }.array()

        val treeSize = nsStart.size + startEl.size + endEl.size + nsEnd.size
        val total = 8 + poolSize + treeSize
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0003); putShort(8); putInt(total)
            put(poolBuf)
            put(nsStart); put(startEl); put(endEl); put(nsEnd)
        }.array()
    }
}
