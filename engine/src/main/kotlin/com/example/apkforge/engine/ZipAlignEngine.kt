package com.example.apkforge.engine

import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import java.io.File
import java.util.zip.ZipEntry

/**
 * Streaming ZIP alignment and 16KB ELF + ZIP audit engine.
 * - Delegates single-pass alignment packaging to StreamingApkWriter (ZIP64-capable, raw bitstream copy).
 * - Audits both ZIP entry data offsets (4B / 16KB) and native .so ELF PT_LOAD segment alignment (p_align >= 16KB).
 */
class ZipAlignEngine {

    companion object {
        const val ALIGNMENT_4B = 4
        const val ALIGNMENT_16KB = 16384
    }

    data class AlignResult(
        val totalEntries: Int,
        val storedEntries: Int,
        val aligned16kEntries: Int,
        val aligned4bEntries: Int,
        val outputSizeBytes: Long
    )

    data class AlignmentEntryAudit(
        val name: String,
        val method: String,
        val isStored: Boolean,
        val dataOffset: Long,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val requiredAlignment: Int,
        val isAligned: Boolean,
        val elf16KbAligned: Boolean? = null,
        val elfMinLoadAlign: Long? = null,
        val elfDiagnostics: String? = null
    )

    data class AlignmentAuditReport(
        val totalEntries: Int,
        val storedEntries: Int,
        val deflatedEntries: Int,
        val arscPresent: Boolean,
        val arscStoredAndAligned: Boolean,
        val nativeLibCount: Int,
        val aligned16KbLibCount: Int,
        val unalignedStoredCount: Int,
        val is16KbPageAligned: Boolean,
        val is4ByteAligned: Boolean,
        val entries: List<AlignmentEntryAudit>,
        val zip16KbAligned: Boolean = is16KbPageAligned,
        val elf16KbAligned: Boolean = true,
        val elfNonAlignedLibs: List<String> = emptyList()
    )

    fun alignApk(
        inputFile: File,
        outputFile: File,
        enable16KbSoAlignment: Boolean = true,
        cancellationToken: CancellationToken? = null,
        onProgress: ((current: Int, total: Int, entryName: String) -> Unit)? = null
    ): AlignResult {
        val tempOutput = File(outputFile.parentFile, "${outputFile.name}.align.tmp")
        if (tempOutput.exists()) tempOutput.delete()

        try {
            val summary = ZipCompat.openZip(inputFile).use { zip ->
                val entries = zip.entries.toList().filter { !it.isDirectory }
                val total = entries.size
                StreamingApkWriter(
                    outputFile = tempOutput,
                    enable16KbSoAlignment = enable16KbSoAlignment,
                    cancellationToken = cancellationToken
                ).use { writer ->
                    for ((index, entry) in entries.withIndex()) {
                        cancellationToken?.throwIfCancelled()
                        onProgress?.invoke(index + 1, total, entry.name)
                        writer.copyFromZip(
                            sourceZip = zip,
                            sourceEntry = entry,
                            forceStoredForSo = enable16KbSoAlignment
                        )
                    }
                    writer.finish()
                }
            }

            if (outputFile.exists()) outputFile.delete()
            if (!tempOutput.renameTo(outputFile)) {
                tempOutput.copyTo(outputFile, overwrite = true)
                tempOutput.delete()
            }

            return AlignResult(
                totalEntries = summary.totalEntries,
                storedEntries = summary.storedEntries,
                aligned16kEntries = summary.aligned16kEntries,
                aligned4bEntries = summary.aligned4bEntries,
                outputSizeBytes = outputFile.length()
            )
        } catch (e: Throwable) {
            if (tempOutput.exists()) tempOutput.delete()
            throw e
        }
    }

    fun auditAlignment(apkFile: File): AlignmentAuditReport {
        val audits = mutableListOf<AlignmentEntryAudit>()
        var storedCount = 0
        var deflatedCount = 0
        var arscPresent = false
        var arscOk = false
        var nativeLibCount = 0
        var aligned16kCount = 0
        var unalignedStoredCount = 0
        val elfNonAlignedLibs = mutableListOf<String>()

        ZipCompat.openZip(apkFile).use { zip ->
            for (entry in zip.entries) {
                if (entry.isDirectory) continue
                val isStored = entry.method == ZipEntry.STORED
                if (isStored) storedCount++ else deflatedCount++

                val dataOffset = entry.dataOffset
                val isArsc = entry.name == "resources.arsc"
                val isSo = entry.name.startsWith("lib/") && entry.name.endsWith(".so")

                if (isArsc) arscPresent = true
                if (isSo) nativeLibCount++

                val requiredAlign = when {
                    isStored && isSo -> ALIGNMENT_16KB
                    isStored -> ALIGNMENT_4B
                    else -> 1
                }

                val isZipOffsetAligned = when {
                    !isStored && isArsc -> false // resources.arsc must be STORED on modern Android
                    !isStored -> true
                    dataOffset < 0 -> false
                    else -> (dataOffset % requiredAlign) == 0L
                }

                var elfAligned: Boolean? = null
                var elfMinAlign: Long? = null
                var elfDiag: String? = null
                if (isSo) {
                    val elfRes = zip.getInputStream(entry).use { ElfAlignmentInspector.inspect(it) }
                    if (elfRes.isValidElf) {
                        elfAligned = elfRes.is16KbElfAligned
                        elfMinAlign = elfRes.minLoadAlign
                        elfDiag = elfRes.diagnostics
                        if (!elfRes.is16KbElfAligned) {
                            elfNonAlignedLibs.add(entry.name)
                        }
                    } else {
                        elfDiag = elfRes.diagnostics
                    }
                }

                if (isArsc) arscOk = isStored && dataOffset >= 0 && (dataOffset % ALIGNMENT_4B) == 0L
                if (isSo && isStored && dataOffset >= 0 && (dataOffset % ALIGNMENT_16KB) == 0L) {
                    aligned16kCount++
                }
                if (isStored && !isZipOffsetAligned) {
                    unalignedStoredCount++
                }

                val entryOverallAligned = isZipOffsetAligned && (elfAligned != false)

                audits.add(
                    AlignmentEntryAudit(
                        name = entry.name,
                        method = if (isStored) "STORED" else "DEFLATED",
                        isStored = isStored,
                        dataOffset = dataOffset,
                        compressedSize = entry.compressedSize.coerceAtLeast(0),
                        uncompressedSize = entry.size.coerceAtLeast(0),
                        requiredAlignment = requiredAlign,
                        isAligned = entryOverallAligned,
                        elf16KbAligned = elfAligned,
                        elfMinLoadAlign = elfMinAlign,
                        elfDiagnostics = elfDiag
                    )
                )
            }
        }

        val sortedAudits = audits.sortedWith(
            compareByDescending<AlignmentEntryAudit> { it.name == "resources.arsc" || it.name.endsWith(".so") }
                .thenBy { it.isAligned }
                .thenByDescending { it.uncompressedSize }
        )

        val storedSoCount = audits.count { it.isStored && it.name.startsWith("lib/") && it.name.endsWith(".so") }
        val zip16kOk = storedSoCount == 0 || aligned16kCount == storedSoCount
        val elf16kOk = elfNonAlignedLibs.isEmpty()
        val is16kOk = zip16kOk && elf16kOk
        val is4bOk = unalignedStoredCount == 0 && (!arscPresent || arscOk)

        return AlignmentAuditReport(
            totalEntries = audits.size,
            storedEntries = storedCount,
            deflatedEntries = deflatedCount,
            arscPresent = arscPresent,
            arscStoredAndAligned = arscOk,
            nativeLibCount = nativeLibCount,
            aligned16KbLibCount = aligned16kCount,
            unalignedStoredCount = unalignedStoredCount,
            is16KbPageAligned = is16kOk,
            is4ByteAligned = is4bOk,
            entries = sortedAudits,
            zip16KbAligned = zip16kOk,
            elf16KbAligned = elf16kOk,
            elfNonAlignedLibs = elfNonAlignedLibs
        )
    }
}
