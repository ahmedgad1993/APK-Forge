package com.example.apkforge.engine

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Parses ELF32 / ELF64 headers and PT_LOAD program segments of native .so libraries
 * using only the leading header bytes (bounded memory) to determine true Android 16KB
 * ELF segment alignment (p_align >= 0x4000), independent of ZIP entry offset alignment.
 */
object ElfAlignmentInspector {

    const val PAGE_SIZE_16KB = 16_384L // 0x4000
    private const val PT_LOAD = 1
    private const val MAX_HEADER_READ_BYTES = 262_144 // 256 KB covers any ELF program header table

    data class ElfAuditResult(
        val isValidElf: Boolean,
        val is64Bit: Boolean = false,
        val isLittleEndian: Boolean = true,
        val loadSegmentCount: Int = 0,
        val minLoadAlign: Long = 0L,
        val maxLoadAlign: Long = 0L,
        val is16KbElfAligned: Boolean = false,
        val diagnostics: String = ""
    )

    fun inspect(inputStream: InputStream): ElfAuditResult {
        val headerBuf = readPrefix(inputStream, MAX_HEADER_READ_BYTES)
        return inspectBytes(headerBuf)
    }

    fun inspectBytes(bytes: ByteArray): ElfAuditResult {
        if (bytes.size < 52) {
            return ElfAuditResult(isValidElf = false, diagnostics = "Too small for ELF header (${bytes.size} bytes)")
        }
        if (bytes[0] != 0x7F.toByte() ||
            bytes[1] != 'E'.code.toByte() ||
            bytes[2] != 'L'.code.toByte() ||
            bytes[3] != 'F'.code.toByte()
        ) {
            return ElfAuditResult(isValidElf = false, diagnostics = "Missing ELF magic bytes")
        }

        val eiClass = bytes[4].toInt() and 0xFF
        val eiData = bytes[5].toInt() and 0xFF
        val is64Bit = when (eiClass) {
            1 -> false
            2 -> true
            else -> return ElfAuditResult(isValidElf = false, diagnostics = "Unknown ELF class $eiClass")
        }
        val isLittleEndian = when (eiData) {
            1 -> true
            2 -> false
            else -> return ElfAuditResult(isValidElf = false, diagnostics = "Unknown ELF endianness $eiData")
        }

        val order = if (isLittleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val buf = ByteBuffer.wrap(bytes).order(order)

        val ePhOff: Long
        val ePhEntSize: Int
        val ePhNum: Int

        if (is64Bit) {
            if (bytes.size < 64) {
                return ElfAuditResult(isValidElf = false, is64Bit = true, diagnostics = "Truncated ELF64 header")
            }
            ePhOff = buf.getLong(32)
            ePhEntSize = buf.getShort(54).toInt() and 0xFFFF
            ePhNum = buf.getShort(56).toInt() and 0xFFFF
        } else {
            ePhOff = buf.getInt(28).toLong() and 0xFFFFFFFFL
            ePhEntSize = buf.getShort(42).toInt() and 0xFFFF
            ePhNum = buf.getShort(44).toInt() and 0xFFFF
        }

        val minEntSize = if (is64Bit) 56 else 32
        if (ePhOff < 0 || ePhNum <= 0 || ePhEntSize < minEntSize) {
            return ElfAuditResult(
                isValidElf = true,
                is64Bit = is64Bit,
                isLittleEndian = isLittleEndian,
                is16KbElfAligned = false,
                diagnostics = "Invalid or empty ELF program headers (phoff=$ePhOff, num=$ePhNum)"
            )
        }

        var loadCount = 0
        var minAlign = Long.MAX_VALUE
        var maxAlign = 0L

        for (i in 0 until ePhNum) {
            val phOffsetLong = ePhOff + i.toLong() * ePhEntSize
            if (phOffsetLong + minEntSize > bytes.size) {
                return ElfAuditResult(
                    isValidElf = true,
                    is64Bit = is64Bit,
                    isLittleEndian = isLittleEndian,
                    loadSegmentCount = loadCount,
                    minLoadAlign = if (loadCount > 0) minAlign else 0L,
                    maxLoadAlign = maxAlign,
                    is16KbElfAligned = false,
                    diagnostics = "ELF program header #$i beyond inspected prefix (${bytes.size} bytes)"
                )
            }
            val off = phOffsetLong.toInt()
            val pType = buf.getInt(off)
            if (pType == PT_LOAD) {
                loadCount++
                val pAlign = if (is64Bit) {
                    buf.getLong(off + 48)
                } else {
                    buf.getInt(off + 28).toLong() and 0xFFFFFFFFL
                }
                if (pAlign < minAlign) minAlign = pAlign
                if (pAlign > maxAlign) maxAlign = pAlign
            }
        }

        if (loadCount == 0) {
            return ElfAuditResult(
                isValidElf = true,
                is64Bit = is64Bit,
                isLittleEndian = isLittleEndian,
                is16KbElfAligned = false,
                diagnostics = "ELF contains zero PT_LOAD segments"
            )
        }

        val aligned16k = minAlign >= PAGE_SIZE_16KB
        val archLabel = if (is64Bit) "ELF64" else "ELF32"
        val alignLabel = if (aligned16k) "16KB-aligned" else "NOT 16KB-aligned (p_align=0x${minAlign.toString(16)})"
        return ElfAuditResult(
            isValidElf = true,
            is64Bit = is64Bit,
            isLittleEndian = isLittleEndian,
            loadSegmentCount = loadCount,
            minLoadAlign = minAlign,
            maxLoadAlign = maxAlign,
            is16KbElfAligned = aligned16k,
            diagnostics = "$archLabel: $loadCount PT_LOAD segments, $alignLabel"
        )
    }

    private fun readPrefix(input: InputStream, maxBytes: Int): ByteArray {
        val baos = ByteArrayOutputStream(minOf(8192, maxBytes))
        val chunk = ByteArray(4096)
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(chunk, 0, minOf(chunk.size, remaining))
            if (read == -1) break
            baos.write(chunk, 0, read)
            remaining -= read
        }
        return baos.toByteArray()
    }
}
