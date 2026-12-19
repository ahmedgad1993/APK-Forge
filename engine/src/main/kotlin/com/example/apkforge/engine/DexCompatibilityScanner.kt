package com.example.apkforge.engine

import com.example.apkforge.model.CloneRisk
import com.example.apkforge.model.RiskLevel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Strictly read-only, zero-allocation DEX string-pool compatibility scanner.
 * Parses only DEX header string_ids offsets and scans raw MUTF-8 byte slices through a
 * compiled Aho-Corasick automaton (no per-string Java String allocations), with bounded
 * concurrency, cooperative cancellation, streaming progress, and a soft time budget.
 */
object DexCompatibilityScanner {

    private const val MAX_DEX_BYTES = 64 * 1024 * 1024L
    private const val MAX_STRINGS_PER_DEX = 200_000
    private const val DEFAULT_SOFT_BUDGET_MS = 8_000L
    private val DEX_REGEX = Regex("^classes\\d*\\.dex$")

    // Category bitmasks for Aho-Corasick substring matches
    private const val CAT_FIREBASE = 1 shl 0
    private const val CAT_GMS = 1 shl 1
    private const val CAT_INTEGRITY = 1 shl 2
    private const val CAT_LICENSING = 1 shl 3
    private const val CAT_SIG_METHOD = 1 shl 4
    private const val CAT_DIGEST = 1 shl 5

    data class DexScanReport(
        val dexFilesScanned: Int,
        val totalStringsScanned: Int,
        val hasFirebaseOrGms: Boolean,
        val hasPlayIntegrityOrLicensing: Boolean,
        val hasSignatureSelfCheck: Boolean,
        val hardcodedPackageCount: Int,
        val risks: List<CloneRisk>,
        val isPartialScan: Boolean = false,
        val elapsedMs: Long = 0L
    )

    private class AsciiAhoCorasick(patterns: List<Pair<String, Int>>) {
        private var nodeCount = 1
        private var nextTable = IntArray(128 * 64) { -1 }
        private var fail = IntArray(64)
        private var outMask = IntArray(64)

        init {
            for ((pat, cat) in patterns) {
                var state = 0
                for (ch in pat) {
                    val b = ch.code and 0x7F
                    val idx = state * 128 + b
                    var next = nextTable[idx]
                    if (next == -1) {
                        next = newState()
                        nextTable[state * 128 + b] = next
                    }
                    state = next
                }
                outMask[state] = outMask[state] or cat
            }

            // Root self-loops on unmatched bytes + BFS failure links
            val queue = IntArray(nodeCount)
            var head = 0
            var tail = 0
            for (b in 0 until 128) {
                val nx = nextTable[b]
                if (nx == -1) {
                    nextTable[b] = 0
                } else {
                    fail[nx] = 0
                    queue[tail++] = nx
                }
            }

            while (head < tail) {
                val cur = queue[head++]
                val f = fail[cur]
                outMask[cur] = outMask[cur] or outMask[f]
                val curBase = cur * 128
                val fBase = f * 128
                for (b in 0 until 128) {
                    val nx = nextTable[curBase + b]
                    if (nx != -1) {
                        fail[nx] = nextTable[fBase + b]
                        queue[tail++] = nx
                    } else {
                        nextTable[curBase + b] = nextTable[fBase + b]
                    }
                }
            }
        }

        private fun newState(): Int {
            val id = nodeCount++
            if (id >= fail.size) {
                val newCap = fail.size * 2
                nextTable = nextTable.copyOf(newCap * 128).also { arr ->
                    for (i in (id * 128) until arr.size) arr[i] = -1
                }
                fail = fail.copyOf(newCap)
                outMask = outMask.copyOf(newCap)
            }
            return id
        }

        fun scanSlice(bytes: ByteArray, start: Int, len: Int): Int {
            var state = 0
            var mask = 0
            val end = start + len
            var i = start
            while (i < end) {
                val b = bytes[i++].toInt() and 0xFF
                state = if (b < 128) nextTable[state * 128 + b] else 0
                val m = outMask[state]
                if (m != 0) mask = mask or m
            }
            return mask
        }
    }

    private val SUBSTRING_AUTOMATON = AsciiAhoCorasick(
        listOf(
            "com.google.firebase." to CAT_FIREBASE,
            "FirebaseApp" to CAT_FIREBASE,
            "google_app_id" to CAT_FIREBASE,
            "com.google.android.gms.auth.api.signin" to CAT_GMS,
            "com.google.android.geo.API_KEY" to CAT_GMS,
            "GoogleSignInOptions" to CAT_GMS,
            "com.google.android.play.core.integrity" to CAT_INTEGRITY,
            "IntegrityManager" to CAT_INTEGRITY,
            "SafetyNetClient" to CAT_INTEGRITY,
            "com.android.vending.licensing" to CAT_LICENSING,
            "LicenseChecker" to CAT_LICENSING
        )
    )

    private val SIG_EXACT_BYTES: Array<ByteArray> = arrayOf(
        "GET_SIGNATURES".toByteArray(Charsets.US_ASCII),
        "GET_SIGNING_CERTIFICATES".toByteArray(Charsets.US_ASCII),
        "getPackageArchiveInfo".toByteArray(Charsets.US_ASCII),
        "signingInfo".toByteArray(Charsets.US_ASCII),
        "getApkContentsSigners".toByteArray(Charsets.US_ASCII),
        "getSigningCertificateHistory".toByteArray(Charsets.US_ASCII)
    )

    private val DIGEST_EXACT_BYTES: Array<ByteArray> = arrayOf(
        "SHA-256".toByteArray(Charsets.US_ASCII),
        "SHA-1".toByteArray(Charsets.US_ASCII),
        "SHA1".toByteArray(Charsets.US_ASCII),
        "java.security.MessageDigest".toByteArray(Charsets.US_ASCII)
    )

    private fun equalsExactBytes(buf: ByteArray, start: Int, len: Int, target: ByteArray): Boolean {
        if (len != target.size) return false
        for (i in target.indices) {
            if (buf[start + i] != target[i]) return false
        }
        return true
    }

    private fun matchesAnyExact(buf: ByteArray, start: Int, len: Int, targets: Array<ByteArray>): Boolean {
        for (t in targets) {
            if (equalsExactBytes(buf, start, len, t)) return true
        }
        return false
    }

    private fun matchesPackagePrefix(buf: ByteArray, start: Int, len: Int, pkgBytes: ByteArray): Boolean {
        if (pkgBytes.isEmpty() || len < pkgBytes.size) return false
        for (i in pkgBytes.indices) {
            if (buf[start + i] != pkgBytes[i]) return false
        }
        return len == pkgBytes.size || buf[start + pkgBytes.size] == '.'.code.toByte()
    }

    private data class SingleDexScanResult(
        val scannedStrings: Int,
        val mask: Int,
        val hardcodedPkgHits: Int,
        val wasTruncated: Boolean
    )

    fun scanApk(
        apkFile: File,
        packageName: String,
        hasNativeLibs: Boolean = false,
        cancellationToken: CancellationToken? = null,
        softBudgetMs: Long = DEFAULT_SOFT_BUDGET_MS,
        onProgress: ((Int) -> Unit)? = null
    ): DexScanReport {
        if (!apkFile.exists() || apkFile.length() < 22) {
            return DexScanReport(0, 0, false, false, false, 0, emptyList())
        }
        val t0 = System.nanoTime()
        val deadlineNs = if (softBudgetMs > 0L) t0 + softBudgetMs * 1_000_000L else Long.MAX_VALUE
        val pkgBytes = packageName.toByteArray(Charsets.UTF_8)

        var dexCount = 0
        var totalStrings = 0
        var aggMask = 0
        var hardcodedPkgHits = 0
        var isPartial = false

        FileChannel.open(apkFile.toPath(), StandardOpenOption.READ).use { channel ->
            ZipCompat.openZip(channel, apkFile.name).use { zip ->
                val dexEntries = zip.entries.toList().filter { !it.isDirectory && DEX_REGEX.matches(it.name) }
                val totalDex = dexEntries.size
                if (totalDex == 0) {
                    onProgress?.invoke(100)
                    return DexScanReport(0, 0, false, false, false, 0, emptyList(), isPartialScan = false, elapsedMs = 0L)
                }

                for ((idx, entry) in dexEntries.withIndex()) {
                    cancellationToken?.throwIfCancelled()
                    if (System.nanoTime() > deadlineNs) {
                        isPartial = true
                        break
                    }
                    val res = scanDexEntrySynchronously(zip, entry, channel, pkgBytes, cancellationToken, deadlineNs)
                    if (res != null) {
                        dexCount++
                        totalStrings += res.scannedStrings
                        aggMask = aggMask or res.mask
                        hardcodedPkgHits += res.hardcodedPkgHits
                        if (res.wasTruncated) {
                            isPartial = true
                            break
                        }
                    }
                    onProgress?.invoke((((idx + 1) * 100) / totalDex).coerceIn(1, 100))
                }
            }
        }

        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        return buildReport(dexCount, totalStrings, aggMask, hardcodedPkgHits, packageName, hasNativeLibs, isPartial, elapsedMs)
    }

    /**
     * Cancellable, bounded-parallel Stage B deep scanner reading directly from a File or
     * SeekableByteChannel with streaming 0..100% progress and soft time budget.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun scanAsync(
        apkFile: File,
        packageName: String,
        hasNativeLibs: Boolean = false,
        cancellationToken: CancellationToken? = null,
        softBudgetMs: Long = DEFAULT_SOFT_BUDGET_MS,
        dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(3),
        onProgress: ((Int) -> Unit)? = null
    ): DexScanReport {
        if (!apkFile.exists() || apkFile.length() < 22) {
            return DexScanReport(0, 0, false, false, false, 0, emptyList())
        }
        return scanAsyncChannel(
            channelOpener = { FileChannel.open(apkFile.toPath(), StandardOpenOption.READ) },
            displayName = apkFile.name,
            packageName = packageName,
            hasNativeLibs = hasNativeLibs,
            cancellationToken = cancellationToken,
            softBudgetMs = softBudgetMs,
            dispatcher = dispatcher,
            onProgress = onProgress
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun scanAsyncChannel(
        channelOpener: () -> SeekableByteChannel?,
        displayName: String,
        packageName: String,
        hasNativeLibs: Boolean = false,
        cancellationToken: CancellationToken? = null,
        softBudgetMs: Long = DEFAULT_SOFT_BUDGET_MS,
        dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(3),
        onProgress: ((Int) -> Unit)? = null
    ): DexScanReport = coroutineScope {
        val t0 = System.nanoTime()
        val deadlineNs = if (softBudgetMs > 0L) t0 + softBudgetMs * 1_000_000L else Long.MAX_VALUE
        val pkgBytes = packageName.toByteArray(Charsets.UTF_8)

        // Load DEX entry payloads under single ZipFile lock, then scan string pools in parallel
        val payloads = mutableListOf<ByteArray>()
        val channel = channelOpener()
            ?: return@coroutineScope DexScanReport(0, 0, false, false, false, 0, emptyList())

        channel.use { ch ->
            ZipCompat.openZip(ch, displayName).use { zip ->
                val dexEntries = zip.entries.toList().filter { !it.isDirectory && DEX_REGEX.matches(it.name) }
                for (entry in dexEntries) {
                    currentCoroutineContext().ensureActive()
                    cancellationToken?.throwIfCancelled()
                    if (System.nanoTime() > deadlineNs) {
                        val elapsed = (System.nanoTime() - t0) / 1_000_000L
                        return@coroutineScope buildReport(0, 0, 0, 0, packageName, hasNativeLibs, true, elapsed)
                    }
                    val bytes = runCatching {
                        zip.getInputStream(entry).use {
                            ZipSafety.readBytesBounded(it, MAX_DEX_BYTES, entry.compressedSize, cancellationToken)
                        }
                    }.getOrNull()
                    if (bytes != null) payloads.add(bytes)
                }
            }
        }

        val totalDex = payloads.size
        if (totalDex == 0) {
            onProgress?.invoke(100)
            return@coroutineScope DexScanReport(0, 0, false, false, false, 0, emptyList(), false, 0L)
        }

        val completedDex = AtomicInteger(0)
        val partialFlag = AtomicBoolean(false)
        val sem = Semaphore(3)

        val results = payloads.map { dexBytes ->
            async(dispatcher) {
                sem.withPermit {
                    currentCoroutineContext().ensureActive()
                    cancellationToken?.throwIfCancelled()
                    if (System.nanoTime() > deadlineNs) {
                        partialFlag.set(true)
                        return@withPermit null
                    }
                    val r = scanDexBytesZeroAlloc(dexBytes, pkgBytes, cancellationToken, deadlineNs)
                    if (r.wasTruncated) partialFlag.set(true)
                    val done = completedDex.incrementAndGet()
                    onProgress?.invoke(((done * 100) / totalDex).coerceIn(1, 100))
                    r
                }
            }
        }.awaitAll().filterNotNull()

        var totalStrings = 0
        var aggMask = 0
        var hardcodedPkgHits = 0
        for (r in results) {
            totalStrings += r.scannedStrings
            aggMask = aggMask or r.mask
            hardcodedPkgHits += r.hardcodedPkgHits
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        buildReport(
            dexCount = results.size,
            totalStrings = totalStrings,
            aggMask = aggMask,
            hardcodedPkgHits = hardcodedPkgHits,
            packageName = packageName,
            hasNativeLibs = hasNativeLibs,
            isPartial = partialFlag.get() || results.size < totalDex,
            elapsedMs = elapsedMs
        )
    }

    private fun scanDexEntrySynchronously(
        zip: org.apache.commons.compress.archivers.zip.ZipFile,
        entry: ZipArchiveEntry,
        channel: SeekableByteChannel,
        pkgBytes: ByteArray,
        cancellationToken: CancellationToken?,
        deadlineNs: Long
    ): SingleDexScanResult? {
        // Fast path for STORED DEX entries: read only header + string_ids + contiguous string-data block
        if (entry.method == java.util.zip.ZipEntry.STORED && entry.dataOffset > 0L && entry.size in 0x70..MAX_DEX_BYTES) {
            val baseOff = entry.dataOffset
            val header = readChannelSlice(channel, baseOff, 0x70)
            if (header != null && isDexMagic(header)) {
                val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val fileSize = buf.getInt(0x20)
                val stringIdsSize = buf.getInt(0x38)
                val stringIdsOff = buf.getInt(0x3C)
                if (fileSize > 0 && stringIdsSize > 0 && stringIdsOff > 0) {
                    val count = minOf(stringIdsSize, MAX_STRINGS_PER_DEX)
                    val maxLimit = minOf(entry.size.toInt(), fileSize)
                    if (stringIdsOff.toLong() + count.toLong() * 4L <= maxLimit.toLong()) {
                        val idsBytes = readChannelSlice(channel, baseOff + stringIdsOff, count * 4)
                        if (idsBytes != null) {
                            val idsBuf = ByteBuffer.wrap(idsBytes).order(ByteOrder.LITTLE_ENDIAN)
                            var minStrOff = Int.MAX_VALUE
                            var maxStrOff = 0
                            for (i in 0 until count) {
                                val off = idsBuf.getInt(i * 4)
                                if (off in 1 until maxLimit) {
                                    if (off < minStrOff) minStrOff = off
                                    if (off > maxStrOff) maxStrOff = off
                                }
                            }
                            if (minStrOff < maxLimit) {
                                val strRegionEnd = minOf(maxLimit, maxStrOff + 32768)
                                val strRegionSize = (strRegionEnd - minStrOff).coerceAtLeast(0)
                                val strRegion = readChannelSlice(channel, baseOff + minStrOff, strRegionSize)
                                if (strRegion != null) {
                                    return scanStringRegion(idsBuf, count, minStrOff, maxLimit, strRegion, pkgBytes, cancellationToken, deadlineNs)
                                }
                            }
                        }
                    }
                }
            }
        }
        val dexBytes = runCatching {
            zip.getInputStream(entry).use {
                ZipSafety.readBytesBounded(it, MAX_DEX_BYTES, entry.compressedSize, cancellationToken)
            }
        }.getOrNull() ?: return null
        return scanDexBytesZeroAlloc(dexBytes, pkgBytes, cancellationToken, deadlineNs)
    }

    private fun readChannelSlice(channel: SeekableByteChannel, offset: Long, len: Int): ByteArray? {
        if (len <= 0) return null
        val out = ByteArray(len)
        val bb = ByteBuffer.wrap(out)
        synchronized(channel) {
            channel.position(offset)
            while (bb.hasRemaining()) {
                val n = channel.read(bb)
                if (n <= 0) break
            }
        }
        return if (bb.position() == len) out else null
    }

    private fun isDexMagic(b: ByteArray): Boolean =
        b.size >= 0x70 &&
            b[0] == 'd'.code.toByte() &&
            b[1] == 'e'.code.toByte() &&
            b[2] == 'x'.code.toByte() &&
            b[3] == '\n'.code.toByte()

    private fun scanStringRegion(
        idsBuf: ByteBuffer,
        count: Int,
        regionBaseOff: Int,
        fileLimit: Int,
        regionBytes: ByteArray,
        pkgBytes: ByteArray,
        cancellationToken: CancellationToken?,
        deadlineNs: Long
    ): SingleDexScanResult {
        var mask = 0
        var hits = 0
        var scanned = 0
        var truncated = false
        for (i in 0 until count) {
            if ((i and 2047) == 0) {
                cancellationToken?.throwIfCancelled()
                if (System.nanoTime() > deadlineNs) {
                    truncated = true
                    break
                }
            }
            val strDataOff = idsBuf.getInt(i * 4)
            if (strDataOff < regionBaseOff || strDataOff >= fileLimit) continue
            val relOff = strDataOff - regionBaseOff
            if (relOff < 0 || relOff >= regionBytes.size) continue
            val slice = sliceMutf8Bounds(regionBytes, relOff, regionBytes.size) ?: continue
            val start = (slice ushr 32).toInt()
            val len = (slice and 0xFFFFFFFFL).toInt()
            scanned++
            mask = mask or SUBSTRING_AUTOMATON.scanSlice(regionBytes, start, len)
            if (matchesAnyExact(regionBytes, start, len, SIG_EXACT_BYTES)) mask = mask or CAT_SIG_METHOD
            if (matchesAnyExact(regionBytes, start, len, DIGEST_EXACT_BYTES)) mask = mask or CAT_DIGEST
            if (matchesPackagePrefix(regionBytes, start, len, pkgBytes)) hits++
        }
        return SingleDexScanResult(scanned, mask, hits, truncated)
    }

    private fun scanDexBytesZeroAlloc(
        dexBytes: ByteArray,
        pkgBytes: ByteArray,
        cancellationToken: CancellationToken?,
        deadlineNs: Long
    ): SingleDexScanResult {
        if (!isDexMagic(dexBytes)) return SingleDexScanResult(0, 0, 0, false)
        val buf = ByteBuffer.wrap(dexBytes).order(ByteOrder.LITTLE_ENDIAN)
        val fileSize = buf.getInt(0x20)
        val stringIdsSize = buf.getInt(0x38)
        val stringIdsOff = buf.getInt(0x3C)
        if (fileSize <= 0 || stringIdsSize <= 0 || stringIdsOff <= 0) return SingleDexScanResult(0, 0, 0, false)
        val maxLimit = minOf(dexBytes.size, fileSize)
        val count = minOf(stringIdsSize, MAX_STRINGS_PER_DEX)
        if (stringIdsOff.toLong() + count.toLong() * 4L > maxLimit.toLong()) return SingleDexScanResult(0, 0, 0, false)

        var mask = 0
        var hits = 0
        var scanned = 0
        var truncated = false
        for (i in 0 until count) {
            if ((i and 2047) == 0) {
                cancellationToken?.throwIfCancelled()
                if (System.nanoTime() > deadlineNs) {
                    truncated = true
                    break
                }
            }
            val strDataOff = buf.getInt(stringIdsOff + i * 4)
            if (strDataOff <= 0 || strDataOff >= maxLimit) continue
            val slice = sliceMutf8Bounds(dexBytes, strDataOff, maxLimit) ?: continue
            val start = (slice ushr 32).toInt()
            val len = (slice and 0xFFFFFFFFL).toInt()
            scanned++
            mask = mask or SUBSTRING_AUTOMATON.scanSlice(dexBytes, start, len)
            if (matchesAnyExact(dexBytes, start, len, SIG_EXACT_BYTES)) mask = mask or CAT_SIG_METHOD
            if (matchesAnyExact(dexBytes, start, len, DIGEST_EXACT_BYTES)) mask = mask or CAT_DIGEST
            if (matchesPackagePrefix(dexBytes, start, len, pkgBytes)) hits++
        }
        return SingleDexScanResult(scanned, mask, hits, truncated)
    }

    /**
     * Returns packed `(start shl 32) or len` pointing at raw null-terminated MUTF-8 bytes,
     * skipping the ULEB128 code-unit length prefix without allocating a String.
     */
    private fun sliceMutf8Bounds(bytes: ByteArray, offset: Int, limit: Int): Long? {
        var pos = offset
        var shift = 0
        var utf16Len = 0
        var bytesRead = 0
        while (pos < limit && bytesRead < 5) {
            val b = bytes[pos++].toInt() and 0xFF
            utf16Len = utf16Len or ((b and 0x7F) shl shift)
            bytesRead++
            if ((b and 0x80) == 0) break
            shift += 7
        }
        if (utf16Len <= 0 || utf16Len > 16384 || pos >= limit) return null
        val start = pos
        while (pos < limit && bytes[pos] != 0.toByte() && (pos - start) < 32768) {
            pos++
        }
        val len = pos - start
        if (len <= 0) return null
        return (start.toLong() shl 32) or (len.toLong() and 0xFFFFFFFFL)
    }

    /**
     * Kept for existing tests & direct inspection helpers.
     */
    internal inline fun scanDexStrings(dexBytes: ByteArray, visitor: (String) -> Unit) {
        if (!isDexMagic(dexBytes)) return
        val buf = ByteBuffer.wrap(dexBytes).order(ByteOrder.LITTLE_ENDIAN)
        val fileSize = buf.getInt(0x20)
        val stringIdsSize = buf.getInt(0x38)
        val stringIdsOff = buf.getInt(0x3C)
        if (fileSize <= 0 || stringIdsSize <= 0 || stringIdsOff <= 0) return
        val maxLimit = minOf(dexBytes.size, fileSize)
        val count = minOf(stringIdsSize, MAX_STRINGS_PER_DEX)
        if (stringIdsOff.toLong() + count.toLong() * 4L > maxLimit.toLong()) return

        for (i in 0 until count) {
            val strDataOff = buf.getInt(stringIdsOff + i * 4)
            if (strDataOff <= 0 || strDataOff >= maxLimit) continue
            val packed = sliceMutf8Bounds(dexBytes, strDataOff, maxLimit) ?: continue
            val start = (packed ushr 32).toInt()
            val len = (packed and 0xFFFFFFFFL).toInt()
            visitor(String(dexBytes, start, len, Charsets.UTF_8))
        }
    }

    private fun buildReport(
        dexCount: Int,
        totalStrings: Int,
        aggMask: Int,
        hardcodedPkgHits: Int,
        packageName: String,
        hasNativeLibs: Boolean,
        isPartial: Boolean,
        elapsedMs: Long
    ): DexScanReport {
        val hasFirebaseOrGms = (aggMask and (CAT_FIREBASE or CAT_GMS)) != 0
        val hasPlayIntegrityOrLicensing = (aggMask and (CAT_INTEGRITY or CAT_LICENSING)) != 0
        val hasSigMethod = (aggMask and CAT_SIG_METHOD) != 0
        val hasDigestCall = (aggMask and CAT_DIGEST) != 0

        val risks = mutableListOf<CloneRisk>()
        if (hasPlayIntegrityOrLicensing) {
            risks.add(
                CloneRisk(
                    title = "Play Integrity / App Licensing check",
                    level = RiskLevel.CRITICAL,
                    description = "This app checks Play Integrity or Play Store licensing. A re-signed copy may fail integrity tokens or refuse protected features.",
                    recommendation = "Expect login, banking, or DRM screens to reject cloned builds that lack the original Play Store signature."
                )
            )
        }
        if (hasFirebaseOrGms) {
            risks.add(
                CloneRisk(
                    title = "Google / Firebase / Push sign-in binding",
                    level = RiskLevel.HIGH,
                    description = "Google Sign-In, FCM push, and restricted Maps keys validate both package ID and signing certificate SHA-1.",
                    recommendation = "Core offline screens usually work, while Google login, push notifications, or cloud sync may fail."
                )
            )
        }
        if (hasSigMethod && hasDigestCall) {
            risks.add(
                CloneRisk(
                    title = "App verifies its own signing certificate",
                    level = RiskLevel.HIGH,
                    description = "The app inspects its own package signature and SHA digest at runtime.",
                    recommendation = "Re-signing changes the certificate fingerprint, so the app may warn or close if it enforces signature pinning."
                )
            )
        }
        if (hardcodedPkgHits > 0) {
            risks.add(
                CloneRisk(
                    title = "Hardcoded package names in code ($hardcodedPkgHits refs)",
                    level = RiskLevel.MEDIUM,
                    description = "Bytecode contains $hardcodedPkgHits literal reference(s) to '$packageName'. Code bytecode is kept untouched to keep runtime stability.",
                    recommendation = "Component registration is updated in manifest & XML; cross-app intents targeting the old package ID may still hit the original."
                )
            )
        }
        if (hasNativeLibs && hasSigMethod) {
            risks.add(
                CloneRisk(
                    title = "Native (.so) libraries + signature checks",
                    level = RiskLevel.MEDIUM,
                    description = "Native libraries sit alongside Java signature checks; native checks cannot be rewritten safely.",
                    recommendation = "Test the installed clone carefully after cloning."
                )
            )
        }
        if (isPartial) {
            risks.add(
                CloneRisk(
                    title = "Partial compatibility scan",
                    level = RiskLevel.LOW,
                    description = "Stopped after ${elapsedMs}ms time budget across large bytecode; partial signals are shown above.",
                    recommendation = "You can still clone immediately without waiting."
                )
            )
        }

        return DexScanReport(
            dexFilesScanned = dexCount,
            totalStringsScanned = totalStrings,
            hasFirebaseOrGms = hasFirebaseOrGms,
            hasPlayIntegrityOrLicensing = hasPlayIntegrityOrLicensing,
            hasSignatureSelfCheck = hasSigMethod && hasDigestCall,
            hardcodedPackageCount = hardcodedPkgHits,
            risks = risks,
            isPartialScan = isPartial,
            elapsedMs = elapsedMs
        )
    }
}
