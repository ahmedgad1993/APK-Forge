package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.data.db.ApkForgeDatabase
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.engine.AndroidIconRasterizer
import com.example.apkforge.engine.IconColorizer
import com.example.apkforge.engine.IconPaletteHelper
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class KeyVaultBackupAndMigrationTest {

    @Test
    fun atomicVaultRecoversFromBackupWhenPrimaryCorrupted() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = KeyManager(context)
        val first = km.ensureKeyForPackage("com.test.alpha")
        // Second write rotates the valid first vault into vault.enc.bak
        km.ensureKeyForPackage("com.test.beta")

        val vaultFile = File(km.keystoreDir, "vault.enc")
        val backupFile = File(km.keystoreDir, "vault.enc.bak")
        assertTrue("Expected vault.enc to exist", vaultFile.exists())
        assertTrue("Expected vault.enc.bak to exist after second key write", backupFile.exists())

        // Corrupt primary vault.enc
        vaultFile.writeText("{corrupt json!!!}")

        // Fresh KeyManager instance (empty in-memory cache) must recover com.test.alpha from .bak
        val kmRecovered = KeyManager(context)
        val recoveredOk = kmRecovered.verifyAndRecoverVault()
        assertTrue("Expected vault self-recovery to succeed", recoveredOk)
        val reloaded = kmRecovered.findExistingKeyForPackage("com.test.alpha")
        assertNotNull("Expected alpha key recovered from backup", reloaded)
        assertEquals(first.sha256Fingerprint, reloaded!!.sha256Fingerprint)
    }

    @Test
    fun encryptedBackupRoundTripAndWrongPassphraseRejection() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val km = KeyManager(context)
        val origCreds = km.ensureKeyForPackage("com.test.backup")

        val baos = ByteArrayOutputStream()
        val exported = km.exportEncryptedBackup("StrongPass!123".toCharArray(), baos)
        assertTrue("Expected at least 1 key exported", exported >= 1)
        val backupBytes = baos.toByteArray()

        // Delete local key and confirm it is gone
        assertTrue(km.deleteKeyForPackage("com.test.backup"))
        assertNull(km.findExistingKeyForPackage("com.test.backup"))

        // Wrong passphrase must fail
        val wrongFailed = runCatching {
            km.importEncryptedBackup("WrongPass!999".toCharArray(), ByteArrayInputStream(backupBytes))
        }.isFailure
        assertTrue("Expected wrong passphrase to throw decryption failure", wrongFailed)

        // Correct passphrase restores the exact signing key fingerprint
        val restoredCount = km.importEncryptedBackup("StrongPass!123".toCharArray(), ByteArrayInputStream(backupBytes))
        assertTrue("Expected at least 1 key restored", restoredCount >= 1)
        val restoredCreds = km.findExistingKeyForPackage("com.test.backup")
        assertNotNull(restoredCreds)
        assertEquals(origCreds.sha256Fingerprint, restoredCreds!!.sha256Fingerprint)
    }

    @Test
    fun roomMigration4To5PreservesRowsAndAddsNewColumns() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_4_5_test.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        db.execSQL(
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
                                `createdAt` INTEGER NOT NULL,
                                `sourcePackage` TEXT NOT NULL
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            """
                            INSERT INTO output_files (
                                fileName, filePath, packageName, appLabel, versionName, versionCode,
                                fileSizeBytes, sha256, signedScheme, keyAlias, createdAt, sourcePackage
                            ) VALUES (
                                'clone.apk', '/tmp/clone.apk', 'com.test.c1', 'Test 1', '1.0', 10,
                                2048, 'AA:BB', 'v1 + v2 + v3', 'clone_1', 1000, 'com.test.src'
                            )
                            """.trimIndent()
                        )
                    }

                    override fun onUpgrade(
                        db: androidx.sqlite.db.SupportSQLiteDatabase,
                        oldVersion: Int,
                        newVersion: Int
                    ) = Unit
                })
                .build()
        )
        val rawDb = helper.writableDatabase
        ApkForgeDatabase.MIGRATION_4_5.migrate(rawDb)

        rawDb.query("SELECT packageName, lastUpdatedAt, previousVersionName, previousVersionCode, accentColorHex FROM output_files")
            .use { cursor ->
                assertTrue("Expected migrated row", cursor.moveToFirst())
                assertEquals("com.test.c1", cursor.getString(0))
                assertEquals(0L, cursor.getLong(1))
                assertTrue(cursor.isNull(2))
                assertTrue(cursor.isNull(3))
                assertTrue(cursor.isNull(4))
            }
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun previewAndRasterizerProduceMatchingColorsForTintAndBadge() {
        val size = 128
        val src = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(src)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2563EB.toInt() }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), paint)
        val pngBytes = ByteArrayOutputStream().use { bos ->
            src.compress(Bitmap.CompressFormat.PNG, 100, bos)
            bos.toByteArray()
        }

        val accent = 0xFFF59E0B.toInt()
        val previewTint = IconPaletteHelper.renderLiveCloneIconBitmap(
            sourceBitmap = src,
            customBitmap = null,
            mode = IconLookMode.TINT_RECOLOR,
            shape = IconShape.ORIGINAL,
            accentArgb = accent,
            tintIntensity = 0.8f,
            backgroundArgb = null,
            sizePx = size
        )
        val rasterTintBytes = AndroidIconRasterizer().transformIcon(
            rawBytes = pngBytes,
            entryName = "res/mipmap-xxhdpi/ic_launcher.png",
            mode = IconLookMode.TINT_RECOLOR,
            colorArgb = accent,
            tintIntensity = 0.8f,
            shape = IconShape.ORIGINAL
        )
        assertNotNull("Expected transformed tint icon bytes", rasterTintBytes)
        val rasterTint = android.graphics.BitmapFactory.decodeByteArray(rasterTintBytes!!, 0, rasterTintBytes.size)
        val deTint = IconColorizer.deltaE(
            previewTint.getPixel(size / 2, size / 2),
            rasterTint.getPixel(size / 2, size / 2)
        )
        assertTrue("Expected TINT_RECOLOR preview vs rasterizer deltaE < 3.0, got $deTint", deTint < 3.0)

        val previewBadge = IconPaletteHelper.renderLiveCloneIconBitmap(
            sourceBitmap = src,
            customBitmap = null,
            mode = IconLookMode.SAFE_ZONE_BADGE,
            shape = IconShape.ORIGINAL,
            accentArgb = accent,
            tintIntensity = 1.0f,
            backgroundArgb = null,
            sizePx = size
        )
        val rasterBadgeBytes = AndroidIconRasterizer().transformIcon(
            rawBytes = pngBytes,
            entryName = "res/mipmap-xxhdpi/ic_launcher.png",
            mode = IconLookMode.SAFE_ZONE_BADGE,
            colorArgb = accent,
            tintIntensity = 1.0f,
            shape = IconShape.ORIGINAL
        )
        assertNotNull("Expected transformed badge icon bytes", rasterBadgeBytes)
        val rasterBadge = android.graphics.BitmapFactory.decodeByteArray(rasterBadgeBytes!!, 0, rasterBadgeBytes.size)
        val deBadgeCenter = IconColorizer.deltaE(
            previewBadge.getPixel(size / 2, size / 2),
            rasterBadge.getPixel(size / 2, size / 2)
        )
        assertTrue("Expected SAFE_ZONE_BADGE center deltaE < 3.0, got $deBadgeCenter", deBadgeCenter < 3.0)
        // Badge dot center (0.78, 0.78)
        val bx = (size * 0.78f).toInt()
        val by = (size * 0.78f).toInt()
        val deBadgeDot = IconColorizer.deltaE(previewBadge.getPixel(bx, by), rasterBadge.getPixel(bx, by))
        assertTrue("Expected SAFE_ZONE_BADGE dot deltaE < 3.0, got $deBadgeDot", deBadgeDot < 3.0)
    }
}
