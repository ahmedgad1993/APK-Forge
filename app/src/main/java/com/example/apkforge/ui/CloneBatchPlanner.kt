package com.example.apkforge.ui

import com.example.apkforge.engine.IconPaletteHelper
import java.io.File

/**
 * Outcome of a single copy within a Quick Clone batch chain (x1..x20).
 */
data class ChainCopyOutcome(
    val index: Int, // 1-based copy index
    val packageId: String,
    val appLabel: String,
    val success: Boolean,
    val outputFile: File? = null,
    val signerFingerprint: String = "",
    val errorMessage: String? = null,
    val installed: Boolean = false
)

/**
 * Options for Quick Clone 2.0 batch execution (1–20 copies).
 */
data class QuickCloneBatchOptions(
    val copiesCount: Int = 1,
    val startIndex: Int = 1,
    val useDotCloneSuffix: Boolean = false,
    val autoVaryHue: Boolean = true,
    val hueStepDegrees: Float = 28f,
    val sharedKeyForBatch: Boolean = false,
    val installAfterBuild: Boolean = false
)

/**
 * Pure Kotlin planner for multi-copy Quick Clone chains (x1..x20).
 * Ensures sequential identities never collide with installed apps, My Clones, or earlier copies in the same batch.
 */
object CloneBatchPlanner {
    const val MIN_COPIES = 1
    const val MAX_COPIES = 20

    fun planIdentities(
        basePackageName: String,
        baseAppLabel: String,
        requestedPackageId: String?,
        requestedLabel: String?,
        copiesCount: Int,
        selfPackageName: String,
        existingPackages: Set<String>,
        existingLabels: Set<String>,
        isPackageInstalled: (String) -> Boolean,
        startIndex: Int = 1,
        useDotCloneSuffix: Boolean = false
    ): List<CloneNumberingHelper.CloneIdentitySuggestion> {
        val count = copiesCount.coerceIn(MIN_COPIES, MAX_COPIES)
        val safeStart = startIndex.coerceIn(1, 999)
        val reservedPkgs = existingPackages.map { it.trim().lowercase() }.toMutableSet()
        val reservedLabels = existingLabels.map { it.trim().lowercase() }.toMutableSet()
        val results = ArrayList<CloneNumberingHelper.CloneIdentitySuggestion>(count)

        val firstOverridePkg = requestedPackageId?.trim()?.takeIf { it.isNotBlank() }
        val firstOverrideLabel = requestedLabel?.trim()?.takeIf { it.isNotBlank() }

        for (idx in 0 until count) {
            if (idx == 0 && firstOverridePkg != null && safeStart == 1) {
                val label = firstOverrideLabel ?: baseAppLabel.trim().ifBlank { "App" }
                results.add(
                    CloneNumberingHelper.CloneIdentitySuggestion(
                        packageId = firstOverridePkg,
                        suffixNumber = 1,
                        appLabel = label
                    )
                )
                reservedPkgs.add(firstOverridePkg.lowercase())
                reservedLabels.add(label.lowercase())
            } else {
                val next = CloneNumberingHelper.suggestNextIdentity(
                    basePackageName = basePackageName,
                    baseAppLabel = baseAppLabel,
                    selfPackageName = selfPackageName,
                    existingPackages = reservedPkgs,
                    existingLabels = reservedLabels,
                    isPackageInstalled = isPackageInstalled,
                    startIndex = safeStart + idx,
                    useDotCloneSuffix = useDotCloneSuffix
                )
                results.add(next)
                reservedPkgs.add(next.packageId.lowercase())
                reservedLabels.add(next.appLabel.lowercase())
            }
        }
        return results
    }

    /**
     * Rotates the base accent color hue for copy #offset so multi-copy clones are easy to tell apart.
     */
    fun shiftedAccentHex(baseHex: String?, indexOffset: Int, hueStepDegrees: Float = 28f): String? {
        if (baseHex.isNullOrBlank() || indexOffset <= 0) return baseHex
        val argb = IconPaletteHelper.parseHexOrNull(baseHex) ?: return baseHex
        val (h, s, v) = IconPaletteHelper.argbToHsv(argb)
        val shiftedH = ((h + indexOffset * hueStepDegrees) % 360f + 360f) % 360f
        return IconPaletteHelper.argbToHex(IconPaletteHelper.hsvToArgb(shiftedH, s.coerceAtLeast(0.45f), v.coerceAtLeast(0.7f)))
    }

    /**
     * Conservative storage estimate: final APKs + ~1.3x single working copy overhead (prepare-once avoids N merge copies).
     */
    fun estimateStorageBytes(baseApkBytes: Long, copies: Int): Long {
        val safeBase = baseApkBytes.coerceAtLeast(0L)
        val safeCopies = copies.coerceIn(MIN_COPIES, MAX_COPIES)
        return (safeBase * safeCopies) + (safeBase * 13L / 10L)
    }

    /**
     * Returns the next succeeded copy that has not yet been marked installed.
     */
    fun nextInstallableCopy(outcomes: List<ChainCopyOutcome>): ChainCopyOutcome? {
        return outcomes.firstOrNull { it.success && !it.installed && it.outputFile?.exists() == true }
    }
}
