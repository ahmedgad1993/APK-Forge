package com.example.apkforge.ui

import java.io.File

/**
 * Outcome of a single copy within a Quick Clone batch chain (x1..x5).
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
 * Pure Kotlin planner for multi-copy Quick Clone chains.
 * Ensures sequential identities never collide with installed apps, My Clones, or earlier copies in the same batch.
 */
object CloneBatchPlanner {
    const val MIN_COPIES = 1
    const val MAX_COPIES = 5

    fun planIdentities(
        basePackageName: String,
        baseAppLabel: String,
        requestedPackageId: String?,
        requestedLabel: String?,
        copiesCount: Int,
        selfPackageName: String,
        existingPackages: Set<String>,
        existingLabels: Set<String>,
        isPackageInstalled: (String) -> Boolean
    ): List<CloneNumberingHelper.CloneIdentitySuggestion> {
        val count = copiesCount.coerceIn(MIN_COPIES, MAX_COPIES)
        val reservedPkgs = existingPackages.map { it.trim().lowercase() }.toMutableSet()
        val reservedLabels = existingLabels.map { it.trim().lowercase() }.toMutableSet()
        val results = ArrayList<CloneNumberingHelper.CloneIdentitySuggestion>(count)

        val firstOverridePkg = requestedPackageId?.trim()?.takeIf { it.isNotBlank() }
        val firstOverrideLabel = requestedLabel?.trim()?.takeIf { it.isNotBlank() }

        for (idx in 0 until count) {
            if (idx == 0 && firstOverridePkg != null) {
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
                    isPackageInstalled = isPackageInstalled
                )
                results.add(next)
                reservedPkgs.add(next.packageId.lowercase())
                reservedLabels.add(next.appLabel.lowercase())
            }
        }
        return results
    }

    /**
     * Returns the next succeeded copy that has not yet been marked installed.
     */
    fun nextInstallableCopy(outcomes: List<ChainCopyOutcome>): ChainCopyOutcome? {
        return outcomes.firstOrNull { it.success && !it.installed && it.outputFile?.exists() == true }
    }
}
