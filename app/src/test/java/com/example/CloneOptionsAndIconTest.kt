package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.data.prefs.UserPreferencesRepository
import com.example.apkforge.engine.AndroidIconRasterizer
import com.example.apkforge.engine.ApkPostBuildVerifier
import com.example.apkforge.engine.ApkSignerService
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.IconPaletteHelper
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.model.SplitMergeConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloneOptionsAndIconTest {

    private fun loadFixture(name: String, destDir: File): File {
        val out = File(destDir, name)
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "Missing fixture fixtures/$name"
        }
        stream.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    @Test
    fun validatePackageIdErrorCoversAllCases() {
        assertNull(CloneWizardEngine.validatePackageIdError("com.example.clone1"))
        assertEquals(CloneWizardEngine.PackageIdError.EMPTY, CloneWizardEngine.validatePackageIdError("  "))
        assertEquals(CloneWizardEngine.PackageIdError.FEWER_THAN_TWO_SEGMENTS, CloneWizardEngine.validatePackageIdError("single"))
        assertEquals(CloneWizardEngine.PackageIdError.INVALID_SEGMENT_SYNTAX, CloneWizardEngine.validatePackageIdError("com.1bad.app"))
        assertEquals(CloneWizardEngine.PackageIdError.EMPTY_SEGMENT, CloneWizardEngine.validatePackageIdError("com..app"))
        val tooLong = "com." + "a".repeat(255)
        assertEquals(CloneWizardEngine.PackageIdError.TOO_LONG, CloneWizardEngine.validatePackageIdError(tooLong))
    }

    @Test
    fun autoSelectTargetAbisPicksBestMatchOrFallsBack() {
        assertEquals(
            setOf("arm64-v8a", "armeabi-v7a"),
            CloneWizardEngine.autoSelectTargetAbis(
                deviceAbis = listOf("arm64-v8a", "armeabi-v7a"),
                availableBundleAbis = listOf("armeabi-v7a", "arm64-v8a", "x86_64")
            )
        )
        assertEquals(
            setOf("arm64-v8a"),
            CloneWizardEngine.autoSelectTargetAbis(
                deviceAbis = listOf("arm64-v8a"),
                availableBundleAbis = listOf("armeabi-v7a", "arm64-v8a", "x86_64")
            )
        )
        assertEquals(
            setOf("armeabi-v7a", "x86_64"),
            CloneWizardEngine.autoSelectTargetAbis(
                deviceAbis = listOf("arm64-v8a"),
                availableBundleAbis = listOf("armeabi-v7a", "x86_64")
            )
        )
    }

    @Test
    fun bakeShapedIconProducesTransparentCornersForAllShapes() {
        val rasterizer = AndroidIconRasterizer()
        val fgBmp = Bitmap.createBitmap(108, 108, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(34, 211, 238))
        }
        val fgBytes = ByteArrayOutputStream().use { baos ->
            fgBmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
            baos.toByteArray()
        }
        fgBmp.recycle()

        for (shape in listOf(IconShape.CIRCLE, IconShape.SQUIRCLE, IconShape.ROUNDED_SQUARE)) {
            val outBytes = rasterizer.bakeShapedIcon(
                foregroundBytes = fgBytes,
                backgroundBytes = null,
                backgroundColorArgb = Color.rgb(15, 23, 42),
                mode = IconLookMode.SAFE_ZONE_BADGE,
                accentColorArgb = Color.rgb(251, 191, 36),
                tintIntensity = 0.72f,
                shape = shape,
                targetSizePx = 128,
                customImageBytes = null
            )
            checkNotNull(outBytes) { "bakeShapedIcon returned null for $shape" }
            val decoded = BitmapFactory.decodeByteArray(outBytes, 0, outBytes.size)
            checkNotNull(decoded)
            assertEquals("Corner (0,0) must be transparent for $shape", 0, Color.alpha(decoded.getPixel(0, 0)))
            assertEquals("Center must be opaque for $shape", 255, Color.alpha(decoded.getPixel(64, 64)))
            decoded.recycle()
        }
    }

    @Test
    fun iconPaletteHelperQuantizesAndModulatesColorsAccurately() {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(96 * 96) { idx ->
            val y = idx / 96
            val x = idx % 96
            if (x < 48 && y < 48) Color.rgb(245, 158, 11) else Color.rgb(16, 185, 129)
        }
        bmp.setPixels(pixels, 0, 96, 0, 0, 96, 96)

        val suggested = IconPaletteHelper.extractSuggestedColors(bmp, maxColors = 4)
        assertTrue("Expected >= 2 distinct colors, got $suggested", suggested.size >= 2)
        assertTrue(suggested.all { IconPaletteHelper.parseHexOrNull(it) != null })

        val hsvOrig = IconPaletteHelper.hsvToArgb(190f, 0.85f, 0.90f)
        val (h, s, v) = IconPaletteHelper.argbToHsv(hsvOrig)
        assertEquals(190f, h, 3f)
        assertEquals(0.85f, s, 0.03f)
        assertEquals(0.90f, v, 0.03f)

        val hex = IconPaletteHelper.argbToHex(hsvOrig)
        assertTrue(hex.startsWith("#") && hex.length == 7)
        assertEquals(hsvOrig, IconPaletteHelper.parseHexOrNull(hex))

        val highContrast = IconPaletteHelper.contrastRatio(Color.WHITE, Color.BLACK)
        assertTrue(highContrast > 20f)

        val softTint = IconPaletteHelper.renderLiveCloneIconBitmap(
            sourceBitmap = bmp,
            customBitmap = null,
            mode = IconLookMode.TINT_RECOLOR,
            shape = IconShape.SQUIRCLE,
            accentArgb = Color.rgb(236, 72, 153),
            tintIntensity = 0.25f,
            backgroundArgb = null,
            sizePx = 96
        )
        val strongTint = IconPaletteHelper.renderLiveCloneIconBitmap(
            sourceBitmap = bmp,
            customBitmap = null,
            mode = IconLookMode.TINT_RECOLOR,
            shape = IconShape.SQUIRCLE,
            accentArgb = Color.rgb(236, 72, 153),
            tintIntensity = 1.0f,
            backgroundArgb = null,
            sizePx = 96
        )
        assertNotEquals(softTint.getPixel(48, 48), strongTint.getPixel(48, 48))
        assertEquals(0, Color.alpha(strongTint.getPixel(0, 0)))

        bmp.recycle()
        softTint.recycle()
        strongTint.recycle()
    }

    @Test
    fun userPreferencesRecentColorsCapAndOrderTest() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repo = UserPreferencesRepository(app)
        val palette = listOf("#111111", "#222222", "#333333", "#444444", "#555555", "#666666", "#777777", "#888888", "#999999", "#333333")
        palette.forEach { repo.recordRecentColor(it) }

        val recents = repo.getSnapshot().recentColors
        assertEquals(8, recents.size)
        assertEquals("#333333", recents.first())
        assertFalse(recents.contains("#111111"))
    }

    @Test
    fun cloneAllRealFixturesWithShapedIconsAndPerPackageKeysPassVerification() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "clone_fixtures_test_${System.currentTimeMillis()}").apply { mkdirs() }
        val keyManager = KeyManager(app)
        keyManager.keystoreDir.listFiles()?.forEach { it.delete() }
        val engine = CloneWizardEngine(AndroidIconRasterizer())

        try {
            // 1. sample_universal.apk with Squircle + Tint Recolor
            val uniFile = loadFixture("sample_universal.apk", tempDir)
            val keyUni = keyManager.ensureKeyForPackage("com.demo.notes.squircle1")
            val uniOut = File(tempDir, "out_uni").apply { mkdirs() }
            val uniRes = engine.cloneApk(
                sourceApk = uniFile,
                config = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.squircle1",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes Squircle",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    badgeColorHex = "#EC4899",
                    tintIntensity = 0.85f,
                    backgroundColorHex = "#0F172A",
                    iconLookMode = IconLookMode.TINT_RECOLOR,
                    iconShape = IconShape.SQUIRCLE,
                    signingKeyAlias = keyUni.alias
                ),
                privateKey = keyUni.privateKey,
                certificate = keyUni.certificate,
                outputDir = uniOut
            )
            val uniVerify = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = uniRes.outputApk,
                expectedPackage = "com.demo.notes.squircle1",
                oldPackage = "com.demo.notes",
                expectAuthoritiesRemapped = true
            )
            assertTrue("Universal clone failed verification: ${uniVerify.diagnostics}", uniVerify.isPassed)
            assertTrue(ApkSignerService().verify(uniRes.outputApk, 26).isVerified)

            // 2. sample_bundle.apks with Circle + Safe Zone Badge + dedicated per-package key
            val apksFile = loadFixture("sample_bundle.apks", tempDir)
            val splitInfoApks = SplitMergerEngine().extractAndValidateSplitSet(
                archiveFile = apksFile,
                workDir = File(tempDir, "work_apks"),
                detectedType = ArchiveType.APKS
            )
            val keyApks = keyManager.ensureKeyForPackage("com.demo.notes.bundlecircle")
            assertNotEquals(keyUni.sha256Fingerprint, keyApks.sha256Fingerprint)
            val apksOut = File(tempDir, "out_apks").apply { mkdirs() }
            val apksRes = engine.cloneSplitSet(
                splitInfo = splitInfoApks,
                splitConfig = SplitMergeConfig(
                    sourceArchiveType = ArchiveType.APKS,
                    selectedSplits = (splitInfoApks.configSplits + splitInfoApks.featureSplits).map { it.name }.toSet(),
                    targetAbis = CloneWizardEngine.autoSelectTargetAbis(
                        deviceAbis = android.os.Build.SUPPORTED_ABIS.toList(),
                        availableBundleAbis = splitInfoApks.availableAbis
                    ),
                    removeSplitMetadata = true,
                    outputName = "bundle_circle",
                    signingKeyAlias = keyApks.alias
                ),
                cloneConfig = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.bundlecircle",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes Circle",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    badgeColorHex = "#FBBF24",
                    iconLookMode = IconLookMode.SAFE_ZONE_BADGE,
                    iconShape = IconShape.CIRCLE,
                    signingKeyAlias = keyApks.alias
                ),
                privateKey = keyApks.privateKey,
                certificate = keyApks.certificate,
                outputDir = apksOut
            )
            val apksVerify = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = apksRes.outputApk,
                expectedPackage = "com.demo.notes.bundlecircle",
                oldPackage = "com.demo.notes",
                expectAuthoritiesRemapped = true
            )
            assertTrue(".apks bundle clone failed verification: ${apksVerify.diagnostics}", apksVerify.isPassed)
            assertEquals(keyApks.sha256Fingerprint, apksRes.signerFingerprint)

            // 3. sample_bundle.xapk with Rounded Square + Custom Image
            val xapkFile = loadFixture("sample_bundle.xapk", tempDir)
            val customFile = File(tempDir, "custom.png")
            Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(99, 102, 241))
                customFile.outputStream().use { compress(Bitmap.CompressFormat.PNG, 95, it) }
                recycle()
            }
            val splitInfoXapk = SplitMergerEngine().extractAndValidateSplitSet(
                archiveFile = xapkFile,
                workDir = File(tempDir, "work_xapk"),
                detectedType = ArchiveType.XAPK
            )
            val keyXapk = keyManager.ensureKeyForPackage("com.demo.notes.xapkcustom")
            val xapkOut = File(tempDir, "out_xapk").apply { mkdirs() }
            val xapkRes = engine.cloneSplitSet(
                splitInfo = splitInfoXapk,
                splitConfig = SplitMergeConfig(
                    sourceArchiveType = ArchiveType.XAPK,
                    selectedSplits = (splitInfoXapk.configSplits + splitInfoXapk.featureSplits).map { it.name }.toSet(),
                    targetAbis = CloneWizardEngine.autoSelectTargetAbis(
                        deviceAbis = android.os.Build.SUPPORTED_ABIS.toList(),
                        availableBundleAbis = splitInfoXapk.availableAbis
                    ),
                    removeSplitMetadata = true,
                    outputName = "xapk_custom",
                    signingKeyAlias = keyXapk.alias
                ),
                cloneConfig = CloneConfig(
                    originalPackageId = "com.demo.notes",
                    newPackageId = "com.demo.notes.xapkcustom",
                    originalLabel = "Notes Sample",
                    newLabel = "Notes XAPK",
                    originalVersionCode = 42L,
                    newVersionCode = 42L,
                    originalVersionName = "4.2.0",
                    newVersionName = "4.2.0",
                    customIconPath = customFile.absolutePath,
                    iconLookMode = IconLookMode.CUSTOM_IMAGE,
                    iconShape = IconShape.ROUNDED_SQUARE,
                    signingKeyAlias = keyXapk.alias
                ),
                privateKey = keyXapk.privateKey,
                certificate = keyXapk.certificate,
                outputDir = xapkOut
            )
            val xapkVerify = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = xapkRes.outputApk,
                expectedPackage = "com.demo.notes.xapkcustom",
                oldPackage = "com.demo.notes",
                expectAuthoritiesRemapped = true
            )
            assertTrue(".xapk bundle clone failed verification: ${xapkVerify.diagnostics}", xapkVerify.isPassed)
            ZipCompat.openZip(xapkRes.outputApk).use { z ->
                assertTrue(z.entries.toList().any { it.name.endsWith(".png") })
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
