package com.example.apkforge.ui

import android.app.Application
import android.net.Uri
import com.example.R
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.engine.CountingSeekableByteChannel
import com.example.apkforge.model.ApkAnalysisReport
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

internal data class OpenedSourceChannel(
    val countingChannel: CountingSeekableByteChannel,
    val sizeBytes: Long,
    val directLocalFile: File?,
    val copiedTempFile: File?,
    val closables: List<Closeable>
) : Closeable {
    override fun close() {
        runCatching { countingChannel.close() }
        closables.forEach { runCatching { it.close() } }
    }
}

internal object ApkSourceStreamHelper {

    fun openSeekableSource(
        app: Application,
        uri: Uri,
        resolvedName: String,
        cacheDir: File,
        cancelToken: AtomicCancellationToken,
        trackTempFile: (File) -> Unit
    ): OpenedSourceChannel {
        if (uri.scheme == "file") {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (!f.exists() || f.length() == 0L) {
                    throw IllegalArgumentException(app.getString(R.string.err_empty_file))
                }
                val fc = FileChannel.open(f.toPath(), StandardOpenOption.READ)
                val counting = CountingSeekableByteChannel(fc)
                return OpenedSourceChannel(counting, f.length(), directLocalFile = f, copiedTempFile = null, closables = listOf(fc))
            }
        }

        if (uri.scheme == "content") {
            val pfd = runCatching { app.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
            if (pfd != null) {
                val fis = FileInputStream(pfd.fileDescriptor)
                val ch = fis.channel
                if (CountingSeekableByteChannel.isSeekable(ch)) {
                    val sz = ch.size()
                    if (sz == 0L) {
                        runCatching { fis.close() }
                        runCatching { pfd.close() }
                        throw IllegalArgumentException(app.getString(R.string.err_empty_file))
                    }
                    val counting = CountingSeekableByteChannel(ch)
                    return OpenedSourceChannel(counting, sz, directLocalFile = null, copiedTempFile = null, closables = listOf(fis, pfd))
                } else {
                    runCatching { fis.close() }
                    runCatching { pfd.close() }
                }
            }
        }

        val copied = File(cacheDir, "${System.currentTimeMillis()}_$resolvedName")
        trackTempFile(copied)
        val buffer = ByteArray(65536)
        app.contentResolver.openInputStream(uri)?.use { input ->
            BufferedOutputStream(FileOutputStream(copied), 65536).use { output ->
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    cancelToken.throwIfCancelled()
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        } ?: throw IllegalArgumentException(app.getString(R.string.err_open_source_stream))

        if (!copied.exists() || copied.length() == 0L) {
            copied.delete()
            throw IllegalArgumentException(app.getString(R.string.err_empty_file))
        }
        val fc = FileChannel.open(copied.toPath(), StandardOpenOption.READ)
        val counting = CountingSeekableByteChannel(fc)
        return OpenedSourceChannel(counting, copied.length(), directLocalFile = copied, copiedTempFile = copied, closables = listOf(fc))
    }

    fun resolveSourceApk(context: Application, report: ApkAnalysisReport): File {
        val path = report.sourcePathOrUri
        val normalizedPath = if (path.startsWith("file://")) Uri.parse(path).path.orEmpty() else path
        val directFile = File(normalizedPath)
        if (directFile.exists() && directFile.length() > 0) return directFile

        if (path.startsWith("content://")) {
            val uri = Uri.parse(path)
            val cacheDir = File(context.cacheDir, "apks").apply { mkdirs() }
            val temp = File(cacheDir, "resolved_${System.currentTimeMillis()}.apk")
            val buffer = ByteArray(65536)
            context.contentResolver.openInputStream(uri)?.use { input ->
                BufferedOutputStream(FileOutputStream(temp), 65536).use { output ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                    }
                    output.flush()
                }
            } ?: throw IllegalStateException(context.getString(R.string.err_open_source_stream))
            return temp
        }

        if (path.startsWith("package:")) {
            val pkg = path.substringAfter("package:")
            val appInfo = context.packageManager.getApplicationInfo(pkg, 0)
            return File(appInfo.sourceDir)
        }

        throw IllegalStateException(context.getString(R.string.err_source_missing))
    }

    fun copyToPersistentCloneIcon(context: Application, srcPath: String, clonePackageId: String): String {
        return try {
            val src = File(srcPath)
            if (!src.exists() || src.length() == 0L) return ""
            val dir = File(context.filesDir, "clone_icons").apply { mkdirs() }
            val safeName = clonePackageId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val dest = File(dir, "${safeName}.img")
            if (src.absolutePath != dest.absolutePath) {
                src.copyTo(dest, overwrite = true)
            }
            dest.absolutePath
        } catch (_: Throwable) {
            ""
        }
    }

    fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { directorySize(it) } ?: 0L
    }
}
