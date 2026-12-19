package com.example.apkforge.engine

import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveOutputStream
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry

/**
 * Single-pass ZIP64-capable streaming APK writer built on Apache Commons Compress ZipArchiveOutputStream.
 *
 * Key properties:
 * - Bounded memory: streams payloads chunk-by-chunk; raw-copies untouched DEFLATED streams via
 *   addRawArchiveEntry() without decompressing/recompressing.
 * - Single-pass alignment: uses ZipArchiveEntry.setAlignment(4 or 16384) on STORED entries so
 *   resources.arsc (4B) and lib/ ** / *.so (16KB) are aligned in the exact same pass as assembly.
 * - ZIP64 capable (Zip64Mode.AsNeeded) for >4GB archives or >65,535 entries.
 * - Enforces ZipSafety entry limits and cooperative CancellationToken.
 */
class StreamingApkWriter(
    private val outputFile: File,
    private val enable16KbSoAlignment: Boolean = true,
    private val cancellationToken: CancellationToken? = null
) : Closeable {

    companion object {
        const val ALIGNMENT_4B = 4
        const val ALIGNMENT_16KB = 16384
        // Deterministic UTC timestamp: 2022-01-01T00:00:00Z
        const val DETERMINISTIC_EPOCH_MS = 1_640_995_200_000L
    }

    private val zos: ZipArchiveOutputStream
    private var entryCount = 0
    private var totalUncompressedBytes = 0L
    private var storedCount = 0
    private var aligned16kCount = 0
    private var aligned4bCount = 0
    private var finished = false

    init {
        outputFile.parentFile?.mkdirs()
        zos = ZipArchiveOutputStream(outputFile).apply {
            setUseZip64(Zip64Mode.AsNeeded)
            setLevel(Deflater.DEFAULT_COMPRESSION)
            setEncoding("UTF-8")
            setUseLanguageEncodingFlag(true)
        }
    }

    data class WriteSummary(
        val totalEntries: Int,
        val storedEntries: Int,
        val aligned16kEntries: Int,
        val aligned4bEntries: Int,
        val totalUncompressedBytes: Long,
        val outputSizeBytes: Long
    )

    fun writeBytesEntry(
        entryName: String,
        bytes: ByteArray,
        forceStored: Boolean? = null
    ) {
        cancellationToken?.throwIfCancelled()
        val safeName = ZipSafety.validateEntryName(entryName)
        ZipSafety.checkEntryLimits(
            entryIndex = entryCount,
            entryName = safeName,
            declaredUncompressedSize = bytes.size.toLong(),
            compressedSize = bytes.size.toLong(),
            runningTotalUncompressed = totalUncompressedBytes
        )

        val shouldStore = forceStored ?: defaultShouldStore(safeName)
        val entry = ZipArchiveEntry(safeName).apply {
            time = DETERMINISTIC_EPOCH_MS
            if (shouldStore) {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = bytes.size.toLong()
                crc = CRC32().apply { update(bytes) }.value
                setAlignment(resolveAlignment(safeName, isStored = true))
            } else {
                method = ZipEntry.DEFLATED
            }
        }

        recordStats(safeName, shouldStore, bytes.size.toLong())
        putEntryCompat(entry)
        zos.write(bytes)
        zos.closeArchiveEntry()
    }

    @Suppress("UNCHECKED_CAST")
    private fun putEntryCompat(entry: ZipArchiveEntry) {
        // Invoke via ArchiveOutputStream.putArchiveEntry(ArchiveEntry) so bytecode stays compatible
        // with both commons-compress 1.26+ and older AOSP/Robolectric bootclasspath jars.
        (zos as ArchiveOutputStream<ArchiveEntry>).putArchiveEntry(entry)
    }

    /**
     * Copies an existing entry from an Apache ZipFile in streaming fashion:
     * - DEFLATED entries (that are NOT resources.arsc or converted .so) are copied as raw compressed
     *   bitstreams via addRawArchiveEntry (zero CPU recompression!).
     * - resources.arsc (if previously DEFLATED) is automatically converted to STORED + 4B aligned.
     * - Native .so libs retain/convert to STORED + 16KB aligned when enable16KbSoAlignment is true
     *   (or kept STORED if source was STORED).
     */
    fun copyFromZip(
        sourceZip: ApacheZipFile,
        sourceEntry: ZipArchiveEntry,
        targetName: String = sourceEntry.name,
        forceStoredForSo: Boolean = false
    ) {
        cancellationToken?.throwIfCancelled()
        val safeName = ZipSafety.validateEntryName(targetName)
        val declaredSize = sourceEntry.size.coerceAtLeast(0L)
        val declaredCompSize = sourceEntry.compressedSize.coerceAtLeast(-1L)

        ZipSafety.checkEntryLimits(
            entryIndex = entryCount,
            entryName = safeName,
            declaredUncompressedSize = declaredSize,
            compressedSize = declaredCompSize,
            runningTotalUncompressed = totalUncompressedBytes
        )

        val isArsc = safeName == "resources.arsc"
        val isNativeLib = isNativeSo(safeName)
        val sourceIsStored = sourceEntry.method == ZipEntry.STORED

        // Case 1: resources.arsc was deflated in source -> decompress & write STORED 4B aligned
        if (isArsc && !sourceIsStored) {
            val arscBytes = sourceZip.getInputStream(sourceEntry).use {
                ZipSafety.readBytesBounded(
                    input = it,
                    maxBytes = ZipSafety.MAX_ENTRY_UNCOMPRESSED_BYTES,
                    compressedSize = declaredCompSize,
                    cancellationToken = cancellationToken
                )
            }
            writeBytesEntry(safeName, arscBytes, forceStored = true)
            return
        }

        // Case 2: .so requested to convert to STORED for 16KB ZIP alignment
        if (isNativeLib && !sourceIsStored && forceStoredForSo) {
            sourceZip.getInputStream(sourceEntry).use { inStream ->
                writeStreamEntry(
                    entryName = safeName,
                    inputStream = inStream,
                    stored = true,
                    knownSize = sourceEntry.size,
                    knownCrc = sourceEntry.crc,
                    compressedSizeHint = declaredCompSize
                )
            }
            return
        }

        // Case 3: untouched DEFLATED entry with known compressed size & CRC -> raw bitstream copy!
        if (!sourceIsStored && sourceEntry.compressedSize >= 0 && sourceEntry.size >= 0 && sourceEntry.crc >= 0) {
            val outEntry = ZipArchiveEntry(safeName).apply {
                method = ZipEntry.DEFLATED
                size = sourceEntry.size
                compressedSize = sourceEntry.compressedSize
                crc = sourceEntry.crc
                time = DETERMINISTIC_EPOCH_MS
            }
            recordStats(safeName, isStored = false, uncompressedBytes = declaredSize)
            sourceZip.getRawInputStream(sourceEntry).use { rawStream ->
                zos.addRawArchiveEntry(outEntry, rawStream)
            }
            return
        }

        // Case 4: STORED entry (or fallback stream) -> stream directly into STORED entry with alignment!
        val outMethod = if (sourceIsStored) ZipEntry.STORED else ZipEntry.DEFLATED
        if (outMethod == ZipEntry.STORED && sourceEntry.size >= 0 && sourceEntry.crc >= 0) {
            val outEntry = ZipArchiveEntry(safeName).apply {
                method = ZipEntry.STORED
                size = sourceEntry.size
                compressedSize = sourceEntry.size
                crc = sourceEntry.crc
                time = DETERMINISTIC_EPOCH_MS
                setAlignment(resolveAlignment(safeName, isStored = true))
            }
            recordStats(safeName, isStored = true, uncompressedBytes = sourceEntry.size)
            putEntryCompat(outEntry)
            sourceZip.getInputStream(sourceEntry).use { inStream ->
                ZipSafety.copyBounded(
                    input = inStream,
                    output = zos,
                    maxBytes = ZipSafety.MAX_ENTRY_UNCOMPRESSED_BYTES,
                    compressedSize = declaredCompSize,
                    cancellationToken = cancellationToken
                )
            }
            zos.closeArchiveEntry()
        } else {
            sourceZip.getInputStream(sourceEntry).use { inStream ->
                writeStreamEntry(
                    entryName = safeName,
                    inputStream = inStream,
                    stored = outMethod == ZipEntry.STORED,
                    knownSize = sourceEntry.size,
                    knownCrc = sourceEntry.crc,
                    compressedSizeHint = declaredCompSize
                )
            }
        }
    }

    fun writeStreamEntry(
        entryName: String,
        inputStream: InputStream,
        stored: Boolean = defaultShouldStore(entryName),
        knownSize: Long = -1L,
        knownCrc: Long = -1L,
        compressedSizeHint: Long = -1L
    ) {
        cancellationToken?.throwIfCancelled()
        val safeName = ZipSafety.validateEntryName(entryName)
        ZipSafety.checkEntryLimits(
            entryIndex = entryCount,
            entryName = safeName,
            declaredUncompressedSize = knownSize.coerceAtLeast(0L),
            compressedSize = compressedSizeHint,
            runningTotalUncompressed = totalUncompressedBytes
        )

        val entry = ZipArchiveEntry(safeName).apply {
            time = DETERMINISTIC_EPOCH_MS
            if (stored) {
                method = ZipEntry.STORED
                if (knownSize >= 0) {
                    size = knownSize
                    compressedSize = knownSize
                }
                if (knownCrc >= 0) {
                    crc = knownCrc
                }
                setAlignment(resolveAlignment(safeName, isStored = true))
            } else {
                method = ZipEntry.DEFLATED
            }
        }

        putEntryCompat(entry)
        val written = ZipSafety.copyBounded(
            input = inputStream,
            output = zos,
            maxBytes = (ZipSafety.MAX_TOTAL_UNCOMPRESSED_BYTES - totalUncompressedBytes)
                .coerceAtMost(ZipSafety.MAX_ENTRY_UNCOMPRESSED_BYTES),
            compressedSize = compressedSizeHint,
            cancellationToken = cancellationToken
        )
        zos.closeArchiveEntry()
        recordStats(safeName, stored, written)
    }

    fun finish(): WriteSummary {
        if (!finished) {
            finished = true
            zos.finish()
            zos.close()
        }
        return WriteSummary(
            totalEntries = entryCount,
            storedEntries = storedCount,
            aligned16kEntries = aligned16kCount,
            aligned4bEntries = aligned4bCount,
            totalUncompressedBytes = totalUncompressedBytes,
            outputSizeBytes = outputFile.length()
        )
    }

    override fun close() {
        if (!finished) {
            finished = true
            runCatching { zos.close() }
        }
    }

    private fun resolveAlignment(entryName: String, isStored: Boolean): Int {
        if (!isStored) return 0
        return if (isNativeSo(entryName) && enable16KbSoAlignment) {
            ALIGNMENT_16KB
        } else {
            ALIGNMENT_4B
        }
    }

    private fun recordStats(entryName: String, isStored: Boolean, uncompressedBytes: Long) {
        entryCount++
        totalUncompressedBytes += uncompressedBytes
        if (isStored) {
            storedCount++
            if (isNativeSo(entryName) && enable16KbSoAlignment) {
                aligned16kCount++
            } else {
                aligned4bCount++
            }
        }
    }

    private fun defaultShouldStore(name: String): Boolean {
        return name == "resources.arsc" || isNativeSo(name)
    }

    private fun isNativeSo(name: String): Boolean {
        return name.startsWith("lib/") && name.endsWith(".so")
    }
}
