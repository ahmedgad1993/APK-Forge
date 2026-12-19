package com.example.apkforge.worker

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Prepare-once disk cache for merged universal APKs produced from split bundles.
 * Copy #2..#N in a Quick Clone batch (and device-conflict self-heal retries) skip
 * repeating the AntiSplit merge and reuse this aligned staging APK directly.
 */
object SplitPrepareCache {
    private const val CACHE_DIR_NAME = "prepared_merges"
    private const val ENGINE_VERSION = "v1.0.1"
    private const val MAX_CACHED_FILES = 3

    fun cacheDir(context: Context): File =
        File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }

    fun computeKey(
        originalPackageId: String,
        versionCode: Long,
        basePath: String,
        splitPaths: List<String>,
        lazyContainer: String,
        lazyEntries: List<String>,
        targetAbis: List<String>
    ): String {
        val md = MessageDigest.getInstance("SHA-256")
        fun feed(s: String) {
            md.update(s.toByteArray(Charsets.UTF_8))
            md.update(0)
        }
        feed(ENGINE_VERSION)
        feed(originalPackageId)
        feed(versionCode.toString())
        val baseFile = File(basePath)
        feed(basePath)
        if (baseFile.exists()) {
            feed(baseFile.length().toString())
            feed(baseFile.lastModified().toString())
        }
        splitPaths.sorted().forEach { p ->
            val f = File(p)
            feed(p)
            if (f.exists()) {
                feed(f.length().toString())
                feed(f.lastModified().toString())
            }
        }
        feed(lazyContainer)
        val lazyFile = File(lazyContainer.removePrefix("file://"))
        if (lazyFile.exists() && lazyFile.isFile) {
            feed(lazyFile.length().toString())
            feed(lazyFile.lastModified().toString())
        }
        lazyEntries.sorted().forEach { feed(it) }
        targetAbis.sorted().forEach { feed(it) }
        return md.digest().joinToString("") { "%02x".format(it) }.take(32)
    }

    fun getCachedApkOrNull(context: Context, key: String): File? {
        val file = File(cacheDir(context), "$key.apk")
        return if (file.exists() && file.length() > 0L) {
            runCatching { file.setLastModified(System.currentTimeMillis()) }
            file
        } else {
            null
        }
    }

    fun tempFileFor(context: Context, key: String): File =
        File(cacheDir(context), "$key.apk.tmp")

    fun commitTempFile(context: Context, key: String, tmpFile: File): File {
        val target = File(cacheDir(context), "$key.apk")
        if (target.exists()) target.delete()
        val moved = tmpFile.renameTo(target)
        val finalFile = if (moved && target.exists()) {
            target
        } else {
            tmpFile.copyTo(target, overwrite = true)
            tmpFile.delete()
            target
        }
        runCatching { finalFile.setLastModified(System.currentTimeMillis()) }
        pruneLru(context)
        return finalFile
    }

    fun pruneLru(context: Context, keep: Int = MAX_CACHED_FILES) {
        val dir = cacheDir(context)
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(".apk") } ?: return
        if (files.size <= keep) return
        files.sortedByDescending { it.lastModified() }
            .drop(keep)
            .forEach { runCatching { it.delete() } }
    }
}
