package com.example.apkforge.model

enum class ArchiveType(val displayName: String, val extension: String, val description: String) {
    APK("Single APK", ".apk", "Standalone Android application package"),
    APKS("Split APK Bundle", ".apks", "Zip archive containing base.apk and config/feature splits"),
    APKM("APKMirror Split", ".apkm", "APKMirror multi-split container archive"),
    XAPK("XAPK Bundle", ".xapk", "APKPure package containing split APKs and optional OBB files"),
    ZIP("Generic ZIP Splits", ".zip", "Archive with multiple split APK packages"),
    UNKNOWN("Unknown / Corrupted", "", "Unrecognized or malformed archive format");

    companion object {
        fun fromFileName(fileName: String): ArchiveType {
            val lower = fileName.lowercase()
            return when {
                lower.endsWith(".apk") -> APK
                lower.endsWith(".apks") -> APKS
                lower.endsWith(".apkm") -> APKM
                lower.endsWith(".xapk") -> XAPK
                lower.endsWith(".zip") -> ZIP
                else -> UNKNOWN
            }
        }
    }
}
