package com.example.apkforge.model

enum class IconLookMode {
    NONE,
    SAFE_ZONE_BADGE,
    TINT_RECOLOR,
    CUSTOM_IMAGE
}

enum class IconShape {
    ORIGINAL,
    CIRCLE,
    SQUIRCLE,
    ROUNDED_SQUARE
}

data class SigningKey(
    val alias: String,
    val algorithm: String, // RSA or EC
    val keySize: Int, // 2048, 3072, 256
    val creationTime: Long,
    val commonName: String,
    val organization: String,
    val validityYears: Int,
    val sha256Fingerprint: String,
    val sha1Fingerprint: String,
    val isDefault: Boolean = false,
    val isLocked: Boolean = false,
    val fileName: String = ""
)

data class CloneConfig(
    val originalPackageId: String,
    val newPackageId: String,
    val originalLabel: String,
    val newLabel: String,
    val originalVersionCode: Long,
    val newVersionCode: Long,
    val originalVersionName: String,
    val newVersionName: String,
    val badgeColorHex: String? = null,
    val backgroundColorHex: String? = null,
    val tintIntensity: Float = 0.72f,
    val iconShape: IconShape = IconShape.ORIGINAL,
    val customIconPath: String? = null,
    val sourceIconPreviewPath: String? = null,
    val removePermissions: Set<String> = emptySet(),
    val rewriteAuthorities: Boolean = true,
    val patchDexStrings: Boolean = false,
    val signingKeyAlias: String,
    val signingKeyPassword: String = "",
    val enableV1Signing: Boolean = true,
    val enableV2Signing: Boolean = true,
    val enableV3Signing: Boolean = true,
    val enable16KbAlignment: Boolean = true,
    val iconLookMode: IconLookMode = IconLookMode.SAFE_ZONE_BADGE,
    val forcedAuthorityRemaps: Map<String, String> = emptyMap(),
    val forcedPermissionRemaps: Map<String, String> = emptyMap()
)

data class SplitMergeConfig(
    val sourceArchiveType: ArchiveType,
    val selectedSplits: Set<String>,
    val targetAbis: Set<String> = emptySet(),
    val removeSplitMetadata: Boolean = true,
    val outputName: String,
    val signingKeyAlias: String,
    val signingKeyPassword: String = ""
)

sealed class StageResult<out T> {
    data class Success<out T>(val data: T, val message: String = "") : StageResult<T>()
    data class Failure(val errorCode: String, val message: String, val technicalDetails: String? = null) : StageResult<Nothing>()
    data class Progress(
        val stageName: String,
        val currentProgress: Long,
        val totalProgress: Long,
        val details: String = ""
    ) : StageResult<Nothing>() {
        val percentage: Float
            get() = if (totalProgress > 0) (currentProgress.toFloat() / totalProgress.toFloat()).coerceIn(0f, 1f) else 0f
    }
}
