package com.example.apkforge

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.StatFs
import com.example.BuildConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.DateFormat
import java.util.Date

@Serializable
data class CrashReport(
    val timestampMs: Long,
    val source: String, // "UNCAUGHT_EXCEPTION" | "EXIT_INFO"
    val summary: String,
    val appVersion: String,
    val device: String,
    val apiLevel: Int,
    val abis: String,
    val freeSpaceMb: Long,
    val memorySummary: String,
    val activeStage: String,
    val details: String
) {
    fun toShareableText(): String {
        val dateStr = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
            .format(Date(timestampMs))
        return buildString {
            appendLine("=== APK Forge Crash Diagnostics ===")
            appendLine("Time: $dateStr")
            appendLine("Source: $source")
            appendLine("Summary: $summary")
            appendLine("App Version: $appVersion")
            appendLine("Device: $device (API $apiLevel)")
            appendLine("ABIs: $abis")
            appendLine("Free Storage: $freeSpaceMb MB")
            appendLine("Memory: $memorySummary")
            appendLine("Active Stage: ${activeStage.ifBlank { "idle" }}")
            appendLine()
            appendLine(CrashReporter.sanitizeDiagnostics(details))
        }
    }
}

/**
 * Private, sanitized crash & abnormal-exit recorder.
 * Never records signing keys, passphrases, or full user filesystem paths.
 */
object CrashReporter {
    private const val DIR_NAME = "diagnostics"
    private const val REPORT_FILE = "last_crash.json"
    private const val LAST_SEEN_EXIT_FILE = "last_exit_ts.txt"
    private const val MAX_STACK_CHARS = 4000

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    @Volatile
    private var activeStage: String = "startup"

    fun setActiveStage(stage: String) {
        activeStage = stage.take(120)
    }

    fun getActiveStage(): String = activeStage

    fun install(context: Context) {
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                recordException(appContext, thread.name, throwable)
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun recordException(context: Context, threadName: String, throwable: Throwable): CrashReport {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val rawStack = "Thread: $threadName\n${sw}".take(MAX_STACK_CHARS)
        val report = buildReport(
            context = context,
            source = "UNCAUGHT_EXCEPTION",
            summary = "${throwable::class.java.simpleName}: ${sanitizeDiagnostics(throwable.message.orEmpty())}".take(240),
            details = sanitizeDiagnostics(rawStack)
        )
        writeReport(context, report)
        return report
    }

    private fun buildReport(
        context: Context,
        source: String,
        summary: String,
        details: String,
        timestampMs: Long = System.currentTimeMillis()
    ): CrashReport {
        val freeMb = runCatching {
            val stat = StatFs(context.filesDir.apply { mkdirs() }.path)
            (stat.availableBlocksLong * stat.blockSizeLong) / (1024L * 1024L)
        }.getOrDefault(-1L)
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val maxMb = rt.maxMemory() / (1024L * 1024L)
        return CrashReport(
            timestampMs = timestampMs,
            source = source,
            summary = summary,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            device = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            apiLevel = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.joinToString(", "),
            freeSpaceMb = freeMb,
            memorySummary = "${usedMb} MB used / ${maxMb} MB max",
            activeStage = activeStage,
            details = details
        )
    }

    fun writeReport(context: Context, report: CrashReport) {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        val target = File(dir, REPORT_FILE)
        val tmp = File(dir, "$REPORT_FILE.tmp")
        tmp.writeText(json.encodeToString(report), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(json.encodeToString(report), Charsets.UTF_8)
            tmp.delete()
        }
    }

    /**
     * Reads any pending crash report once (preferring recorded Java uncaught exception,
     * falling back to API 30+ ApplicationExitInfo for native crash / OOM / ANR / LMK).
     */
    fun peekPendingReport(context: Context): CrashReport? {
        val dir = File(context.filesDir, DIR_NAME)
        val file = File(dir, REPORT_FILE)
        if (file.exists()) {
            val parsed = runCatching {
                json.decodeFromString<CrashReport>(file.readText(Charsets.UTF_8))
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return readLatestAbnormalExitInfo(context)
    }

    fun clearPendingReport(context: Context) {
        val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
        File(dir, REPORT_FILE).delete()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val latestTs = am?.getHistoricalProcessExitReasons(context.packageName, 0, 5)
                    ?.maxOfOrNull { it.timestamp } ?: System.currentTimeMillis()
                File(dir, LAST_SEEN_EXIT_FILE).writeText(latestTs.toString(), Charsets.UTF_8)
            }
        }
    }

    private fun readLatestAbnormalExitInfo(context: Context): CrashReport? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val dir = File(context.filesDir, DIR_NAME).apply { mkdirs() }
            val seenFile = File(dir, LAST_SEEN_EXIT_FILE)
            val lastSeenTs = if (seenFile.exists()) {
                seenFile.readText(Charsets.UTF_8).trim().toLongOrNull() ?: 0L
            } else 0L
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
            val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val abnormal = reasons.firstOrNull { info ->
                info.timestamp > lastSeenTs && info.reason in setOf(
                    ApplicationExitInfo.REASON_CRASH_NATIVE,
                    ApplicationExitInfo.REASON_ANR,
                    ApplicationExitInfo.REASON_LOW_MEMORY,
                    ApplicationExitInfo.REASON_CRASH
                )
            } ?: return null
            val reasonName = when (abnormal.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash (SIGSEGV/SIGABRT)"
                ApplicationExitInfo.REASON_ANR -> "Application Not Responding (ANR)"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "Killed due to low memory"
                ApplicationExitInfo.REASON_CRASH -> "Process crash"
                else -> "Abnormal exit (${abnormal.reason})"
            }
            val desc = sanitizeDiagnostics(abnormal.description.orEmpty())
            val detail = buildString {
                appendLine("Reason: $reasonName (code=${abnormal.reason}, status=${abnormal.status})")
                appendLine("PSS: ${abnormal.pss / 1024L} MB, RSS: ${abnormal.rss / 1024L} MB")
                if (desc.isNotBlank()) appendLine("Description: $desc")
            }
            buildReport(
                context = context,
                source = "EXIT_INFO",
                summary = reasonName,
                details = detail,
                timestampMs = abnormal.timestamp
            )
        }.getOrNull()
    }

    /**
     * Strips full filesystem paths, key aliases, and passphrase-like tokens before sharing or copying.
     */
    fun sanitizeDiagnostics(input: String): String {
        if (input.isBlank()) return ""
        return input
            .replace(Regex("""/data/(?:user/\d+|data)/[^\s:'")]+/"""), "<app_data>/")
            .replace(Regex("""/storage/emulated/\d+/[^\s:'")]+/"""), "<storage>/")
            .replace(Regex("""/sdcard/[^\s:'")]+/"""), "<storage>/")
            .replace(Regex("""(passphrase|password|secret|token|keypass|storepass)\s*[:=]\s*[^\s,;]+""", RegexOption.IGNORE_CASE), "$1=<redacted>")
            .replace(Regex("""[A-Za-z0-9+/]{64,}={0,2}"""), "<redacted_blob>")
            .take(MAX_STACK_CHARS)
    }
}
