package com.example.apkforge.engine

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cooperative cancellation interface usable from pure-JVM engine code as well as Android WorkManager/Services.
 */
interface CancellationToken {
    val isCancelled: Boolean
    fun throwIfCancelled() {
        if (isCancelled) throw CancellationException("Operation cancelled by user")
    }
}

class AtomicCancellationToken : CancellationToken {
    private val cancelled = AtomicBoolean(false)

    override val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        cancelled.set(true)
    }
}

class ZipSafetyException(message: String) : IOException(message)

/**
 * Security & resource-exhaustion guards for untrusted APK/APKS/APKM/XAPK/ZIP archives:
 * - Zip-Slip path traversal rejection
 * - Zip-bomb entry count, per-entry byte, total byte, and compression ratio caps
 * - Cooperative cancellation during bounded streaming copies
 */
object ZipSafety {
    const val MAX_ENTRY_COUNT = 50_000
    const val MAX_ENTRY_UNCOMPRESSED_BYTES = 1_500_000_000L // 1.5 GB per single entry
    const val MAX_TOTAL_UNCOMPRESSED_BYTES = 4_000_000_000L // 4.0 GB total archive payload
    const val MAX_COMPRESSION_RATIO = 200L
    const val RATIO_CHECK_MIN_BYTES = 10L * 1024L * 1024L // Check extreme ratios once output > 10 MB

    fun validateEntryName(rawName: String): String {
        if (rawName.isBlank()) {
            throw ZipSafetyException("Archive entry has blank name")
        }
        if (rawName.indexOf('\u0000') >= 0) {
            throw ZipSafetyException("Archive entry contains null byte: $rawName")
        }
        val normalized = rawName.replace('\\', '/')
        if (normalized.startsWith("/") || (normalized.length >= 2 && normalized[1] == ':')) {
            throw ZipSafetyException("Unsafe absolute path in archive entry: $rawName")
        }
        val segments = normalized.split('/')
        for (seg in segments) {
            if (seg == "..") {
                throw ZipSafetyException("Zip-Slip traversal detected in archive entry: $rawName")
            }
        }
        return normalized
    }

    fun resolveSafeEntryPath(destDir: File, entryName: String): File {
        val safeRelative = validateEntryName(entryName)
        val canonicalRoot = destDir.canonicalFile
        val target = File(canonicalRoot, safeRelative).canonicalFile
        val rootPrefix = canonicalRoot.path + File.separator
        if (target.path != canonicalRoot.path && !target.path.startsWith(rootPrefix)) {
            throw ZipSafetyException("Canonical path escapes destination directory: $entryName")
        }
        return target
    }

    fun checkEntryLimits(
        entryIndex: Int,
        entryName: String,
        declaredUncompressedSize: Long,
        compressedSize: Long,
        runningTotalUncompressed: Long
    ) {
        if (entryIndex >= MAX_ENTRY_COUNT) {
            throw ZipSafetyException("Archive exceeds maximum entry count ($MAX_ENTRY_COUNT)")
        }
        validateEntryName(entryName)
        if (declaredUncompressedSize > MAX_ENTRY_UNCOMPRESSED_BYTES) {
            throw ZipSafetyException(
                "Entry '$entryName' exceeds max uncompressed size ($declaredUncompressedSize bytes)"
            )
        }
        if (declaredUncompressedSize > RATIO_CHECK_MIN_BYTES && compressedSize > 0) {
            val ratio = declaredUncompressedSize / compressedSize
            if (ratio > MAX_COMPRESSION_RATIO) {
                throw ZipSafetyException(
                    "Suspicious compression ratio (${ratio}x) on '$entryName'"
                )
            }
        }
        if (declaredUncompressedSize > 0 &&
            runningTotalUncompressed + declaredUncompressedSize > MAX_TOTAL_UNCOMPRESSED_BYTES
        ) {
            throw ZipSafetyException("Total extracted bytes exceed safety cap ($MAX_TOTAL_UNCOMPRESSED_BYTES bytes)")
        }
    }

    fun copyBounded(
        input: InputStream,
        output: OutputStream,
        maxBytes: Long = MAX_ENTRY_UNCOMPRESSED_BYTES,
        compressedSize: Long = -1L,
        cancellationToken: CancellationToken? = null,
        onBytesCopied: ((Long) -> Unit)? = null
    ): Long {
        val buffer = ByteArray(65536)
        var totalRead = 0L
        while (true) {
            cancellationToken?.throwIfCancelled()
            val read = input.read(buffer)
            if (read == -1) break
            totalRead += read
            if (totalRead > maxBytes) {
                throw ZipSafetyException("Decompressed stream exceeded limit of $maxBytes bytes")
            }
            if (totalRead > RATIO_CHECK_MIN_BYTES && compressedSize > 0) {
                val ratio = totalRead / compressedSize
                if (ratio > MAX_COMPRESSION_RATIO) {
                    throw ZipSafetyException("Zip-bomb detected: expansion ratio ${ratio}x exceeds limit")
                }
            }
            output.write(buffer, 0, read)
            onBytesCopied?.invoke(totalRead)
        }
        return totalRead
    }

    fun readBytesBounded(
        input: InputStream,
        maxBytes: Long = 64L * 1024L * 1024L,
        compressedSize: Long = -1L,
        cancellationToken: CancellationToken? = null
    ): ByteArray {
        val baos = java.io.ByteArrayOutputStream()
        copyBounded(
            input = input,
            output = baos,
            maxBytes = maxBytes,
            compressedSize = compressedSize,
            cancellationToken = cancellationToken
        )
        return baos.toByteArray()
    }
}
