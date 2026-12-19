package com.example.apkforge.model

import com.example.apkforge.engine.ZipAlignEngine

enum class RiskLevel(val label: String, val badgeColorHex: Long) {
    LOW("Low Risk", 0xFF34D399),
    MEDIUM("Medium Risk", 0xFFFBBF24),
    HIGH("High Risk", 0xFFF59E0B),
    CRITICAL("Critical Risk", 0xFFFB7185)
}

data class CloneRisk(
    val title: String,
    val level: RiskLevel,
    val description: String,
    val recommendation: String
)

data class ProviderDeclaration(
    val name: String,
    val authority: String,
    val exported: Boolean
)

data class CertificateInfo(
    val subjectDn: String,
    val issuerDn: String,
    val serialNumber: String,
    val validFrom: String,
    val validUntil: String,
    val sha256Fingerprint: String,
    val sha1Fingerprint: String,
    val signatureScheme: String
)

data class ApkAnalysisReport(
    val packageName: String,
    val appLabel: String,
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val targetSdk: Int,
    val splitName: String?,
    val isSplit: Boolean,
    val nativeAbis: List<String>,
    val permissions: List<String>,
    val activities: List<String>,
    val services: List<String>,
    val providers: List<ProviderDeclaration>,
    val receivers: List<String>,
    val cloneRisks: List<CloneRisk>,
    val certificates: List<CertificateInfo>,
    val fileSizeBytes: Long,
    val totalZipEntries: Int,
    val dexCount: Int,
    val archiveType: ArchiveType,
    val sha256Checksum: String,
    val isCloneable: Boolean = true,
    val isAntiSplitCandidate: Boolean = false,
    val sourcePathOrUri: String = "",
    val sharedUserId: String? = null,
    val isSplitRequired: Boolean = false,
    val alignmentAudit: ZipAlignEngine.AlignmentAuditReport? = null,
    val decodedManifestXml: String? = null,
    val compileSdkVersion: Int? = null,
    val debuggable: Boolean = false,
    val allowBackup: Boolean = true,
    val usesCleartextTraffic: Boolean? = null,
    val installLocation: String? = null,
    val usesFeatures: List<String> = emptyList(),
    val minSdkDeclared: Boolean = true,
    val hasAutoVerifyAppLinks: Boolean = false,
    val usesSplitNames: List<String> = emptyList(),
    val dexHardcodedPackageRefs: Int = 0,
    val hasFirebaseOrGms: Boolean = false,
    val hasPlayIntegrityOrLicensing: Boolean = false,
    val hasSignatureSelfCheck: Boolean = false,
    val hasSignaturePermission: Boolean = false
) {
    fun computeCompatibilityVerdict(): Pair<CompatibilityVerdict, List<CompatibilityReason>> {
        val reasons = mutableListOf<CompatibilityReason>()
        if (hasPlayIntegrityOrLicensing) reasons.add(CompatibilityReason.PLAY_INTEGRITY)
        if (hasSignatureSelfCheck) reasons.add(CompatibilityReason.SIGNATURE_SELF_CHECK)
        if (hasFirebaseOrGms) reasons.add(CompatibilityReason.GMS_FIREBASE)
        if (dexHardcodedPackageRefs > 0) reasons.add(CompatibilityReason.DEX_HARDCODED_REFS)
        if (hasAutoVerifyAppLinks) reasons.add(CompatibilityReason.AUTO_VERIFY_APP_LINKS)
        if (!sharedUserId.isNullOrBlank()) reasons.add(CompatibilityReason.SHARED_USER_ID)
        if (cloneRisks.any { it.title.contains("OBB", ignoreCase = true) }) reasons.add(CompatibilityReason.OBB_DATA)
        if (hasSignaturePermission) reasons.add(CompatibilityReason.SIGNATURE_PERMISSION)

        val verdict = when {
            hasPlayIntegrityOrLicensing || hasSignatureSelfCheck -> CompatibilityVerdict.UNLIKELY
            reasons.isNotEmpty() -> CompatibilityVerdict.WORKS_WITH_LIMITS
            else -> CompatibilityVerdict.READY
        }
        return verdict to reasons.take(3)
    }
}

enum class CompatibilityVerdict {
    READY,
    WORKS_WITH_LIMITS,
    UNLIKELY
}

enum class CompatibilityReason {
    PLAY_INTEGRITY,
    SIGNATURE_SELF_CHECK,
    GMS_FIREBASE,
    DEX_HARDCODED_REFS,
    AUTO_VERIFY_APP_LINKS,
    SHARED_USER_ID,
    OBB_DATA,
    SIGNATURE_PERMISSION
}
