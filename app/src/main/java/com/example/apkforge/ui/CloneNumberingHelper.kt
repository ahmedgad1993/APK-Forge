package com.example.apkforge.ui

import com.example.apkforge.engine.CloneWizardEngine

/**
 * Shared numbering helper for package IDs and default clone labels so quick re-clones,
 * "Generate New", and default options never collide with installed packages or My Clones.
 */
object CloneNumberingHelper {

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
        isPackageInstalled: (String) -> Boolean
    ): CloneIdentitySuggestion {
        val cleanPkg = basePackageName.trim().trimEnd('.')
        val cleanLabel = baseAppLabel.trim().ifBlank { "App" }
        val normalizedLabels = existingLabels.map { it.trim().lowercase() }.toSet()
        val normalizedPkgs = existingPackages.map { it.trim().lowercase() }.toSet()

        if (cleanPkg.isBlank()) {
            val label = findUnusedLabel(cleanLabel, 1, normalizedLabels)
            return CloneIdentitySuggestion("com.clone.app1", 1, label)
        }

        val stripped = cleanPkg.replace(Regex("\\d+$"), "")
        val root = if (stripped.isNotBlank() && CloneWizardEngine.validatePackageId("${stripped}1") == null) {
            stripped
        } else {
            "$cleanPkg."
        }

        for (i in 1..99) {
            val candidate = if (root.endsWith(".")) "${cleanPkg}_c$i" else "$root$i"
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
        val fallbackLabel = findUnusedLabel(cleanLabel, 1, normalizedLabels)
        return CloneIdentitySuggestion("${cleanPkg}.clone1", 1, fallbackLabel)
    }

    fun suggestNextPackageId(
        basePackageName: String,
        selfPackageName: String,
        existingPackages: Set<String>,
        isPackageInstalled: (String) -> Boolean
    ): String {
        return suggestNextIdentity(
            basePackageName = basePackageName,
            baseAppLabel = "App",
            selfPackageName = selfPackageName,
            existingPackages = existingPackages,
            existingLabels = emptySet(),
            isPackageInstalled = isPackageInstalled
        ).packageId
    }

    private fun findUnusedLabel(
        baseLabel: String,
        startFrom: Int,
        normalizedExistingLabels: Set<String>
    ): String {
        for (n in startFrom..199) {
            val candidate = "$baseLabel $n"
            if (candidate.lowercase() !in normalizedExistingLabels) return candidate
        }
        return "$baseLabel $startFrom"
    }
}
