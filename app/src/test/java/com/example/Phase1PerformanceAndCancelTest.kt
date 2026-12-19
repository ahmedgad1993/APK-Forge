package com.example

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.engine.ApkPostBuildVerifier
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.engine.CountingSeekableByteChannel
import com.example.apkforge.engine.DexCompatibilityScanner
import com.example.apkforge.engine.PackageAnalyzer
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.worker.ApkBuildWorker
import com.example.apkforge.worker.BuildWorkRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.CancellationException as JavaCancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase1PerformanceAndCancelTest {

    @Test
    fun boundedSeekableChannelReadsTinyFractionOf310MbApkUnder2Seconds() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "p1_310mb_${System.nanoTime()}").apply { mkdirs() }
        try {
            val sampleApk = File(dir, "sample.apk").apply {
                this@Phase1PerformanceAndCancelTest.javaClass.classLoader!!
                    .getResourceAsStream("fixtures/sample_universal.apk")!!
                    .use { inp -> outputStream().use { out -> inp.copyTo(out) } }
            }
            val apk310Mb = File(dir, "huge_310mb.apk")
            val dexPayloads = (1..4).map { buildSyntheticDex(12_000, it) }
            buildLargeApkFromSample(sampleApk, apk310Mb, dexPayloads, payloadMb = 310)
            assertTrue("Expected >300MB synthetic APK, was ${apk310Mb.length()}", apk310Mb.length() > 300L * 1024L * 1024L)

            val analyzer = PackageAnalyzer(app)
            val tDirect0 = System.nanoTime()
            val directBytesRead: Long
            FileChannel.open(apk310Mb.toPath(), StandardOpenOption.READ).use { fc ->
                val counting = CountingSeekableByteChannel(fc)
                val fastRes = analyzer.analyzeFast(counting, apk310Mb.length(), apk310Mb.name, apk310Mb.absolutePath)
                directBytesRead = counting.totalBytesRead
                assertEquals("com.demo.notes", fastRes.report.packageName)
                assertEquals(4, fastRes.report.dexCount)
            }
            val directElapsedMs = (System.nanoTime() - tDirect0) / 1_000_000L
            assertTrue(
                "Stage A analyzeFast must read < 5MB from a 310MB APK, read=${directBytesRead / 1024}KB",
                directBytesRead < 5L * 1024L * 1024L
            )
            assertTrue("Stage A analyzeFast took too long: ${directElapsedMs}ms", directElapsedMs < 2_000L)

            val vm = ApkForgeViewModel(app)
            vm.analyzeUri(Uri.fromFile(apk310Mb), apk310Mb.name, targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertNull("Unexpected error: ${vm.analysisError.value}", vm.analysisError.value)
            assertNotNull(vm.currentAnalysis.value)
            assertTrue(
                "ViewModel Stage A read=${vm.lastStageABytesRead / 1024}KB must stay < 5MB",
                vm.lastStageABytesRead < 5L * 1024L * 1024L
            )
            assertTrue(
                "ViewModel Stage A total=${vm.lastUriTimings.totalMs}ms must stay < 2000ms",
                vm.lastUriTimings.totalMs < 2_000L
            )
            println(
                "PHASE1_310MB_APK: fileMB=${apk310Mb.length() / (1024 * 1024)} " +
                    "bytesReadKB=${vm.lastStageABytesRead / 1024} stageATotal=${vm.lastUriTimings.totalMs}ms"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun stageBAsyncDexScannerDetectsSignalsRespectsBudgetAndCancelsCleanly(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "p1_dex_${System.nanoTime()}").apply { mkdirs() }
        try {
            val sampleApk = File(dir, "sample.apk").apply {
                this@Phase1PerformanceAndCancelTest.javaClass.classLoader!!
                    .getResourceAsStream("fixtures/sample_universal.apk")!!
                    .use { inp -> outputStream().use { out -> inp.copyTo(out) } }
            }
            val multiDexApk = File(dir, "multidex.apk")
            val dexList = listOf(
                buildSyntheticDex(
                    stringCount = 15_000,
                    dexIndex = 1,
                    extraStrings = listOf(
                        "com.google.firebase.FirebaseApp",
                        "com.google.android.play.core.integrity.IntegrityManager",
                        "GET_SIGNATURES",
                        "SHA-256",
                        "com.demo.notes.auth"
                    )
                ),
                buildSyntheticDex(stringCount = 15_000, dexIndex = 2),
                buildSyntheticDex(stringCount = 15_000, dexIndex = 3),
                buildSyntheticDex(stringCount = 15_000, dexIndex = 4)
            )
            buildLargeApkFromSample(sampleApk, multiDexApk, dexList, payloadMb = 0)

            val progresses = mutableListOf<Int>()
            val fullRes = DexCompatibilityScanner.scanAsync(
                apkFile = multiDexApk,
                packageName = "com.demo.notes",
                hasNativeLibs = true,
                onProgress = { synchronized(progresses) { progresses.add(it) } }
            )
            assertEquals(4, fullRes.dexFilesScanned)
            assertTrue(fullRes.hasFirebaseOrGms)
            assertTrue(fullRes.hasPlayIntegrityOrLicensing)
            assertTrue(fullRes.hasSignatureSelfCheck)
            assertTrue(fullRes.hardcodedPackageCount >= 1)
            assertFalse(fullRes.isPartialScan)
            assertTrue("Expected streaming DEX progress updates", progresses.isNotEmpty() && progresses.last() == 100)

            // Tight soft budget marks partial scan without failing
            val budgeted = DexCompatibilityScanner.scanAsync(
                apkFile = multiDexApk,
                packageName = "com.demo.notes",
                softBudgetMs = 1L
            )
            assertTrue("Expected softBudgetMs=1ms to yield partial scan flag", budgeted.isPartialScan || budgeted.dexFilesScanned < 4)

            // Cooperative cancellation interrupts cleanly
            val preCancelled = AtomicCancellationToken().apply { cancel() }
            var cancelled = false
            try {
                DexCompatibilityScanner.scanAsync(
                    apkFile = multiDexApk,
                    packageName = "com.demo.notes",
                    cancellationToken = preCancelled
                )
            } catch (_: CancellationException) {
                cancelled = true
            } catch (_: JavaCancellationException) {
                cancelled = true
            }
            assertTrue("Expected CancellationException when token pre-cancelled", cancelled)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun midFlightCancelAnalysisClearsStateAndDeletesIncompleteTempCopy() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val apksCache = File(app.cacheDir, "apks").apply { deleteRecursively(); mkdirs() }
        val readStarted = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        var calls = 0
        val blockingStream = object : InputStream() {
            override fun read(): Int {
                val b = ByteArray(1)
                val n = read(b, 0, 1)
                return if (n <= 0) -1 else b[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                return if (calls++ == 0) {
                    val hdr = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
                    System.arraycopy(hdr, 0, b, off, hdr.size)
                    readStarted.countDown()
                    hdr.size
                } else {
                    allowFinish.await(5, TimeUnit.SECONDS)
                    -1
                }
            }
        }

        val fakeUri = Uri.parse("content://${app.packageName}.testpipe/slow_pipe.apk")
        val contentResolver = org.robolectric.Shadows.shadowOf(app.contentResolver)
        contentResolver.registerInputStream(fakeUri, blockingStream)

        try {
            val vm = ApkForgeViewModel(app)
            vm.analyzeUri(fakeUri, "slow_pipe.apk", targetRouteAfterAnalyze = null)

            assertTrue("Expected stream copy to begin", readStarted.await(5, TimeUnit.SECONDS))
            assertTrue("Expected isAnalyzing=true while blocked on slow stream", vm.isAnalyzing.value)

            vm.cancelAnalysis()
            allowFinish.countDown()
            val deadline = System.currentTimeMillis() + 3_000L
            while (vm.isAnalyzing.value && System.currentTimeMillis() < deadline) {
                Thread.sleep(15)
            }

            assertFalse(vm.isAnalyzing.value)
            assertNull(vm.analysisError.value)
            val leftoverFiles = apksCache.listFiles()?.filter { it.isFile && it.name.contains("slow_pipe") }.orEmpty()
            assertTrue("Expected incomplete temp copy cleaned up on cancel, found $leftoverFiles", leftoverFiles.isEmpty())
        } finally {
            allowFinish.countDown()
            runCatching { blockingStream.close() }
            apksCache.deleteRecursively()
        }
    }

    @Test
    fun installedAppRoomCacheHitsOnRepeatedAnalyzeAndInvalidatesOnUpdate() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "p1_cache_${System.nanoTime()}").apply { mkdirs() }
        try {
            val baseApk = File(dir, "sample.apk").apply {
                this@Phase1PerformanceAndCancelTest.javaClass.classLoader!!
                    .getResourceAsStream("fixtures/sample_universal.apk")!!
                    .use { inp -> outputStream().use { out -> inp.copyTo(out) } }
            }
            val vm = ApkForgeViewModel(app)
            val itemV1 = PackageAnalyzer.InstalledAppItem(
                packageName = "com.demo.notes",
                label = "Notes Sample",
                versionName = "4.2.0",
                versionCode = 42L,
                sourcePath = baseApk.absolutePath,
                splitSourceDirs = emptyList(),
                isSplitApp = false,
                fileSizeBytes = baseApk.length(),
                lastUpdateTime = 1_700_000_000L
            )

            vm.analyzeInstalledApp(itemV1, targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertNull(vm.analysisError.value)
            assertFalse("First inspection should miss cache", vm.lastAnalysisCacheHit)

            // Wait briefly for DB upsert commit
            Thread.sleep(100)

            vm.analyzeInstalledApp(itemV1, targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertNull(vm.analysisError.value)
            assertTrue("Second inspection with identical versionCode+lastUpdateTime should hit cache", vm.lastAnalysisCacheHit)

            // Bump lastUpdateTime -> cache miss
            val itemV2 = itemV1.copy(lastUpdateTime = 1_700_000_500L)
            vm.analyzeInstalledApp(itemV2, targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertFalse("Bumping lastUpdateTime must invalidate cache", vm.lastAnalysisCacheHit)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun lazySplitContainerSkipsEagerSplitExtractionAndMergesAtBuildTime(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val dir = File(app.cacheDir, "p1_lazy_split_${System.nanoTime()}").apply { mkdirs() }
        try {
            val bundleFile = File(dir, "sample_bundle.apks").apply {
                this@Phase1PerformanceAndCancelTest.javaClass.classLoader!!
                    .getResourceAsStream("fixtures/sample_bundle.apks")!!
                    .use { inp -> outputStream().use { out -> inp.copyTo(out) } }
            }
            val vm = ApkForgeViewModel(app)
            vm.analyzeUri(Uri.fromFile(bundleFile), "sample_bundle.apks", targetRouteAfterAnalyze = null)
            waitUntilAnalyzed(vm)
            assertNull(vm.analysisError.value)

            val splitSet = checkNotNull(vm.activeSplitSet.value) { "activeSplitSet was null" }
            assertFalse("Lazy container should not eagerly extract configSplits onto cache", splitSet.lazyContainerPathOrUri.isNullOrBlank())
            assertTrue("Lazy container should defer config splits until build", splitSet.configSplits.isEmpty())
            assertTrue("Total split count should still reflect inner config/feature splits", splitSet.totalSplitCount >= 1)

            // Verify ApkBuildWorker extracts lazy splits on demand and builds valid standalone clone
            KeyManager(app).ensureDefaultKey()
            val req = BuildWorkRequest(
                jobType = "CLONE_SPLIT",
                sourcePath = splitSet.baseApk.absolutePath,
                appLabel = "Lazy Split App",
                versionName = "1.0",
                versionCode = 1L,
                signingKeyAlias = "apkforge_debug",
                originalPackageId = vm.currentAnalysis.value!!.packageName,
                newPackageId = "${vm.currentAnalysis.value!!.packageName}.lazyclone",
                newLabel = "Lazy Cloned",
                newVersionCode = 1L,
                newVersionName = "1.0",
                splitBasePath = splitSet.baseApk.absolutePath,
                splitSelectedNames = splitSet.lazyConfigSplitEntries + splitSet.lazyFeatureSplitEntries,
                lazyContainerPathOrUri = splitSet.lazyContainerPathOrUri.orEmpty(),
                lazyConfigSplitEntries = splitSet.lazyConfigSplitEntries,
                lazyFeatureSplitEntries = splitSet.lazyFeatureSplitEntries,
                lazySplitAbisByEntry = splitSet.lazySplitAbisByEntry
            )
            val worker = TestListenableWorkerBuilder<ApkBuildWorker>(app)
                .setInputData(workDataOf(ApkBuildWorker.KEY_REQUEST_JSON to ApkBuildWorker.encodeRequest(req)))
                .build()
            val result = worker.doWork()
            assertTrue("Expected lazy-split worker build success, got $result", result is ListenableWorker.Result.Success)
            val outPath = result.outputData.getString(ApkBuildWorker.KEY_OUTPUT_PATH)!!
            val outFile = File(outPath)
            assertTrue(outFile.exists())
            val verification = ApkPostBuildVerifier.verifyOutputApk(
                apkFile = outFile,
                expectedPackage = "${vm.currentAnalysis.value!!.packageName}.lazyclone",
                oldPackage = vm.currentAnalysis.value!!.packageName,
                expectAuthoritiesRemapped = true
            )
            assertTrue("Lazy-split clone output verification failed: ${verification.diagnostics}", verification.isPassed)
            outFile.delete()
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun waitUntilAnalyzed(vm: ApkForgeViewModel) {
        val deadline = System.currentTimeMillis() + 15_000L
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
                    val crc = CRC32().apply { update(dexBytes) }.value
                    val ze = ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = dexBytes.size.toLong()
                        compressedSize = dexBytes.size.toLong()
                        this.crc = crc
                    }
                    zos.putNextEntry(ze)
                    zos.write(dexBytes)
                    zos.closeEntry()
                }
                if (payloadMb > 0) {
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
    }

    private fun buildSyntheticDex(
        stringCount: Int,
        dexIndex: Int,
        extraStrings: List<String> = emptyList()
    ): ByteArray {
        val strData = ByteArrayOutputStream(stringCount * 28)
        val offsets = IntArray(stringCount)
        val stringIdsOff = 0x70
        val dataStart = stringIdsOff + stringCount * 4
        for (i in 0 until stringCount) {
            offsets[i] = dataStart + strData.size()
            val s = if (i < extraStrings.size) {
                extraStrings[i]
            } else {
                "com.example.pkg$dexIndex.Symbol_${i}_MethodHandler"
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
