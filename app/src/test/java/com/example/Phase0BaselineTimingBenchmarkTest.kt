package com.example

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.apkforge.ui.ApkForgeViewModel
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedOutputStream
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
class Phase0BaselineTimingBenchmarkTest {

    @Test
    fun measureBaselineTimingsForLargeMultiDexApkAndSplitBundle() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "bench_p0_${System.nanoTime()}").apply { mkdirs() }
        try {
            val baseManifest = javaClass.classLoader!!.getResourceAsStream("fixtures/sample_universal.apk")!!
            val sampleApk = File(dir, "sample.apk").apply {
                outputStream().use { out -> baseManifest.use { it.copyTo(out) } }
            }

            // Build 4 DEX files with 35,000 strings each (~140,000 strings total)
            val dexPayloads = (1..4).map { idx -> buildSyntheticDex(35_000, idx) }

            // Extract real manifest/arsc/icon entries from sample_universal.apk so BinaryXmlEngine + ArscParser + apksig run realistic paths
            val largeApk = File(dir, "large_multidex_60mb.apk")
            buildLargeApkFromSample(sampleApk, largeApk, dexPayloads, payloadMb = 48)

            val vm = ApkForgeViewModel(app)
            vm.analyzeUri(Uri.fromFile(largeApk), displayNameHint = largeApk.name, targetRouteAfterAnalyze = null)
            waitDone(vm)
            assertNull("Unexpected error on largeApk: ${vm.analysisError.value}", vm.analysisError.value)
            assertNotNull(vm.currentAnalysis.value)

            val apkVmT = vm.lastUriTimings
            val apkAnT = vm.packageAnalyzer.lastAnalysisTimings
            println(
                "BASELINE_LARGE_APK (${largeApk.length() / (1024 * 1024)}MB, 4 dex, 140k strings): " +
                    "copyUri=${apkVmT.copyUriMs}ms analyzeApk=${apkVmT.analyzeApkMs}ms " +
                    "[sha256=${apkAnT.sha256Ms}ms zipRead=${apkAnT.zipReadMs}ms manifest=${apkAnT.manifestParseMs}ms " +
                    "decodeXml=${apkAnT.decodeXmlMs}ms zipAlign=${apkAnT.zipAlignMs}ms apksig=${apkAnT.apksigMs}ms " +
                    "dexScan=${apkAnT.dexScanMs}ms] icon=${apkVmT.iconExtractMs}ms total=${apkVmT.totalMs}ms"
            )

            val sampleBundle = File(dir, "sample_bundle.apks")
            javaClass.classLoader!!.getResourceAsStream("fixtures/sample_bundle.apks")!!.use { inp ->
                sampleBundle.outputStream().use { out -> inp.copyTo(out) }
            }
            val largeBundle = File(dir, "large_bundle_50mb.apks")
            buildLargeBundleFromSample(sampleBundle, largeApk, largeBundle)

            vm.analyzeUri(Uri.fromFile(largeBundle), displayNameHint = largeBundle.name, targetRouteAfterAnalyze = null)
            waitDone(vm)
            assertNull("Unexpected error on largeBundle: ${vm.analysisError.value}", vm.analysisError.value)
            assertNotNull(vm.currentAnalysis.value)

            val bVmT = vm.lastUriTimings
            val bSpT = vm.splitEngine.lastSplitExtractTimings
            val bAnT = vm.packageAnalyzer.lastAnalysisTimings
            println(
                "BASELINE_LARGE_BUNDLE (${largeBundle.length() / (1024 * 1024)}MB): " +
                    "copyUri=${bVmT.copyUriMs}ms splitExtract=${bVmT.splitExtractMs}ms " +
                    "[extract=${bSpT.extractEntriesMs}ms validate=${bSpT.validateSplitsMs}ms] " +
                    "analyzeApk=${bVmT.analyzeApkMs}ms [sha256=${bAnT.sha256Ms}ms zipRead=${bAnT.zipReadMs}ms " +
                    "manifest=${bAnT.manifestParseMs}ms decodeXml=${bAnT.decodeXmlMs}ms zipAlign=${bAnT.zipAlignMs}ms " +
                    "apksig=${bAnT.apksigMs}ms dexScan=${bAnT.dexScanMs}ms] icon=${bVmT.iconExtractMs}ms total=${bVmT.totalMs}ms"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun waitDone(vm: ApkForgeViewModel) {
        val deadline = System.currentTimeMillis() + 60_000L
        while (vm.isAnalyzing.value && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
        }
    }

    private fun buildLargeApkFromSample(sampleApk: File, outApk: File, dexList: List<ByteArray>, payloadMb: Int) {
        java.util.zip.ZipFile(sampleApk).use { z ->
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outApk), 65536)).use { zos ->
                for (entry in z.entries()) {
                    if (entry.isDirectory || entry.name == "classes.dex") continue
                    zos.putNextEntry(ZipEntry(entry.name))
                    z.getInputStream(entry).use { it.copyTo(zos) }
                    zos.closeEntry()
                }
                dexList.forEachIndexed { idx, dexBytes ->
                    val name = if (idx == 0) "classes.dex" else "classes${idx + 1}.dex"
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(dexBytes)
                    zos.closeEntry()
                }
                // Add STORED large assets so file size reaches ~50MB fast
                val chunk = ByteArray(1024 * 1024) { (it * 31).toByte() }
                val crc = CRC32().apply { update(chunk) }.value
                for (i in 0 until payloadMb) {
                    val ze = ZipEntry("assets/blob_$i.bin").apply {
                        method = ZipEntry.STORED
                        size = chunk.size.toLong()
                        compressedSize = chunk.size.toLong()
                        this.crc = crc
                    }
                    zos.putNextEntry(ze)
                    zos.write(chunk)
                    zos.closeEntry()
                }
            }
        }
    }

    private fun buildLargeBundleFromSample(sampleBundle: File, largeBaseApk: File, outBundle: File) {
        val dir = outBundle.parentFile!!
        val largeArmSplit = File(dir, "large_arm64_split.apk")
        java.util.zip.ZipFile(sampleBundle).use { z ->
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outBundle), 65536)).use { zos ->
                for (entry in z.entries()) {
                    if (entry.isDirectory) continue
                    if (entry.name.endsWith("base-master.apk") || entry.name.endsWith("base.apk")) {
                        val ze = ZipEntry(entry.name).apply {
                            method = ZipEntry.STORED
                            size = largeBaseApk.length()
                            compressedSize = largeBaseApk.length()
                            crc = fileCrc32(largeBaseApk)
                        }
                        zos.putNextEntry(ze)
                        largeBaseApk.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    } else if (entry.name.endsWith("base-arm64_v8a.apk")) {
                        // Repackage split APK with 40MB stored native payload so split extraction cost is realistic
                        val origBytes = z.getInputStream(entry).readBytes()
                        val origFile = File(dir, "orig_arm.apk").apply { writeBytes(origBytes) }
                        buildLargeApkFromSample(origFile, largeArmSplit, emptyList(), payloadMb = 40)
                        val ze = ZipEntry(entry.name).apply {
                            method = ZipEntry.STORED
                            size = largeArmSplit.length()
                            compressedSize = largeArmSplit.length()
                            crc = fileCrc32(largeArmSplit)
                        }
                        zos.putNextEntry(ze)
                        largeArmSplit.inputStream().use { it.copyTo(zos) }
                        zos.closeEntry()
                    } else {
                        zos.putNextEntry(ZipEntry(entry.name))
                        z.getInputStream(entry).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
        }
    }

    private fun fileCrc32(file: File): Long {
        val crc = CRC32()
        val buf = ByteArray(65536)
        file.inputStream().use { inp ->
            var r: Int
            while (inp.read(buf).also { r = it } != -1) crc.update(buf, 0, r)
        }
        return crc.value
    }

    private fun buildSyntheticDex(stringCount: Int, dexIndex: Int): ByteArray {
        val strData = ByteArrayOutputStream(stringCount * 28)
        val offsets = IntArray(stringCount)
        val stringIdsOff = 0x70
        val dataStart = stringIdsOff + stringCount * 4
        for (i in 0 until stringCount) {
            offsets[i] = dataStart + strData.size()
            val s = when (i) {
                0 -> "Lcom/google/firebase/FirebaseApp;"
                1 -> "Lcom/demo/notes/MainActivity;"
                else -> "com.example.pkg$dexIndex.Symbol_${i}_MethodHandler"
            }
            val bytes = s.toByteArray(Charsets.UTF_8)
            strData.write(bytes.size)
            strData.write(bytes)
            strData.write(0)
        }
        val payload = strData.toByteArray()
        val total = dataStart + payload.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("dex\n035\u0000".toByteArray(Charsets.US_ASCII))
        buf.putInt(0x20, total)
        buf.putInt(0x24, 0x70)
        buf.putInt(0x28, 0x12345678)
        buf.putInt(0x38, stringCount)
        buf.putInt(0x3C, stringIdsOff)
        buf.position(stringIdsOff)
        offsets.forEach { buf.putInt(it) }
        buf.put(payload)
        return buf.array()
    }
}
