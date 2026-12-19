package com.example.apkforge.engine

import android.content.Context
import android.os.StatFs
import java.io.File
import java.util.UUID

/**
 * Manages temporary build/extraction sandboxes under cacheDir/jobs/<uuid>
 * and performs preflight StatFs storage & JVM heap checks before heavy ZIP/APK operations.
 */
object WorkspaceManager {

    private const val STALE_AGE_MS = 24L * 60L * 60L * 1000L

    data class DiskSpaceCheck(
        val hasEnoughSpace: Boolean,
        val freeBytes: Long,
        val requiredBytes: Long,
        val diagnostic: String
    )

    data class MemoryCheck(
        val hasSafeHeadroom: Boolean,
        val freeHeapMb: Long,
        val maxHeapMb: Long,
        val diagnostic: String
    )

    fun createJobSandbox(context: Context, jobId: String = UUID.randomUUID().toString()): File {
        val jobsRoot = File(context.cacheDir, "jobs").apply { mkdirs() }
        return File(jobsRoot, jobId).apply { mkdirs() }
    }

    fun cleanupSandbox(jobDir: File?) {
        if (jobDir != null && jobDir.exists()) {
            jobDir.deleteRecursively()
        }
    }

    fun clearApkCache(context: Context) {
        val dir = File(context.cacheDir, "apks")
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    fun pruneStaleWorkspaces(context: Context, maxAgeMs: Long = STALE_AGE_MS): Int {
        var deletedCount = 0
        val cutoff = System.currentTimeMillis() - maxAgeMs

        listOf(
            File(context.cacheDir, "jobs"),
            File(context.cacheDir, "apks"),
            File(context.cacheDir, "custom_icons"),
            File(context.cacheDir, "icon_previews")
        ).forEach { dir ->
            if (!dir.exists()) return@forEach
            dir.listFiles()?.forEach { child ->
                if (child.lastModified() < cutoff) {
                    if (child.deleteRecursively()) deletedCount++
                }
            }
        }
        return deletedCount
    }

    fun clearAllTempCaches(context: Context) {
        File(context.cacheDir, "jobs").deleteRecursively()
        File(context.cacheDir, "apks").deleteRecursively()
        File(context.cacheDir, "custom_icons").deleteRecursively()
        File(context.cacheDir, "icon_previews").deleteRecursively()
        File(context.filesDir, "workspace").deleteRecursively()
    }

    fun checkMemoryHeadroom(estimatedPackageBytes: Long): MemoryCheck {
        val rt = Runtime.getRuntime()
        val maxHeap = rt.maxMemory()
        val usedHeap = rt.totalMemory() - rt.freeMemory()
        val freeHeadroom = (maxHeap - usedHeap).coerceAtLeast(0L)
        val freeMb = freeHeadroom / (1024L * 1024L)
        val maxMb = maxHeap / (1024L * 1024L)
        val packageMb = estimatedPackageBytes / (1024L * 1024L)
        // Binary ARSC/manifest tables are normally a fraction of APK size, require >= 24MB free headroom
        val minNeededBytes = (24L * 1024L * 1024L)
        val ok = freeHeadroom >= minNeededBytes
        val diag = if (ok) {
            "Memory OK: ${freeMb}MB/${maxMb}MB heap free (input ${packageMb}MB)"
        } else {
            "Low JVM heap (${freeMb}MB/${maxMb}MB free) before processing ${packageMb}MB package."
        }
        return MemoryCheck(
            hasSafeHeadroom = ok,
            freeHeapMb = freeMb,
            maxHeapMb = maxMb,
            diagnostic = diag
        )
    }

    fun checkDiskSpace(context: Context, estimatedInputBytes: Long): DiskSpaceCheck {
        val requiredBytes = (estimatedInputBytes.coerceAtLeast(1024L * 1024L) * 25L) / 10L
        val filesDir = context.filesDir.apply { mkdirs() }
        val cacheDir = context.cacheDir.apply { mkdirs() }
        val filesStat = StatFs(filesDir.path)
        val cacheStat = StatFs(cacheDir.path)
        val filesStatFree = filesStat.availableBlocksLong * filesStat.blockSizeLong
        val cacheStatFree = cacheStat.availableBlocksLong * cacheStat.blockSizeLong
        val filesFree = if (filesStatFree > 0L) filesStatFree else filesDir.usableSpace
        val cacheFree = if (cacheStatFree > 0L) cacheStatFree else cacheDir.usableSpace
        val minFree = minOf(filesFree, cacheFree)
        val ok = minFree >= requiredBytes

        val freeMb = minFree / (1024L * 1024L)
        val needMb = (requiredBytes / (1024L * 1024L)).coerceAtLeast(1L)
        val diag = if (ok) {
            "Storage OK: ${freeMb} MB free (need ~${needMb} MB)"
        } else {
            "Insufficient storage: only ${freeMb} MB free, need at least ~${needMb} MB for safe streaming & verification."
        }
        return DiskSpaceCheck(
            hasEnoughSpace = ok,
            freeBytes = minFree,
            requiredBytes = requiredBytes,
            diagnostic = diag
        )
    }
}
