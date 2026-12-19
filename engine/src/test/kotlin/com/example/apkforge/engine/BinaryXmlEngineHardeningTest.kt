package com.example.apkforge.engine

import com.example.apkforge.model.ApkAnalysisReport
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneRisk
import com.example.apkforge.model.CompatibilityReason
import com.example.apkforge.model.CompatibilityVerdict
import com.example.apkforge.model.RiskLevel
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.reandroid.arsc.value.ValueType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class BinaryXmlEngineHardeningTest {

    private fun buildTestManifestBytes(): ByteArray {
        val manifest = AndroidManifestBlock()
        manifest.packageName = "com.orig.app"
        val mEl = manifest.manifestElement!!

        val appEl = mEl.newElement("application")
        appEl.getOrCreateAndroidAttribute("label", 0x01010001).setValueAsString("OrigApp")
        appEl.getOrCreateAndroidAttribute("testOnly", 0x01010272).setValueAsBoolean(true)

        val permEl = mEl.newElement("permission")
        permEl.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("com.orig.app.SECRET_PERM")
        val protAttr = permEl.getOrCreateAndroidAttribute("protectionLevel", 0x01010009)
        protAttr.setValueType(ValueType.HEX)
        protAttr.setData(0x02) // signature

        val providerEl = appEl.newElement("provider")
        providerEl.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString(".MyProvider")
        providerEl.getOrCreateAndroidAttribute("authorities", 0x01010018).setValueAsString("com.orig.app.files")

        val actEl = appEl.newElement("activity")
        actEl.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString(".MainActivity")
        val filterEl = actEl.newElement("intent-filter")
        filterEl.getOrCreateAndroidAttribute("autoVerify", 0x010104ee).setValueAsBoolean(true)

        // Exact package match -> SHOULD rewrite
        val metaPkg = appEl.newElement("meta-data")
        metaPkg.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("host_pkg")
        metaPkg.getOrCreateAndroidAttribute("value", 0x01010024).setValueAsString("com.orig.app")

        // Exact authority match -> SHOULD rewrite
        val metaAuth = appEl.newElement("meta-data")
        metaAuth.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("file_auth")
        metaAuth.getOrCreateAndroidAttribute("value", 0x01010024).setValueAsString("com.orig.app.files")

        // Exact declared permission match -> SHOULD rewrite
        val metaPerm = appEl.newElement("meta-data")
        metaPerm.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("perm_ref")
        metaPerm.getOrCreateAndroidAttribute("value", 0x01010024).setValueAsString("com.orig.app.SECRET_PERM")

        // Unrelated arbitrary value starting with oldPkg. -> MUST NOT rewrite
        val metaSdk = appEl.newElement("meta-data")
        metaSdk.getOrCreateAndroidAttribute("name", 0x01010003).setValueAsString("sdk_channel")
        metaSdk.getOrCreateAndroidAttribute("value", 0x01010024).setValueAsString("com.orig.app.analytics.v2_tag")

        manifest.refreshFull()
        return ByteArrayOutputStream().use { bos ->
            manifest.writeBytes(bos)
            bos.toByteArray()
        }
    }

    @Test
    fun manifestRewriteMatrixHandlesTestOnlyAutoVerifyMetaDataAndSignaturePerm() {
        val engine = BinaryXmlEngine()
        val origBytes = buildTestManifestBytes()

        val parsedOrig = engine.parse(ByteArrayInputStream(origBytes))
        assertTrue("Expected hasSignaturePermission=true on original manifest", parsedOrig.hasSignaturePermission)
        assertTrue("Expected hasAutoVerifyAppLinks=true on original manifest", parsedOrig.hasAutoVerifyAppLinks)

        val rewrittenBytes = engine.rewriteManifest(
            origBytes,
            BinaryXmlEngine.RewriteConfig(
                oldPackageName = "com.orig.app",
                newPackageName = "com.clone.app",
                rewriteAuthorities = true,
                customLabel = "CloneApp"
            )
        )

        val parsedClone = engine.parse(ByteArrayInputStream(rewrittenBytes))
        assertEquals("com.clone.app", parsedClone.packageName)
        assertFalse("Expected autoVerify forced to false on clone", parsedClone.hasAutoVerifyAppLinks)
        assertTrue(parsedClone.declaredPermissions.contains("com.clone.app.SECRET_PERM"))
        assertTrue(parsedClone.providers.any { it.authority == "com.clone.app.files" })

        val doc = AndroidManifestBlock.load(ByteArrayInputStream(rewrittenBytes))
        val appEl = doc.manifestElement!!.getElement("application")!!
        assertNull("Expected testOnly removed from clone application", appEl.searchAttributeByName("testOnly"))

        val metas = mutableMapOf<String, String>()
        val iter = doc.recursiveElements()
        while (iter.hasNext()) {
            val el = iter.next()
            if (el.name == "meta-data") {
                val n = el.searchAttributeByName("name")?.valueAsString.orEmpty()
                val v = el.searchAttributeByName("value")?.valueAsString.orEmpty()
                metas[n] = v
            }
        }
        assertEquals("com.clone.app", metas["host_pkg"])
        assertEquals("com.clone.app.files", metas["file_auth"])
        assertEquals("com.clone.app.SECRET_PERM", metas["perm_ref"])
        assertEquals("com.orig.app.analytics.v2_tag", metas["sdk_channel"])
    }

    private fun baseReport() = ApkAnalysisReport(
        packageName = "com.test.app",
        appLabel = "Test",
        versionCode = 1L,
        versionName = "1.0",
        minSdk = 26,
        targetSdk = 35,
        splitName = null,
        isSplit = false,
        nativeAbis = emptyList(),
        permissions = emptyList(),
        activities = emptyList(),
        services = emptyList(),
        providers = emptyList(),
        receivers = emptyList(),
        cloneRisks = emptyList(),
        certificates = emptyList(),
        fileSizeBytes = 1024L,
        totalZipEntries = 10,
        dexCount = 1,
        archiveType = ArchiveType.APK,
        sha256Checksum = ""
    )

    @Test
    fun compatibilityVerdictClassificationAndReasonCap() {
        val (cleanVerdict, cleanReasons) = baseReport().computeCompatibilityVerdict()
        assertEquals(CompatibilityVerdict.READY, cleanVerdict)
        assertTrue(cleanReasons.isEmpty())

        val (limitVerdict, limitReasons) = baseReport().copy(
            hasFirebaseOrGms = true,
            hasAutoVerifyAppLinks = true,
            sharedUserId = "com.test.uid",
            hasSignaturePermission = true,
            cloneRisks = listOf(CloneRisk("OBB Data", RiskLevel.HIGH, "obb", "copy"))
        ).computeCompatibilityVerdict()
        assertEquals(CompatibilityVerdict.WORKS_WITH_LIMITS, limitVerdict)
        assertEquals(3, limitReasons.size)
        assertEquals(CompatibilityReason.GMS_FIREBASE, limitReasons[0])

        val (unlikelyVerdict, unlikelyReasons) = baseReport().copy(
            hasPlayIntegrityOrLicensing = true,
            hasSignatureSelfCheck = true
        ).computeCompatibilityVerdict()
        assertEquals(CompatibilityVerdict.UNLIKELY, unlikelyVerdict)
        assertTrue(unlikelyReasons.contains(CompatibilityReason.PLAY_INTEGRITY))
    }
}
