package com.example.apkforge.ui

import com.example.apkforge.engine.CloneWizardEngine

/**
 * Shared numbering helper for package IDs and default clone labels so quick re-clones,
 * "Generate New", and default options never collide with installed packages or My Clones.
 *
 * Preserves legitimate trailing digits in base package names (e.g. `com.example.v2` stays
 * rooted at `com.example.v2` -> `com.example.v2_c1`). Only strips explicit APK Forge clone
 * suffixes (`_c<n>` or `.clone<n>`).
 */
object CloneNumberingHelper {

    private val CLONE_SUFFIX_REGEX = Regex("(_c\\d+|\\.clone\\d+)$", RegexOption.IGNORE_CASE)

    data class CloneIdentitySuggestion(
        val packageId: String,
        val suffixNumber: Int,
        val appLabel: String
    )

    fun suggestNextIdentity(
        basePackageName: String,
        baseAppLabel: String,
        selfPackageName: String,
        existingPackages: Set<String>,
        existingLabels: Set<String>,
        isPackageInstalled: (String) -> Boolean,
        startIndex: Int = 1,
        useDotCloneSuffix: Boolean = false
    ): CloneIdentitySuggestion {
        val cleanPkg = basePackageName.trim().trimEnd('.')
        val cleanLabel = baseAppLabel.trim().ifBlank { "App" }
        val normalizedLabels = existingLabels.map { it.trim().lowercase() }.toSet()
        val normalizedPkgs = existingPackages.map { it.trim().lowercase() }.toSet()
        val safeStart = startIndex.coerceIn(1, 999)

        if (cleanPkg.isBlank()) {
            val label = findUnusedLabel(cleanLabel, safeStart, normalizedLabels)
            return CloneIdentitySuggestion("com.clone.app_c$safeStart", safeStart, label)
        }

        // Only strip explicit clone suffixes; preserve real package digits like ".v2" or ".app3".
        val strippedCloneSuffix = cleanPkg.replace(CLONE_SUFFIX_REGEX, "")
        val root = if (
            strippedCloneSuffix.isNotBlank() &&
            CloneWizardEngine.validatePackageId("${strippedCloneSuffix}_c1") == null
        ) {
            strippedCloneSuffix
        } else {
            cleanPkg
        }

        val maxEnd = (safeStart + 500).coerceAtMost(9999)
        for (i in safeStart..maxEnd) {
            val candidate = if (useDotCloneSuffix) "${root}.clone$i" else "${root}_c$i"
            val lower = candidate.lowercase()
            val valid = candidate != cleanPkg &&
                !candidate.equals(selfPackageName, ignoreCase = true) &&
                CloneWizardEngine.validatePackageId(candidate) == null &&
                lower !in normalizedPkgs &&
                !isPackageInstalled(candidate)
            if (valid) {
                val labelCandidate = "$cleanLabel $i"
                val finalLabel = if (labelCandidate.lowercase() !in normalizedLabels) {
                    labelCandidate
                } else {
                    findUnusedLabel(cleanLabel, i + 1, normalizedLabels)
                }
                return CloneIdentitySuggestion(candidate, i, finalLabel)
            }
        }
        val fallbackLabel = findUnusedLabel(cleanLabel, safeStart, normalizedLabels)
        return CloneIdentitySuggestion("${cleanPkg}.clone$safeStart", safeStart, fallbackLabel)
    }

    fun suggestNextPackageId(
        basePackageName: String,
        selfPackageName: String,
        existingPackages: Set<String>,
        isPackageInstalled: (String) -> Boolean,
        startIndex: Int = 1
    ): String {
        return suggestNextIdentity(
            basePackageName = basePackageName,
            baseAppLabel = "App",
            selfPackageName = selfPackageName,
            existingPackages = existingPackages,
            existingLabels = emptySet(),
            isPackageInstalled = isPackageInstalled,
            startIndex = startIndex
        ).packageId
    }

    private fun findUnusedLabel(
        baseLabel: String,
        startFrom: Int,
        normalizedExistingLabels: Set<String>
    ): String {
        val maxEnd = (startFrom + 500).coerceAtMost(9999)
        for (n in startFrom..maxEnd) {
            val candidate = "$baseLabel $n"
            if (candidate.lowercase() !in normalizedExistingLabels) return candidate
        }
        return "$baseLabel $startFrom"
    }
}
