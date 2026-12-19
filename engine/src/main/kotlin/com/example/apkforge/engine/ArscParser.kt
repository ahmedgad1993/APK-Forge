package com.example.apkforge.engine

import com.reandroid.arsc.chunk.TableBlock
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Resource Table (resources.arsc) resolver.
 * Uses a fast, zero-allocation lazy raw ResTable walker for Stage A inspection (handling sparse,
 * offset16, compact AAPT2 entries, UTF-8/UTF-16 string pools, and default-locale priority)
 * without instantiating a full ARSCLib TableBlock object tree.
 */
object ArscParser {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201
    private const val UTF8_FLAG = 1 shl 8

    private const val FLAG_SPARSE = 0x01
    private const val FLAG_OFFSET16 = 0x02
    private const val ENTRY_FLAG_COMPLEX = 0x0001
    private const val ENTRY_FLAG_COMPACT = 0x0008

    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_STRING = 0x03

    fun isValidArscTable(arscBytes: ByteArray?): Boolean {
        if (arscBytes == null || arscBytes.size < 12) return false
        return runCatching {
            val type = ((arscBytes[1].toInt() and 0xFF) shl 8) or (arscBytes[0].toInt() and 0xFF)
            type == RES_TABLE_TYPE && TableBlock.isResTableBlock(ByteArrayInputStream(arscBytes))
        }.getOrDefault(false)
    }

    fun resolveStringResource(arscBytes: ByteArray?, resId: Int): String? {
        if (arscBytes == null || arscBytes.size < 12) return null
        val targetPkgId = (resId ushr 24) and 0xFF
        val targetTypeId = (resId ushr 16) and 0xFF
        if (targetPkgId == 0 || targetTypeId == 0) return null
        return resolveRawTableString(arscBytes, resId)
    }

    fun resolveFileResourcePaths(arscBytes: ByteArray?, resId: Int): List<String> {
        if (arscBytes == null || arscBytes.size < 12 || resId == 0) return emptyList()
        val visited = HashSet<Int>(4)
        val results = LinkedHashSet<String>(8)
        val ctx = parseGlobalPoolBounds(arscBytes) ?: return emptyList()

        fun walk(id: Int, depth: Int) {
            if (depth > 4 || !visited.add(id)) return
            val matches = resolveAllRawValues(arscBytes, id, ctx)
            for (v in matches) {
                when (v.dataType) {
                    TYPE_STRING -> {
                        val s = decodeSinglePoolString(arscBytes, ctx, v.data)
                        if (!s.isNullOrBlank() &&
                            (s.startsWith("res/") || s.endsWith(".xml") || s.endsWith(".png") || s.endsWith(".webp"))
                        ) {
                            results.add(s)
                        }
                    }
                    TYPE_REFERENCE -> {
                        if (v.data != 0) walk(v.data, depth + 1)
                    }
                }
            }
        }
        walk(resId, 0)
        return results.toList()
    }

    private data class PoolMeta(
        val chunkStart: Int,
        val chunkEnd: Int,
        val stringCount: Int,
        val isUtf8: Boolean,
        val offsetsStart: Int,
        val stringsAbsStart: Int,
        val rootHeaderSize: Int,
        val rootEnd: Int
    )

    private data class RawResValue(
        val dataType: Int,
        val data: Int,
        val isDefaultLang: Boolean
    )

    private fun parseGlobalPoolBounds(arscBytes: ByteArray): PoolMeta? {
        if (arscBytes.size < 12) return null
        val buf = ByteBuffer.wrap(arscBytes).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = buf.short.toInt() and 0xFFFF
        val rootHeaderSize = buf.short.toInt() and 0xFFFF
        val rootSize = buf.int
        if (rootType != RES_TABLE_TYPE || rootHeaderSize < 12) return null
        val rootEnd = arscBytes.size.coerceAtMost(rootSize)
        var pos = rootHeaderSize
        while (pos + 8 <= rootEnd) {
            buf.position(pos)
            val chunkType = buf.short.toInt() and 0xFFFF
            buf.short
            val chunkSize = buf.int
            if (chunkSize < 8 || pos + chunkSize > rootEnd) break
            if (chunkType == RES_STRING_POOL_TYPE) {
                if (pos + 28 > rootEnd) return null
                buf.position(pos + 8)
                val stringCount = buf.int
                buf.int
                val flags = buf.int
                val stringsStart = buf.int
                buf.int
                if (stringCount <= 0 || stringCount > 1_000_000) return null
                return PoolMeta(
                    chunkStart = pos,
                    chunkEnd = pos + chunkSize,
                    stringCount = stringCount,
                    isUtf8 = (flags and UTF8_FLAG) != 0,
                    offsetsStart = pos + 28,
                    stringsAbsStart = pos + stringsStart,
                    rootHeaderSize = rootHeaderSize,
                    rootEnd = rootEnd
                )
            }
            pos += chunkSize
        }
        return null
    }

    private fun resolveRawTableString(arscBytes: ByteArray, resId: Int): String? {
        val ctx = parseGlobalPoolBounds(arscBytes) ?: return null
        val visited = HashSet<Int>(4)
        var curId = resId
        repeat(4) {
            if (!visited.add(curId)) return null
            val values = resolveAllRawValues(arscBytes, curId, ctx)
            val defaultStr = values.firstOrNull { it.isDefaultLang && it.dataType == TYPE_STRING }
                ?.let { decodeSinglePoolString(arscBytes, ctx, it.data) }
                ?.takeIf { it.isNotBlank() }
            if (defaultStr != null) return defaultStr

            val anyStr = values.firstOrNull { it.dataType == TYPE_STRING }
                ?.let { decodeSinglePoolString(arscBytes, ctx, it.data) }
                ?.takeIf { it.isNotBlank() }
            if (anyStr != null) return anyStr

            val ref = values.firstOrNull { it.dataType == TYPE_REFERENCE && it.data != 0 } ?: return null
            curId = ref.data
        }
        return null
    }

    private fun resolveAllRawValues(
        arscBytes: ByteArray,
        resId: Int,
        ctx: PoolMeta
    ): List<RawResValue> {
        val targetPkgId = (resId ushr 24) and 0xFF
        val targetTypeId = (resId ushr 16) and 0xFF
        val targetEntryIdx = resId and 0xFFFF
        if (targetPkgId == 0 || targetTypeId == 0) return emptyList()

        val buf = ByteBuffer.wrap(arscBytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = mutableListOf<RawResValue>()
        var pos = ctx.rootHeaderSize

        while (pos + 8 <= ctx.rootEnd) {
            buf.position(pos)
            val chunkType = buf.short.toInt() and 0xFFFF
            val chunkHeaderSize = buf.short.toInt() and 0xFFFF
            val chunkSize = buf.int
            if (chunkSize < 8 || pos + chunkSize > ctx.rootEnd) break

            if (chunkType == RES_TABLE_PACKAGE_TYPE) {
                val pkgId = buf.int
                if (pkgId == targetPkgId) {
                    var tPos = pos + chunkHeaderSize
                    val pkgEnd = (pos + chunkSize).coerceAtMost(ctx.rootEnd)
                    while (tPos + 8 <= pkgEnd) {
                        buf.position(tPos)
                        val tType = buf.short.toInt() and 0xFFFF
                        val tHdr = buf.short.toInt() and 0xFFFF
                        val tSize = buf.int
                        if (tSize < 8 || tPos + tSize > pkgEnd) break

                        if (tType == RES_TABLE_TYPE_TYPE && tPos + 20 <= tPos + tSize) {
                            val typeId = buf.get().toInt() and 0xFF
                            val typeFlags = buf.get().toInt() and 0xFF
                            buf.short
                            val entryCount = buf.int
                            val entriesStart = buf.int
                            if (typeId == targetTypeId && entryCount > 0) {
                                // Check ResTable_config language at tPos + 24 (4 bytes configSize + mcc/mnc = offset 28)
                                val lang0 = if (tPos + 30 <= tPos + tSize) arscBytes[tPos + 28].toInt() else 0
                                val lang1 = if (tPos + 30 <= tPos + tSize) arscBytes[tPos + 29].toInt() else 0
                                val isDefaultLang = (lang0 == 0 && lang1 == 0)

                                val entryRelOffset = lookupEntryOffset(
                                    buf = buf,
                                    offsetsBase = tPos + tHdr,
                                    typeEnd = tPos + tSize,
                                    entryCount = entryCount,
                                    typeFlags = typeFlags,
                                    targetEntryIdx = targetEntryIdx
                                )
                                if (entryRelOffset >= 0) {
                                    val absEntry = tPos + entriesStart + entryRelOffset
                                    readEntryValue(buf, absEntry, tPos + tSize, isDefaultLang)?.let {
                                        out.add(it)
                                    }
                                }
                            }
                        }
                        tPos += tSize
                    }
                }
            }
            pos += chunkSize
        }
        return out
    }

    private fun lookupEntryOffset(
        buf: ByteBuffer,
        offsetsBase: Int,
        typeEnd: Int,
        entryCount: Int,
        typeFlags: Int,
        targetEntryIdx: Int
    ): Int {
        if ((typeFlags and FLAG_SPARSE) != 0) {
            var lo = 0
            var hi = entryCount - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val pos = offsetsBase + mid * 4
                if (pos + 4 > typeEnd) return -1
                val idx = buf.getShort(pos).toInt() and 0xFFFF
                when {
                    idx < targetEntryIdx -> lo = mid + 1
                    idx > targetEntryIdx -> hi = mid - 1
                    else -> {
                        val off16 = buf.getShort(pos + 2).toInt() and 0xFFFF
                        return if (off16 == 0xFFFF) -1 else off16 * 4
                    }
                }
            }
            return -1
        }

        if (targetEntryIdx >= entryCount) return -1
        return if ((typeFlags and FLAG_OFFSET16) != 0) {
            val pos = offsetsBase + targetEntryIdx * 2
            if (pos + 2 > typeEnd) return -1
            val off16 = buf.getShort(pos).toInt() and 0xFFFF
            if (off16 == 0xFFFF) -1 else off16 * 4
        } else {
            val pos = offsetsBase + targetEntryIdx * 4
            if (pos + 4 > typeEnd) return -1
            buf.getInt(pos)
        }
    }

    private fun readEntryValue(
        buf: ByteBuffer,
        absEntry: Int,
        typeEnd: Int,
        isDefaultLang: Boolean
    ): RawResValue? {
        if (absEntry + 8 > typeEnd) return null
        val firstShort = buf.getShort(absEntry).toInt() and 0xFFFF
        val eFlags = buf.getShort(absEntry + 2).toInt() and 0xFFFF
        return if ((eFlags and ENTRY_FLAG_COMPACT) != 0) {
            if ((eFlags and ENTRY_FLAG_COMPLEX) != 0) return null
            val dataType = (eFlags ushr 8) and 0xFF
            val data = buf.getInt(absEntry + 4)
            RawResValue(dataType, data, isDefaultLang)
        } else {
            val eSize = firstShort
            if ((eFlags and ENTRY_FLAG_COMPLEX) != 0) return null
            if (eSize < 8 || absEntry + eSize + 8 > typeEnd) return null
            val vDataType = buf.get(absEntry + eSize + 3).toInt() and 0xFF
            val vData = buf.getInt(absEntry + eSize + 4)
            RawResValue(vDataType, vData, isDefaultLang)
        }
    }

    private fun decodeSinglePoolString(bytes: ByteArray, ctx: PoolMeta, index: Int): String? {
        if (index !in 0 until ctx.stringCount) return null
        val offPos = ctx.offsetsStart + index * 4
        if (offPos + 4 > ctx.chunkEnd) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val relOff = buf.getInt(offPos)
        val offset = ctx.stringsAbsStart + relOff
        if (offset < 0 || offset >= ctx.chunkEnd) return null
        buf.position(offset)
        return if (ctx.isUtf8) {
            var charLen = buf.get().toInt() and 0xFF
            if ((charLen and 0x80) != 0 && buf.position() < ctx.chunkEnd) {
                charLen = ((charLen and 0x7F) shl 8) or (buf.get().toInt() and 0xFF)
            }
            if (buf.position() >= ctx.chunkEnd) return null
            var byteLen = buf.get().toInt() and 0xFF
            if ((byteLen and 0x80) != 0 && buf.position() < ctx.chunkEnd) {
                byteLen = ((byteLen and 0x7F) shl 8) or (buf.get().toInt() and 0xFF)
            }
            if (byteLen < 0 || buf.position() + byteLen > ctx.chunkEnd) return null
            val strBytes = ByteArray(byteLen)
            buf.get(strBytes)
            String(strBytes, Charsets.UTF_8)
        } else {
            if (buf.position() + 2 > ctx.chunkEnd) return null
            var len = buf.short.toInt() and 0xFFFF
            if ((len and 0x8000) != 0 && buf.position() + 2 <= ctx.chunkEnd) {
                len = ((len and 0x7FFF) shl 16) or (buf.short.toInt() and 0xFFFF)
            }
            if (len < 0 || buf.position() + len * 2 > ctx.chunkEnd) return null
            val chars = CharArray(len)
            for (c in 0 until len) {
                chars[c] = buf.short.toInt().toChar()
            }
            String(chars)
        }
    }

    internal fun parseStringPool(bytes: ByteArray, chunkStart: Int, chunkSize: Int): List<String> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.position(chunkStart + 8)
        val stringCount = buf.int
        buf.int
        val flags = buf.int
        val stringsStart = buf.int
        buf.int

        if (stringCount <= 0 || stringCount > 500_000) return emptyList()
        val isUtf8 = (flags and UTF8_FLAG) != 0

        val offsets = IntArray(stringCount)
        for (i in 0 until stringCount) {
            offsets[i] = buf.int
        }

        val stringsAbsStart = chunkStart + stringsStart
        val chunkEnd = (chunkStart + chunkSize).coerceAtMost(bytes.size)
        val pool = ArrayList<String>(stringCount)

        for (i in 0 until stringCount) {
            val offset = stringsAbsStart + offsets[i]
            if (offset < 0 || offset >= chunkEnd) {
                pool.add("")
                continue
            }
            buf.position(offset)
            if (isUtf8) {
                var charLen = buf.get().toInt() and 0xFF
                if ((charLen and 0x80) != 0) {
                    charLen = ((charLen and 0x7F) shl 8) or (buf.get().toInt() and 0xFF)
                }
                var byteLen = buf.get().toInt() and 0xFF
                if ((byteLen and 0x80) != 0) {
                    byteLen = ((byteLen and 0x7F) shl 8) or (buf.get().toInt() and 0xFF)
                }
                if (byteLen < 0 || buf.position() + byteLen > chunkEnd) {
                    pool.add("")
                } else {
                    val strBytes = ByteArray(byteLen)
                    buf.get(strBytes)
                    pool.add(String(strBytes, Charsets.UTF_8))
                }
            } else {
                var len = buf.short.toInt() and 0xFFFF
                if ((len and 0x8000) != 0) {
                    len = ((len and 0x7FFF) shl 16) or (buf.short.toInt() and 0xFFFF)
                }
                if (len < 0 || buf.position() + len * 2 > chunkEnd) {
                    pool.add("")
                } else {
                    val chars = CharArray(len)
                    for (c in 0 until len) {
                        chars[c] = buf.short.toInt().toChar()
                    }
                    pool.add(String(chars))
                }
            }
        }
        return pool
    }
}
