package com.example.apkforge.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import com.example.BuildConfig
import java.io.File
import java.security.MessageDigest

data class IntegrityReport(
    val isTrusted: Boolean,
    val signerSha256: String = "",
    val debuggerAttached: Boolean = false,
    val tracerDetected: Boolean = false,
    val hookingArtifactsFound: List<String> = emptyList()
)

/**
 * Defense-in-depth runtime integrity check (non-blocking).
 * In release builds, flags unexpected debugger/tracer/hooking artifacts or missing signatures
 * so sensitive flows (key backup/restore, updater install) can fail closed with a clear notice.
 */
object RuntimeIntegrityChecker {

    private val HOOKING_PATHS = listOf(
        "/system/bin/su",
        "/sbin/su",
        "/data/local/tmp/frida-server",
        "/data/local/tmp/re.frida.server"
    )

    fun evaluate(context: Context): IntegrityReport {
        val signerHex = readOwnSignerSha256(context)
        val debugger = !BuildConfig.DEBUG && Debug.isDebuggerConnected()
        val tracer = !BuildConfig.DEBUG && isTracerPidAttached()
        val artifacts = if (BuildConfig.DEBUG) emptyList() else detectHookingArtifacts()

        val trusted = if (BuildConfig.DEBUG) {
            true
        } else {
            signerHex.isNotBlank() && !debugger && !tracer && artifacts.isEmpty()
        }
        return IntegrityReport(
            isTrusted = trusted,
            signerSha256 = signerHex,
            debuggerAttached = debugger,
            tracerDetected = tracer,
            hookingArtifactsFound = artifacts
        )
    }

    private fun readOwnSignerSha256(context: Context): String {
        return runCatching {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val info = pm.getPackageInfo(context.packageName, flags)
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
        }.getOrDefault("")
    }

    private fun isTracerPidAttached(): Boolean {
        return runCatching {
            val status = File("/proc/self/status")
            if (!status.exists()) return false
            val line = status.useLines { lines -> lines.firstOrNull { it.startsWith("TracerPid:") } }
            val pid = line?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
            pid > 0
        }.getOrDefault(false)
    }

    private fun detectHookingArtifacts(): List<String> {
        val found = mutableListOf<String>()
        for (path in HOOKING_PATHS) {
            if (runCatching { File(path).exists() }.getOrDefault(false)) {
                found.add(path)
            }
        }
        runCatching {
            val maps = File("/proc/self/maps")
            if (maps.exists()) {
                val hit = maps.useLines { lines ->
                    lines.any {
                        it.contains("frida", ignoreCase = true) ||
                            it.contains("xposed", ignoreCase = true) ||
                            it.contains("lsposed", ignoreCase = true)
                    }
                }
                if (hit) found.add("proc_maps_hook")
            }
        }
        return found
    }
}
