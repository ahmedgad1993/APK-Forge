package com.example.apkforge.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.apkforge.model.ArchiveType
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

/**
 * Reliable SAF filename resolver and ZIP-entry archive format detector.
 * Never trusts URI paths alone; inspects OpenableColumns.DISPLAY_NAME, ZIP magic bytes,
 * and internal archive structure (AndroidManifest.xml vs *.apk vs BundleConfig.pb).
 */
object ArchiveDetector {

    data class DetectionResult(
        val archiveType: ArchiveType,
        val isAndroidAppBundle: Boolean = false,
        val containsObb: Boolean = false,
        val reason: String = ""
    )

    fun resolveDisplayName(context: Context, uri: Uri, fallback: String = "imported.apk"): String {
        if (uri.scheme == "content") {
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)
                            if (!name.isNullOrBlank()) return sanitizeFileName(name)
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
        val seg = uri.lastPathSegment?.substringAfterLast('/')
        return if (!seg.isNullOrBlank()) sanitizeFileName(seg) else fallback
    }

    internal fun sanitizeFileName(raw: String, fallback: String = "imported.apk"): String {
        val leaf = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = leaf
            .replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), "_")
            .trimStart('.')
            .take(120)
        return cleaned.ifBlank { fallback }
    }

    fun hasZipMagic(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(4)
                if (fis.read(header) < 4) return false
                // PK\x03\x04 or empty PK\x05\x06
                header[0] == 0x50.toByte() &&
                    header[1] == 0x4B.toByte() &&
                    ((header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) ||
                        (header[2] == 0x05.toByte() && header[3] == 0x06.toByte()))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    fun hasZipMagic(channel: SeekableByteChannel): Boolean {
        return try {
            if (channel.size() < 4L) return false
            val buf = ByteBuffer.allocate(4)
            synchronized(channel) {
                channel.position(0L)
                while (buf.hasRemaining()) {
                    if (channel.read(buf) <= 0) break
                }
            }
            if (buf.position() < 4) return false
            val header = buf.array()
            header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                ((header[2] == 0x03.toByte() && header[3] == 0x04.toByte()) ||
                    (header[2] == 0x05.toByte() && header[3] == 0x06.toByte()))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    fun detect(file: File, fileNameHint: String = file.name): DetectionResult {
        if (!hasZipMagic(file)) {
            return DetectionResult(
                archiveType = ArchiveType.UNKNOWN,
                reason = "File does not have a valid ZIP/APK magic header (PK\\x03\\x04)."
            )
        }
        return try {
            java.nio.channels.FileChannel.open(file.toPath(), java.nio.file.StandardOpenOption.READ).use { ch ->
                detect(ch, fileNameHint)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DetectionResult(
                archiveType = ArchiveType.UNKNOWN,
                reason = "Failed to inspect archive structure: ${t.message}"
            )
        }
    }

    fun detect(channel: SeekableByteChannel, fileNameHint: String = "imported.apk"): DetectionResult {
        if (!hasZipMagic(channel)) {
            return DetectionResult(
                archiveType = ArchiveType.UNKNOWN,
                reason = "File does not have a valid ZIP/APK magic header (PK\\x03\\x04)."
            )
        }

        val nameBased = ArchiveType.fromFileName(fileNameHint)
        return try {
            ZipCompat.openZip(channel, fileNameHint).use { zip ->
                var hasManifest = false
                var hasBundleConfig = false
                var apkEntryCount = 0
                var hasObb = false
                var hasXapkManifest = false

                for (entry in zip.entries) {
                    if (entry.isDirectory) continue
                    val name = entry.name
                    when {
                        name == "AndroidManifest.xml" -> hasManifest = true
                        name == "BundleConfig.pb" || name == "base/manifest/AndroidManifest.xml" -> hasBundleConfig = true
                        name.endsWith(".apk", ignoreCase = true) -> apkEntryCount++
                        name.endsWith(".obb", ignoreCase = true) -> hasObb = true
                        name.equals("manifest.json", ignoreCase = true) -> hasXapkManifest = true
                    }
                }

                when {
                    hasBundleConfig -> DetectionResult(
                        archiveType = ArchiveType.UNKNOWN,
                        isAndroidAppBundle = true,
                        reason = "Android App Bundle (.aab) detected (BundleConfig.pb). AAB uses pre-compilation protobuf tables and requires desktop bundletool to build installable APKs."
                    )
                    hasManifest -> DetectionResult(
                        archiveType = ArchiveType.APK,
                        reason = "Standalone APK with AndroidManifest.xml"
                    )
                    apkEntryCount > 0 -> {
                        val detectedType = when {
                            nameBased == ArchiveType.APKM -> ArchiveType.APKM
                            nameBased == ArchiveType.XAPK || hasObb || hasXapkManifest -> ArchiveType.XAPK
                            nameBased == ArchiveType.APKS -> ArchiveType.APKS
                            nameBased == ArchiveType.ZIP -> ArchiveType.ZIP
                            else -> ArchiveType.APKS
                        }
                        DetectionResult(
                            archiveType = detectedType,
                            containsObb = hasObb,
                            reason = "Split APK container with $apkEntryCount APK entries"
                        )
                    }
                    else -> DetectionResult(
                        archiveType = ArchiveType.UNKNOWN,
                        reason = "ZIP archive contains neither AndroidManifest.xml nor split *.apk files."
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            DetectionResult(
                archiveType = ArchiveType.UNKNOWN,
                reason = "Failed to inspect archive structure: ${t.message}"
            )
        }
    }
}
