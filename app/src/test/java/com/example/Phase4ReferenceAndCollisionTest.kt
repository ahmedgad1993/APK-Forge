package com.example

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PermissionInfo
import android.content.pm.ProviderInfo
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.example.apkforge.engine.BinaryXmlEngine
import com.example.apkforge.engine.BouncyCertificateGenerator
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.PackageAnalyzer
import com.example.apkforge.engine.StreamingApkWriter
import com.example.apkforge.engine.ZipCompat
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.worker.ApkBuildWorker
import com.example.apkforge.worker.BuildWorkRequest
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import com.reandroid.arsc.value.ValueType
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4ReferenceAndCollisionTest {

    private fun loadFixture(name: String, destDir: File): File {
        val out = File(destDir, name)
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "Missing fixture fixtures/$name"
        }
        stream.use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private fun writeXmlDoc(doc: ResXmlDocument): ByteArray {
        val tmp = File.createTempFile("resxml_test_", ".xml")
        return try {
            doc.writeBytes(tmp)
            tmp.readBytes()
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun referenceAwareArscRewritesMultiLocaleIdentityStringsWhileLeavingUiStringsUntouched() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "p4_ref_${System.nanoTime()}").apply { mkdirs() }
        try {
            val fixture = loadFixture("sample_universal.apk", tempDir)
            val baseArsc: ByteArray
            val baseManifest: ByteArray
            ZipCompat.openZip(fixture).use { zip ->
                baseArsc = zip.getInputStream(zip.getEntry("resources.arsc")).readBytes()
                baseManifest = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
            }

            // Build ARSC with @string/auth_str (default + ar + fr), @string/perm_str, and @string/ui_about (containing com.demo.notes!)
            val table = TableBlock.load(ByteArrayInputStream(baseArsc))
            val pkg = table.pickOne()!!
            val authEntryDef = pkg.getOrCreate("", "string", "auth_str")
            authEntryDef.setValueAsString("com.demo.notes.fileprovider")
            val authEntryAr = pkg.getOrCreate("-ar", "string", "auth_str")
            authEntryAr.setValueAsString("com.demo.notes.fileprovider")
            val authEntryFr = pkg.getOrCreate("-fr", "string", "auth_str")
            authEntryFr.setValueAsString("com.demo.notes.fileprovider;com.demo.notes.sync")

            val permEntry = pkg.getOrCreate("", "string", "perm_str")
            permEntry.setValueAsString("com.demo.notes.permission.C2D_MESSAGE")

            val uiEntry = pkg.getOrCreate("", "string", "ui_about_pkg")
            uiEntry.setValueAsString("com.demo.notes")
            table.refreshFull()
            val customArsc = table.bytes
            val authId = authEntryDef.resourceId
            val permId = permEntry.resourceId
            val uiId = uiEntry.resourceId

            // Build manifest referencing @string/auth_str and @string/perm_str
            val manifest = AndroidManifestBlock.load(ByteArrayInputStream(baseManifest))
            val provEl = manifest.manifestElement!!.getElement("application")!!.newElement("provider")
            provEl.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString(".DynProvider")
            provEl.getOrCreateAndroidAttribute("authorities", 0x01010018).apply {
                setValueType(ValueType.REFERENCE)
                setData(authId)
            }
            val permEl = manifest.manifestElement!!.newElement("permission")
            permEl.getOrCreateAndroidAttribute("name", 0x01010003).apply {
                setValueType(ValueType.REFERENCE)
                setData(permId)
            }
            manifest.refreshFull()
            val customManifest = writeXmlDoc(manifest)

            val xmlEngine = BinaryXmlEngine()
            val rewriteRes = xmlEngine.rewriteManifestWithReferences(
                customManifest,
                BinaryXmlEngine.RewriteConfig(
                    oldPackageName = "com.demo.notes",
                    newPackageName = "com.demo.notes1",
                    rewriteAuthorities = true
                )
            )
            assertTrue(rewriteRes.referencedStringIds.contains(authId))
            assertTrue(rewriteRes.authorityStringIds.contains(authId))
            assertTrue(rewriteRes.referencedStringIds.contains(permId))
            assertFalse(rewriteRes.referencedStringIds.contains(uiId))

            val patchedArsc = xmlEngine.rewriteArscForClone(
                arscBytes = customArsc,
                oldPackage = "com.demo.notes",
                newPackage = "com.demo.notes1",
                referencedIdentityStringIds = rewriteRes.referencedStringIds,
                authorityStringIds = rewriteRes.authorityStringIds
            )
            val patchedTable = TableBlock.load(ByteArrayInputStream(patchedArsc))
            val allAuthVariants = patchedTable.resolveReference(authId).map { it.valueAsString }
            assertEquals(3, allAuthVariants.size)
            assertTrue(allAuthVariants.all { it!!.startsWith("com.demo.notes1.") && !it.contains("com.demo.notes.") })
            assertEquals("com.demo.notes1.fileprovider;com.demo.notes1.sync", allAuthVariants.first { it!!.contains(";") })

            val patchedPerm = patchedTable.resolveReference(permId).first().valueAsString
            assertEquals("com.demo.notes1.permission.C2D_MESSAGE", patchedPerm)

            // Unreferenced UI string must NOT be modified
            val untouchedUi = patchedTable.resolveReference(uiId).first().valueAsString
            assertEquals("com.demo.notes", untouchedUi)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun manifestAndResXmlRulesHandleQueriesShortcutsWidgetsStartupProcessAndExtractNativeLibs() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "p4_rules_${System.nanoTime()}").apply { mkdirs() }
        try {
            val fixture = loadFixture("sample_universal.apk", tempDir)
            val baseManifest: ByteArray
            val sampleXmlBytes: ByteArray
            ZipCompat.openZip(fixture).use { zip ->
                baseManifest = zip.getInputStream(zip.getEntry("AndroidManifest.xml")).readBytes()
                sampleXmlBytes = zip.getInputStream(zip.getEntry("res/xml/file_paths.xml")).readBytes()
            }

            // Build rich manifest covering queries, action/category, process/taskAffinity, extractNativeLibs=false, androidx.startup, internal meta-data
            val m = AndroidManifestBlock.load(ByteArrayInputStream(baseManifest))
            val root = m.manifestElement!!
            root.getOrCreateAndroidAttribute("sharedUserId", 0x0101000b).setValueAsString("com.demo.shared")
            val app = root.getElement("application")!!
            app.getOrCreateAndroidAttribute("extractNativeLibs", 0x010104ea).apply {
                setValueType(ValueType.BOOLEAN)
                setValueAsBoolean(false)
            }
            app.getOrCreateAndroidAttribute("process", 0x01010011).setValueAsString("com.demo.notes.bg")
            app.getOrCreateAndroidAttribute("taskAffinity", 0x01010012).setValueAsString("com.demo.notes.task")

            // androidx.startup initializer vs internal app_id meta-data
            val startupMeta = app.newElement("meta-data")
            startupMeta.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString(".WorkInitializer")
            startupMeta.getOrCreateAndroidAttribute("value", 0x01010024).setValueAsString("androidx.startup")
            val internalMeta = app.newElement("meta-data")
            internalMeta.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("internal_app_id")
            internalMeta.getOrCreateAndroidAttribute("value", 0x01010024).setValueAsString("com.demo.notes")

            // Activity intent-filter with package-prefixed action & category
            val act = app.getElement("activity")!!
            val filter = act.newElement("intent-filter")
            filter.newElement("action").getOrCreateAndroidAttribute("name", 0x01010003)
                .setValueAsString("com.demo.notes.ACTION_SYNC")
            filter.newElement("category").getOrCreateAndroidAttribute("name", 0x01010003)
                .setValueAsString("com.demo.notes.CAT_WIDGET")

            // <queries> with self-package AND third-party package/provider
            val queries = root.newElement("queries")
            queries.newElement("package").getOrCreateAndroidAttribute("name", 0x01010003)
                .setValueAsString("com.demo.notes")
            queries.newElement("package").getOrCreateAndroidAttribute("name", 0x01010003)
                .setValueAsString("com.whatsapp")
            queries.newElement("provider").getOrCreateAndroidAttribute("authorities", 0x01010018)
                .setValueAsString("com.thirdparty.docs")

            // <instrumentation android:targetPackage="com.demo.notes"/>
            val instr = root.newElement("instrumentation")
            instr.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString(".TestRunner")
            instr.getOrCreateAndroidAttribute("targetPackage", 0x01010021).setValueAsString("com.demo.notes")

            m.refreshFull()
            val xmlEngine = BinaryXmlEngine()
            val rewrittenManifest = xmlEngine.rewriteManifest(
                writeXmlDoc(m),
                BinaryXmlEngine.RewriteConfig(
                    oldPackageName = "com.demo.notes",
                    newPackageName = "com.demo.notes9",
                    rewriteAuthorities = true,
                    stripSplitMetadata = true,
                    stripSharedUserId = true,
                    remapCustomActions = true
                )
            )
            val parsedOut = xmlEngine.parse(ByteArrayInputStream(rewrittenManifest))
            val decodedOut = xmlEngine.decodeToXml(rewrittenManifest)

            assertEquals("com.demo.notes9", parsedOut.packageName)
            assertEquals(false, parsedOut.extractNativeLibs)
            assertEquals(null, parsedOut.sharedUserId)
            assertTrue(decodedOut.contains("com.demo.notes9.bg"))
            assertTrue(decodedOut.contains("com.demo.notes9.task"))
            assertTrue(decodedOut.contains("com.demo.notes9.ACTION_SYNC"))
            assertTrue(decodedOut.contains("com.demo.notes9.CAT_WIDGET"))
            assertTrue(decodedOut.contains("com.whatsapp"))
            assertTrue(decodedOut.contains("com.thirdparty.docs"))
            assertTrue(decodedOut.contains("com.demo.notes.WorkInitializer"))
            assertTrue(decodedOut.contains("com.demo.notes.TestRunner"))
            assertTrue(decodedOut.contains("value=\"com.demo.notes9\""))

            // Build compiled res/xml shortcuts + appwidget-provider
            val scDoc = ResXmlDocument()
            scDoc.readBytes(ByteArrayInputStream(sampleXmlBytes))
            val scRoot = scDoc.documentElement!!
            val intentEl = scRoot.newElement("intent")
            intentEl.getOrCreateAndroidAttribute("targetPackage", 0x01010021).setValueAsString("com.demo.notes")
            intentEl.getOrCreateAndroidAttribute("targetClass", 0x0101002f).setValueAsString(".MainActivity")
            val widgetEl = scRoot.newElement("appwidget-provider")
            widgetEl.getOrCreateAndroidAttribute("configure", 0x0101025a).setValueAsString(".WidgetConfigActivity")
            val syncEl = scRoot.newElement("sync-adapter")
            syncEl.getOrCreateAndroidAttribute("contentAuthority", 0x01010290).setValueAsString("com.demo.notes.sync")
            syncEl.getOrCreateAndroidAttribute("accountType", 0x0101028f).setValueAsString("com.demo.notes.account")
            scDoc.refreshFull()

            val patchedResXml = xmlEngine.rewriteResXmlPackageReferences(
                xmlBytes = writeXmlDoc(scDoc),
                oldPackageName = "com.demo.notes",
                newPackageName = "com.demo.notes9"
            )!!
            val decodedRes = xmlEngine.decodeToXml(patchedResXml)
            assertTrue(decodedRes.contains("targetPackage=\"com.demo.notes9\""))
            // Java class names MUST stay in com.demo.notes while expanding leading dot
            assertTrue(decodedRes.contains("targetClass=\"com.demo.notes.MainActivity\""))
            assertTrue(decodedRes.contains("configure=\"com.demo.notes.WidgetConfigActivity\""))
            assertTrue(decodedRes.contains("contentAuthority=\"com.demo.notes9.sync\""))
            assertTrue(decodedRes.contains("accountType=\"com.demo.notes9.account\""))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun apkBuildWorkerSelfHealsProviderAndPermissionCollisionsAgainstInstalledApps(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = File(app.cacheDir, "p4_worker_heal_${System.nanoTime()}").apply { mkdirs() }
        val shadowPm = Shadows.shadowOf(app.packageManager)
        try {
            val fixture = loadFixture("sample_universal.apk", tempDir)
            // Build an APK with a hardcoded colliding non-package authority ("shared.auth") and colliding perm
            val xmlEngine = BinaryXmlEngine()
            val modSourceApk = File(tempDir, "source_colliding.apk")
            ZipCompat.openZip(fixture).use { inZip ->
                val rawManifest = inZip.getInputStream(inZip.getEntry("AndroidManifest.xml")).readBytes()
                val m = AndroidManifestBlock.load(ByteArrayInputStream(rawManifest))
                val appEl = m.manifestElement!!.getElement("application")!!
                val provEl = appEl.getElement("provider")!!
                provEl.getOrCreateAndroidAttribute("authorities", 0x01010018).setValueAsString("com.demo.notes.fileprovider")
                m.manifestElement!!.newElement("permission").getOrCreateAndroidAttribute("name", 0x01010003)
                    .setValueAsString("com.demo.notes.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
                m.refreshFull()
                val patchedMan = writeXmlDoc(m)

                StreamingApkWriter(modSourceApk, enable16KbSoAlignment = true).use { writer ->
                    writer.writeBytesEntry("AndroidManifest.xml", patchedMan, forceStored = false)
                    for (entry in inZip.entries) {
                        if (entry.isDirectory || entry.name == "AndroidManifest.xml") continue
                        writer.copyFromZip(inZip, entry)
                    }
                    writer.finish()
                }
            }

            // Simulate an already-installed app on the device owning the EXACT same authority/permission
            // that the default clone com.demo.notes.c9 would produce!
            val blockerPkg = PackageInfo().apply {
                packageName = "com.blocker.existing"
                providers = arrayOf(
                    ProviderInfo().apply {
                        packageName = "com.blocker.existing"
                        name = "com.blocker.Provider"
                        authority = "com.demo.notes.c9.fileprovider"
                    }
                )
                permissions = arrayOf(
                    PermissionInfo().apply {
                        packageName = "com.blocker.existing"
                        name = "com.demo.notes.c9.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
                    }
                )
            }
            shadowPm.installPackage(blockerPkg)

            val req = BuildWorkRequest(
                jobType = "CLONE",
                sourcePath = modSourceApk.absolutePath,
                appLabel = "Notes Sample",
                versionName = "1.0",
                versionCode = 1L,
                signingKeyAlias = "apkforge_com_demo_notes_c9",
                originalPackageId = "com.demo.notes",
                newPackageId = "com.demo.notes.c9",
                newLabel = "Notes Healed",
                newVersionCode = 1L,
                newVersionName = "1.0"
            )
            val worker = TestListenableWorkerBuilder<ApkBuildWorker>(app)
                .setInputData(workDataOf(ApkBuildWorker.KEY_REQUEST_JSON to ApkBuildWorker.encodeRequest(req)))
                .build()
            val result = worker.doWork()
            assertTrue("Expected worker to self-heal and succeed, got $result", result is ListenableWorker.Result.Success)
            val outPath = (result as ListenableWorker.Result.Success).outputData.getString(ApkBuildWorker.KEY_OUTPUT_PATH)!!
            val outFile = File(outPath)
            assertTrue(outFile.exists())

            val check = PackageAnalyzer(app).verifyOutputAgainstDevice(outFile, "com.demo.notes.c9")
            assertTrue("Expected clean post-heal device verification: ${check.diagnostics}", check.isClean)

            // Verify healed manifest actually replaced the colliding authority & permission
            ZipCompat.openZip(outFile).use { outZip ->
                val outManifest = outZip.getInputStream(outZip.getEntry("AndroidManifest.xml")).readBytes()
                val decoded = xmlEngine.decodeToXml(outManifest)
                assertFalse("Colliding authority must be self-healed", decoded.contains("\"com.demo.notes.c9.fileprovider\""))
                assertTrue("Expected healed authority suffix _c1", decoded.contains("com.demo.notes.c9.fileprovider_c1"))
                assertFalse("Colliding permission must be self-healed", decoded.contains("\"com.demo.notes.c9.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION\""))
                assertTrue("Expected healed perm suffix _c1", decoded.contains("DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION_c1"))
            }
        } finally {
            shadowPm.removePackage("com.blocker.existing")
            tempDir.deleteRecursively()
        }
    }
}
