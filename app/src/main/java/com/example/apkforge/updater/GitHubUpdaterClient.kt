package com.example.apkforge.updater

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

data class GitHubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val changelogShort: String,
    val htmlUrl: String,
    val apkAssetName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256Hex: String?,
    val sha256AssetUrl: String?
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: GitHubReleaseInfo, val etag: String?) : UpdateCheckResult
    data class UpToDate(val currentVersion: String, val etag: String?) : UpdateCheckResult
    data class NotModified(val etag: String?) : UpdateCheckResult
    data class RateLimited(val retryAfterSeconds: Long, val message: String) : UpdateCheckResult
    data class Error(val message: String, val technicalDetails: String = "") : UpdateCheckResult
}

data class ApkVerificationResult(
    val ok: Boolean,
    val reason: String
)

class GitHubUpdaterClient(
    private val appVersionName: String,
    private val repoOwner: String,
    private val repoName: String,
    private val baseApiUrl: String = "https://api.github.com",
    private val allowedHosts: Set<String> = DEFAULT_ALLOWED_HOSTS,
    private val requireHttps: Boolean = true,
    private val connectTimeoutMs: Int = 12_000,
    private val readTimeoutMs: Int = 20_000
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun checkLatestRelease(etag: String?): UpdateCheckResult {
        val url = "$baseApiUrl/repos/$repoOwner/$repoName/releases/latest"
        return try {
            val conn = openValidatedConnection(
                startUrl = url,
                headers = buildMap {
                    put("Accept", "application/vnd.github+json")
                    put("User-Agent", "APKForge/$appVersionName")
                    if (!etag.isNullOrBlank()) {
                        put("If-None-Match", etag)
                    }
                }
            )
            conn.use {
                val code = it.responseCode
                val newEtag = it.getHeaderField("ETag")
                when (code) {
                    HttpURLConnection.HTTP_NOT_MODIFIED -> UpdateCheckResult.NotModified(newEtag ?: etag)
                    HttpURLConnection.HTTP_FORBIDDEN, 429 -> {
                        val retrySec = parseRetryAfterSeconds(
                            it.getHeaderField("Retry-After"),
                            it.getHeaderField("X-RateLimit-Reset")
                        )
                        UpdateCheckResult.RateLimited(
                            retryAfterSeconds = retrySec,
                            message = "GitHub rate limit reached (HTTP $code). Retry in ${retrySec}s."
                        )
                    }
                    HttpURLConnection.HTTP_OK -> {
                        val body = it.inputStream.bufferedReader(Charsets.UTF_8).use { r -> r.readText() }
                        val release = parseReleaseJson(body)
                            ?: return UpdateCheckResult.UpToDate(appVersionName, newEtag)
                        if (compareSemVer(release.versionName, appVersionName) > 0) {
                            UpdateCheckResult.UpdateAvailable(release, newEtag)
                        } else {
                            UpdateCheckResult.UpToDate(appVersionName, newEtag)
                        }
                    }
                    else -> UpdateCheckResult.Error(
                        message = "Update check failed (HTTP $code).",
                        technicalDetails = "GET $url -> HTTP $code"
                    )
                }
            }
        } catch (se: SecurityException) {
            UpdateCheckResult.Error(
                message = se.message ?: "Blocked unsafe redirect.",
                technicalDetails = se.toString()
            )
        } catch (io: IOException) {
            UpdateCheckResult.Error(
                message = "Could not reach GitHub Releases.",
                technicalDetails = io.message.orEmpty()
            )
        } catch (t: Throwable) {
            UpdateCheckResult.Error(
                message = "Could not parse update info.",
                technicalDetails = t.message.orEmpty()
            )
        }
    }

    /**
     * Parses a GitHub release JSON payload, ignoring drafts/prereleases and non-APK assets.
     */
    internal fun parseReleaseJson(rawJson: String): GitHubReleaseInfo? {
        val root = json.parseToJsonElement(rawJson).jsonObject
        if (root["draft"]?.jsonPrimitive?.booleanOrNull == true) return null
        if (root["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return null

        val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (tagName.isBlank()) return null
        val version = normalizeVersion(tagName)
        val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { isAllowedUrl(it) }
            ?: "https://github.com/$repoOwner/$repoName/releases/latest"
        val bodyLines = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .take(4)
            .joinToString("\n")
            .take(280)

        val assets = root["assets"]?.jsonArray.orEmpty().mapNotNull { it.jsonObject }
        val apkAsset = assets.firstOrNull {
            val name = it["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            name.endsWith(".apk", ignoreCase = true)
        } ?: return null

        val apkName = apkAsset["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val apkUrl = apkAsset["browser_download_url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (!isAllowedUrl(apkUrl)) return null
        val apkSize = apkAsset["size"]?.jsonPrimitive?.longOrNull ?: 0L
        val digestRaw = apkAsset["digest"]?.jsonPrimitive?.contentOrNull
        val inlineSha256 = digestRaw
            ?.removePrefix("sha256:")
            ?.trim()
            ?.lowercase(Locale.US)
            ?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }

        val shaAssetUrl = assets.firstOrNull {
            val name = it["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            name.equals("$apkName.sha256", ignoreCase = true) ||
                (name.endsWith(".sha256", ignoreCase = true) && name.contains("apk", ignoreCase = true))
        }?.get("browser_download_url")?.jsonPrimitive?.contentOrNull?.takeIf { isAllowedUrl(it) }

        return GitHubReleaseInfo(
            tagName = tagName,
            versionName = version,
            changelogShort = bodyLines,
            htmlUrl = htmlUrl,
            apkAssetName = apkName,
            apkDownloadUrl = apkUrl,
            apkSizeBytes = apkSize,
            expectedSha256Hex = inlineSha256,
            sha256AssetUrl = shaAssetUrl
        )
    }

    /**
     * Downloads an asset with HTTP Range resume support to `<destFile>.part`, verifies SHA-256
     * (if provided or available via sidecar URL), and atomically renames to `destFile`.
     */
    fun downloadReleaseApk(
        release: GitHubReleaseInfo,
        destFile: File,
        isCancelled: () -> Boolean,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> {
        return try {
            val expectedHash = release.expectedSha256Hex ?: release.sha256AssetUrl?.let { fetchSha256Sidecar(it) }
            if (isCancelled()) return Result.failure(IOException("Download cancelled"))

            destFile.parentFile?.mkdirs()
            val partFile = File(destFile.parentFile, "${destFile.name}.part")
            val existingBytes = if (partFile.exists()) partFile.length() else 0L

            val headers = buildMap {
                put("User-Agent", "APKForge/$appVersionName")
                put("Accept", "application/octet-stream")
                if (existingBytes > 0L) {
                    put("Range", "bytes=$existingBytes-")
                }
            }

            val conn = openValidatedConnection(release.apkDownloadUrl, headers)
            conn.use {
                val code = it.responseCode
                val appendMode = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    return Result.failure(IOException("Download failed with HTTP $code"))
                }
                val contentLen = it.contentLengthLong
                val totalExpected = when {
                    appendMode && contentLen > 0L -> existingBytes + contentLen
                    contentLen > 0L -> contentLen
                    release.apkSizeBytes > 0L -> release.apkSizeBytes
                    else -> -1L
                }
                var downloaded = if (appendMode) existingBytes else 0L
                val buf = ByteArray(32 * 1024)
                it.inputStream.use { input ->
                    FileOutputStream(partFile, appendMode).use { out ->
                        while (true) {
                            if (isCancelled()) {
                                out.flush()
                                return Result.failure(IOException("Download cancelled"))
                            }
                            val read = input.read(buf)
                            if (read == -1) break
                            out.write(buf, 0, read)
                            downloaded += read
                            onProgress(downloaded, totalExpected)
                        }
                        out.flush()
                    }
                }
            }

            if (expectedHash != null) {
                val actualHash = sha256File(partFile)
                if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                    partFile.delete()
                    return Result.failure(
                        SecurityException("SHA-256 digest mismatch: expected $expectedHash, got $actualHash")
                    )
                }
            }

            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
            Result.success(destFile)
        } catch (se: SecurityException) {
            Result.failure(se)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    internal fun fetchSha256Sidecar(url: String): String? {
        return runCatching {
            openValidatedConnection(url, mapOf("User-Agent" to "APKForge/$appVersionName")).use { conn ->
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                Regex("\\b([a-fA-F0-9]{64})\\b").find(text)?.groupValues?.get(1)?.lowercase(Locale.US)
            }
        }.getOrNull()
    }

    internal fun openValidatedConnection(startUrl: String, headers: Map<String, String>): HttpURLConnection {
        var currentUrl = startUrl
        for (hop in 0 until MAX_REDIRECTS) {
            val uri = URI(currentUrl)
            val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
            val host = uri.host?.lowercase(Locale.US).orEmpty()
            if (requireHttps && scheme != "https") {
                throw SecurityException("Blocked non-HTTPS URL: $scheme://$host")
            }
            if (!requireHttps && scheme != "https" && scheme != "http") {
                throw SecurityException("Unsupported URL scheme: $scheme")
            }
            if (host !in allowedHosts) {
                throw SecurityException("Blocked disallowed host: $host")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                requestMethod = "GET"
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                if (loc.isBlank()) throw IOException("Redirect without Location header")
                currentUrl = URI(currentUrl).resolve(loc).toString()
                continue
            }
            return conn
        }
        throw IOException("Too many redirects (>$MAX_REDIRECTS)")
    }

    fun isAllowedUrl(url: String): Boolean {
        return runCatching {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
            val host = uri.host?.lowercase(Locale.US).orEmpty()
            val schemeOk = if (requireHttps) scheme == "https" else (scheme == "https" || scheme == "http")
            schemeOk && host in allowedHosts
        }.getOrDefault(false)
    }

    private inline fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T {
        return try {
            block(this)
        } finally {
            disconnect()
        }
    }

    companion object {
        const val MAX_REDIRECTS = 5
        val DEFAULT_ALLOWED_HOSTS = setOf(
            "api.github.com",
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com"
        )

        fun normalizeVersion(raw: String): String {
            return raw.trim().removePrefix("v").removePrefix("V")
        }

        /**
         * Compares semantic versions (supports `v1.2.3`, `1.2`, `1.2.3-rc1`).
         * Returns > 0 if `a > b`, < 0 if `a < b`, 0 if equal.
         */
        fun compareSemVer(a: String, b: String): Int {
            val cleanA = normalizeVersion(a)
            val cleanB = normalizeVersion(b)
            val mainA = cleanA.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val mainB = cleanB.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
            val maxLen = maxOf(mainA.size, mainB.size, 3)
            for (i in 0 until maxLen) {
                val pA = mainA.getOrElse(i) { 0 }
                val pB = mainB.getOrElse(i) { 0 }
                if (pA != pB) return pA.compareTo(pB)
            }
            val preA = cleanA.substringAfter('-', "")
            val preB = cleanB.substringAfter('-', "")
            if (preA == preB) return 0
            if (preA.isEmpty()) return 1 // release > prerelease
            if (preB.isEmpty()) return -1
            return preA.compareTo(preB)
        }

        fun parseRetryAfterSeconds(retryAfter: String?, rateLimitReset: String?): Long {
            retryAfter?.trim()?.toLongOrNull()?.let { return it.coerceIn(1L, 86_400L) }
            rateLimitReset?.trim()?.toLongOrNull()?.let { resetEpoch ->
                val delta = resetEpoch - (System.currentTimeMillis() / 1000L)
                if (delta > 0L) return delta.coerceIn(1L, 86_400L)
            }
            return 60L
        }

        fun sha256File(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { inp ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    val read = inp.read(buf)
                    if (read == -1) break
                    md.update(buf, 0, read)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Pure verification check for unit tests and Android PackageManager integration.
         */
        fun verifyApkIdentity(
            expectedPackageName: String,
            installedVersionCode: Long,
            installedSignerSha256: Set<String>,
            downloadedPackageName: String?,
            downloadedVersionCode: Long,
            downloadedSignerSha256: Set<String>
        ): ApkVerificationResult {
            if (downloadedPackageName.isNullOrBlank()) {
                return ApkVerificationResult(false, "Downloaded APK could not be parsed.")
            }
            if (downloadedPackageName != expectedPackageName) {
                return ApkVerificationResult(
                    false,
                    "Package mismatch: got $downloadedPackageName, expected $expectedPackageName."
                )
            }
            if (downloadedVersionCode <= installedVersionCode) {
                return ApkVerificationResult(
                    false,
                    "Version code $downloadedVersionCode is not newer than installed $installedVersionCode."
                )
            }
            val normInstalled = installedSignerSha256.map { it.lowercase(Locale.US) }.toSet()
            val normDownloaded = downloadedSignerSha256.map { it.lowercase(Locale.US) }.toSet()
            if (normInstalled.isNotEmpty() && normInstalled.intersect(normDownloaded).isEmpty()) {
                return ApkVerificationResult(
                    false,
                    "Signing certificate mismatch. Refusing to install untrusted update."
                )
            }
            return ApkVerificationResult(true, "Verified")
        }

        fun verifyDownloadedApk(context: Context, apkFile: File): ApkVerificationResult {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val installedInfo = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
                ?: return ApkVerificationResult(false, "Could not inspect installed app.")
            @Suppress("DEPRECATION")
            val archiveInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
                ?: return ApkVerificationResult(false, "Downloaded APK could not be parsed.")
            val installedCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                installedInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                installedInfo.versionCode.toLong()
            }
            val downloadedCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                archiveInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                archiveInfo.versionCode.toLong()
            }
            return verifyApkIdentity(
                expectedPackageName = context.packageName,
                installedVersionCode = installedCode,
                installedSignerSha256 = extractSignerSha256Set(installedInfo),
                downloadedPackageName = archiveInfo.packageName,
                downloadedVersionCode = downloadedCode,
                downloadedSignerSha256 = extractSignerSha256Set(archiveInfo)
            )
        }

        private fun extractSignerSha256Set(info: android.content.pm.PackageInfo): Set<String> {
            val sigBytes: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.signingInfo?.apkContentsSigners?.map { it.toByteArray() }
                    ?: info.signingInfo?.signingCertificateHistory?.map { it.toByteArray() }
                    ?: emptyList()
            } else {
                @Suppress("DEPRECATION")
                info.signatures?.map { it.toByteArray() } ?: emptyList()
            }
            val md = MessageDigest.getInstance("SHA-256")
            return sigBytes.map { bytes ->
                md.reset()
                md.digest(bytes).joinToString("") { "%02x".format(it) }
            }.toSet()
        }
    }
}
