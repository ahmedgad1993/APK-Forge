package com.example

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.database.sqlite.SQLiteDatabase
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.data.db.ApkForgeDatabase
import com.example.apkforge.data.db.CloneSnapshotEntity
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.engine.PackageAnalyzer
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.components.InstalledAppPicker
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1To5MasterTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appIdentityAndVersionMatchFixedProperties() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertEquals("com.apkforge.gad", app.packageName)
        assertEquals("1.0.1", BuildConfig.VERSION_NAME)
        assertEquals(2, BuildConfig.VERSION_CODE)
    }

    @Test
    fun selfCloneIsBlockedInViewModelAndSuggestions() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ApkForgeViewModel(app)

        val suggested = vm.suggestClonePackageId(app.packageName)
        assertNotEquals(app.packageName, suggested)

        val selfItem = PackageAnalyzer.InstalledAppItem(
            packageName = app.packageName,
            label = "APK Forge",
            versionName = "1.0",
            versionCode = 1L,
            sourcePath = "/nonexistent.apk",
            splitSourceDirs = emptyList(),
            isSplitApp = false,
            fileSizeBytes = 1024L,
            lastUpdateTime = 1L
        )
        vm.analyzeInstalledApp(selfItem, targetRouteAfterAnalyze = null)
        val err = vm.analysisError.value
        assertNotNull("Expected self-clone error", err)
        assertEquals(R.string.err_cannot_clone_self, err?.messageRes)
        assertFalse(vm.isAnalyzing.value)
    }

    @Test
    fun clearWizardStateResetsAllTransientFlows() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = ApkForgeViewModel(app)

        // Trigger an analysis error first
        vm.analyzeInstalledApp(
            PackageAnalyzer.InstalledAppItem(
                packageName = app.packageName,
                label = "APK Forge",
                versionName = "1.0",
                versionCode = 1L,
                sourcePath = "/nonexistent.apk",
                splitSourceDirs = emptyList(),
                isSplitApp = false,
                fileSizeBytes = 0L
            ),
            targetRouteAfterAnalyze = null
        )
        assertNotNull(vm.analysisError.value)

        vm.clearWizardState()
        assertNull(vm.currentAnalysis.value)
        assertNull(vm.activeSplitSet.value)
        assertNull(vm.sourceIconPreviewPath.value)
        assertNull(vm.analysisError.value)
        assertFalse(vm.isAnalyzing.value)
    }

    @Test
    fun installedAppsExcludesSelfAndScalesWith400Apps() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val shadowPm = Shadows.shadowOf(app.packageManager)
        val tmpApk = File.createTempFile("bench_base", ".apk", app.cacheDir).apply {
            writeBytes(ByteArray(2048))
        }
        try {
            val totalApps = 420
            val cache = HashMap<String, PackageAnalyzer.CachedAppSummary>(totalApps)
            for (i in 0 until totalApps) {
                val pkg = "com.bench.app$i"
                val pi = PackageInfo().apply {
                    packageName = pkg
                    versionName = "2.$i"
                    longVersionCode = 100L + i
                    lastUpdateTime = 1_700_000_000_000L + i
                    applicationInfo = ApplicationInfo().apply {
                        packageName = pkg
                        name = "Bench App $i"
                        nonLocalizedLabel = "Bench App $i"
                        sourceDir = tmpApk.absolutePath
                        flags = 0
                    }
                }
                shadowPm.installPackage(pi)
                cache[pkg] = PackageAnalyzer.CachedAppSummary(
                    versionCode = pi.longVersionCode,
                    lastUpdateTime = pi.lastUpdateTime,
                    appLabel = "Bench App $i",
                    totalSizeBytes = 2048L
                )
            }

            val analyzer = PackageAnalyzer(app)
            val t0 = System.nanoTime()
            val list = analyzer.listInstalledApplications(
                cachedByPackage = cache,
                excludePackageName = app.packageName
            )
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            println("BENCHMARK: listInstalledApplications(420 apps, cached) = ${elapsedMs}ms (returned=${list.size})")

            assertTrue("Expected >= 420 apps, got ${list.size}", list.size >= totalApps)
            assertTrue("Self package must be excluded", list.none { it.packageName == app.packageName })
        } finally {
            tmpApk.delete()
        }
    }

    @Test
    fun roomMigration3To4CreatesCloneSnapshotsAndRoundTrips() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dbName = "test_mig_3_4_${System.nanoTime()}.db"
        val dbFile = app.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create a v3 schema SQLite DB manually
        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        raw.execSQL(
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
        raw.execSQL(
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
                `sourcePackage` TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        raw.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `installed_app_cache` (
                `packageName` TEXT NOT NULL,
                `versionCode` INTEGER NOT NULL,
                `lastUpdateTime` INTEGER NOT NULL,
                `payloadJson` TEXT NOT NULL,
                `cachedAt` INTEGER NOT NULL,
                PRIMARY KEY(`packageName`)
            )
            """.trimIndent()
        )
        raw.version = 3
        raw.close()

        // Open with Room applying MIGRATION_3_4, MIGRATION_4_5, and MIGRATION_5_6
        val roomDb = Room.databaseBuilder(app, ApkForgeDatabase::class.java, dbName)
            .addMigrations(
                ApkForgeDatabase.MIGRATION_3_4,
                ApkForgeDatabase.MIGRATION_4_5,
                ApkForgeDatabase.MIGRATION_5_6
            )
            .allowMainThreadQueries()
            .build()
        try {
            val snap = CloneSnapshotEntity(
                clonePackageId = "com.example.clone1",
                sourceType = "INSTALLED",
                sourcePackage = "com.example.orig",
                sourceVersionName = "1.0",
                sourceVersionCode = 10L,
                sourceLastUpdateTime = 123456L,
                appLabel = "Orig Clone",
                iconLookMode = "SAFE_ZONE_BADGE",
                iconShape = "CIRCLE",
                badgeColorHex = "#22D3EE",
                backgroundColorHex = "#0F172A",
                tintIntensity = 0.72f,
                persistentCustomIconPath = "/files/clone_icons/c1.img",
                signingKeyAlias = "clone_abc",
                signingKeyFingerprint = "AA:BB:CC",
                cloneVersionCode = 10L,
                cloneVersionName = "1.0",
                outputFileId = 7L,
                updatedAt = 999L
            )
            roomDb.cloneSnapshotDao().upsert(snap)
            val loaded = roomDb.cloneSnapshotDao().findByClonePackage("com.example.clone1")
            assertNotNull(loaded)
            assertEquals("INSTALLED", loaded?.sourceType)
            assertEquals("com.example.orig", loaded?.sourcePackage)
            assertEquals(10L, loaded?.sourceVersionCode)
            assertEquals("CIRCLE", loaded?.iconShape)
            assertEquals("AA:BB:CC", loaded?.signingKeyFingerprint)
        } finally {
            roomDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun keyManagerFindExistingReturnsNullUntilCreatedThenReusesSameKey() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val km = KeyManager(app)
        val pkg = "com.test.keyreuse.${System.nanoTime()}"

        assertNull(km.findExistingKeyForPackage(pkg))
        val created = km.ensureKeyForPackage(pkg)
        val found = km.findExistingKeyForPackage(pkg)
        assertNotNull(found)
        assertEquals(created.sha256Fingerprint, found?.sha256Fingerprint)
        assertEquals(created.alias, found?.alias)
    }

    @Test
    fun installedAppPickerDisplaysMoreThan60AppsAndFiltersWithSearch() {
        val apps = (1..120).map { idx ->
            PackageAnalyzer.InstalledAppItem(
                packageName = "com.sample.item$idx",
                label = if (idx == 115) "Zebra Target" else "App $idx",
                versionName = "1.$idx",
                versionCode = idx.toLong(),
                sourcePath = "/fake/$idx.apk",
                splitSourceDirs = if (idx % 2 == 0) listOf("/fake/s1.apk", "/fake/s2.apk") else emptyList(),
                isSplitApp = idx % 2 == 0,
                fileSizeBytes = 1024L * 1024L * idx,
                lastUpdateTime = 1_700_000_000_000L
            )
        }
        var selectedPkg: String? = null

        composeRule.setContent {
            MyApplicationTheme(darkTheme = true, dynamicColor = false) {
                InstalledAppPicker(
                    apps = apps,
                    isLoading = false,
                    errorMessage = null,
                    onRefresh = {},
                    onSelectApp = { selectedPkg = it.packageName },
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("installed_app_picker_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("120 apps").assertIsDisplayed()

        // Search past old take(60) limit for item 115
        composeRule.onNodeWithTag("installed_apps_search").performTextInput("Zebra")
        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Zebra Target").assertIsDisplayed().performClick()
        assertEquals("com.sample.item115", selectedPkg)
    }
}
