package com.example

import com.example.apkforge.updater.GitHubReleaseInfo
import com.example.apkforge.updater.GitHubUpdaterClient
import com.example.apkforge.updater.UpdateCheckResult
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

class GitHubUpdaterTest {

    private fun startServer(handler: (HttpServer) -> Unit): Pair<HttpServer, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        handler(server)
        server.start()
        return server to "http://127.0.0.1:${server.address.port}"
    }

    private fun sha256(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun semVerCompareTable() {
        assertTrue(GitHubUpdaterClient.compareSemVer("1.1.0", "1.0.0") > 0)
        assertTrue(GitHubUpdaterClient.compareSemVer("v2.0", "1.9.9") > 0)
        assertEquals(0, GitHubUpdaterClient.compareSemVer("v1.0.0", "1.0"))
        assertTrue(GitHubUpdaterClient.compareSemVer("1.0.0", "1.0.1") < 0)
        assertTrue(GitHubUpdaterClient.compareSemVer("1.2.0", "1.2.0-beta1") > 0)
        assertTrue(GitHubUpdaterClient.compareSemVer("1.2.0-alpha", "1.2.0-beta") < 0)
    }

    @Test
    fun etag304ReturnsNotModified() {
        val receivedIfNoneMatch = AtomicReference<String?>(null)
        val (server, baseUrl) = startServer { s ->
            s.createContext("/repos/owner/repo/releases/latest") { ex ->
                receivedIfNoneMatch.set(ex.requestHeaders.getFirst("If-None-Match"))
                ex.responseHeaders.add("ETag", "\"etag-v2\"")
                ex.sendResponseHeaders(304, -1)
                ex.close()
            }
        }
        try {
            val client = GitHubUpdaterClient(
                appVersionName = "1.0",
                repoOwner = "owner",
                repoName = "repo",
                baseApiUrl = baseUrl,
                allowedHosts = setOf("127.0.0.1"),
                requireHttps = false
            )
            val res = client.checkLatestRelease("\"etag-v1\"")
            assertEquals("\"etag-v1\"", receivedIfNoneMatch.get())
            assertTrue(res is UpdateCheckResult.NotModified)
            assertEquals("\"etag-v2\"", (res as UpdateCheckResult.NotModified).etag)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun rateLimitReturnsRetryAfter() {
        val (server, baseUrl) = startServer { s ->
            s.createContext("/repos/owner/repo/releases/latest") { ex ->
                ex.responseHeaders.add("Retry-After", "120")
                val body = """{"message":"API rate limit exceeded"}""".toByteArray()
                ex.sendResponseHeaders(429, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        try {
            val client = GitHubUpdaterClient(
                appVersionName = "1.0",
                repoOwner = "owner",
                repoName = "repo",
                baseApiUrl = baseUrl,
                allowedHosts = setOf("127.0.0.1"),
                requireHttps = false
            )
            val res = client.checkLatestRelease(null)
            assertTrue(res is UpdateCheckResult.RateLimited)
            assertEquals(120L, (res as UpdateCheckResult.RateLimited).retryAfterSeconds)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun redirectToDisallowedHostIsBlocked() {
        val (server, baseUrl) = startServer { s ->
            s.createContext("/repos/owner/repo/releases/latest") { ex ->
                ex.responseHeaders.add("Location", "https://evil.example.com/payload.json")
                ex.sendResponseHeaders(302, -1)
                ex.close()
            }
        }
        try {
            val client = GitHubUpdaterClient(
                appVersionName = "1.0",
                repoOwner = "owner",
                repoName = "repo",
                baseApiUrl = baseUrl,
                allowedHosts = setOf("127.0.0.1"),
                requireHttps = false
            )
            val res = client.checkLatestRelease(null)
            assertTrue(res is UpdateCheckResult.Error)
            assertTrue((res as UpdateCheckResult.Error).message.contains("disallowed", ignoreCase = true))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun draftAndPrereleaseAreIgnored() {
        val client = GitHubUpdaterClient("1.0", "owner", "repo")
        val draftJson = """{"tag_name":"v2.0","draft":true,"prerelease":false,"assets":[{"name":"app.apk","browser_download_url":"https://github.com/o/r/releases/download/v2/app.apk","size":100}]}"""
        val preJson = """{"tag_name":"v2.0-rc1","draft":false,"prerelease":true,"assets":[{"name":"app.apk","browser_download_url":"https://github.com/o/r/releases/download/v2/app.apk","size":100}]}"""
        assertEquals(null, client.parseReleaseJson(draftJson))
        assertEquals(null, client.parseReleaseJson(preJson))
    }

    @Test
    fun digestMismatchDeletesPartFileAndFails() {
        val payload = "tampered-apk-bytes".toByteArray()
        val (server, baseUrl) = startServer { s ->
            s.createContext("/asset.apk") { ex ->
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }
        val dest = File.createTempFile("upd_bad_", ".apk").apply { delete() }
        try {
            val client = GitHubUpdaterClient(
                appVersionName = "1.0",
                repoOwner = "owner",
                repoName = "repo",
                baseApiUrl = baseUrl,
                allowedHosts = setOf("127.0.0.1"),
                requireHttps = false
            )
            val release = GitHubReleaseInfo(
                tagName = "v1.1",
                versionName = "1.1",
                changelogShort = "fix",
                htmlUrl = "$baseUrl/rel",
                apkAssetName = "asset.apk",
                apkDownloadUrl = "$baseUrl/asset.apk",
                apkSizeBytes = payload.size.toLong(),
                expectedSha256Hex = "0".repeat(64),
                sha256AssetUrl = null
            )
            val result = client.downloadReleaseApk(release, dest, isCancelled = { false }) { _, _ -> }
            assertTrue(result.isFailure)
            assertFalse(dest.exists())
            assertFalse(File(dest.parentFile, "${dest.name}.part").exists())
        } finally {
            dest.delete()
            server.stop(0)
        }
    }

    @Test
    fun resumeFromPartFileUsesRangeHeaderAndVerifiesHash() {
        val payload = "0123456789abcdefghijklmnopqrstuvwxyz".toByteArray()
        val expectedHash = sha256(payload)
        val rangeSeen = AtomicReference<String?>(null)
        val (server, baseUrl) = startServer { s ->
            s.createContext("/resume.apk") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                rangeSeen.set(range)
                if (range != null && range.startsWith("bytes=")) {
                    val start = range.removePrefix("bytes=").substringBefore('-').toInt()
                    val slice = payload.copyOfRange(start, payload.size)
                    ex.sendResponseHeaders(206, slice.size.toLong())
                    ex.responseBody.use { it.write(slice) }
                } else {
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
        }
        val dest = File.createTempFile("upd_ok_", ".apk").apply { delete() }
        val part = File(dest.parentFile, "${dest.name}.part")
        part.writeBytes(payload.copyOfRange(0, 10))
        try {
            val client = GitHubUpdaterClient(
                appVersionName = "1.0",
                repoOwner = "owner",
                repoName = "repo",
                baseApiUrl = baseUrl,
                allowedHosts = setOf("127.0.0.1"),
                requireHttps = false
            )
            val release = GitHubReleaseInfo(
                tagName = "v1.1",
                versionName = "1.1",
                changelogShort = "fix",
                htmlUrl = "$baseUrl/rel",
                apkAssetName = "resume.apk",
                apkDownloadUrl = "$baseUrl/resume.apk",
                apkSizeBytes = payload.size.toLong(),
                expectedSha256Hex = expectedHash,
                sha256AssetUrl = null
            )
            val result = client.downloadReleaseApk(release, dest, isCancelled = { false }) { _, _ -> }
            assertEquals("bytes=10-", rangeSeen.get())
            assertTrue(result.isSuccess)
            assertTrue(dest.exists())
            assertEquals(expectedHash, sha256(dest.readBytes()))
            assertFalse(part.exists())
        } finally {
            dest.delete()
            part.delete()
            server.stop(0)
        }
    }

    @Test
    fun cancelStopsDownloadBeforeCompletion() {
        val payload = ByteArray(128 * 1024) { 42 }
        val (server, baseUrl) = startServer { s ->
            s.createContext("/cancel.apk") { ex ->
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }
        val dest = File.createTempFile("upd_cancel_", ".apk").apply { delete() }
        try {
            val client = GitHubUpdaterClient(
                appVersionName = "1.0",
                repoOwner = "owner",
                repoName = "repo",
                baseApiUrl = baseUrl,
                allowedHosts = setOf("127.0.0.1"),
                requireHttps = false
            )
            val release = GitHubReleaseInfo(
                tagName = "v1.2",
                versionName = "1.2",
                changelogShort = "",
                htmlUrl = "$baseUrl/rel",
                apkAssetName = "cancel.apk",
                apkDownloadUrl = "$baseUrl/cancel.apk",
                apkSizeBytes = payload.size.toLong(),
                expectedSha256Hex = null,
                sha256AssetUrl = null
            )
            val result = client.downloadReleaseApk(release, dest, isCancelled = { true }) { _, _ -> }
            assertTrue(result.isFailure)
            assertFalse(dest.exists())
        } finally {
            dest.delete()
            File(dest.parentFile, "${dest.name}.part").delete()
            server.stop(0)
        }
    }

    @Test
    fun signatureMismatchAndDowngradeAreRefused() {
        val mismatch = GitHubUpdaterClient.verifyApkIdentity(
            expectedPackageName = "com.apkforge.gad",
            installedVersionCode = 1L,
            installedSignerSha256 = setOf("aaa111"),
            downloadedPackageName = "com.apkforge.gad",
            downloadedVersionCode = 2L,
            downloadedSignerSha256 = setOf("bbb222")
        )
        assertFalse(mismatch.ok)
        assertTrue(mismatch.reason.contains("mismatch", ignoreCase = true))

        val downgrade = GitHubUpdaterClient.verifyApkIdentity(
            expectedPackageName = "com.apkforge.gad",
            installedVersionCode = 5L,
            installedSignerSha256 = setOf("aaa111"),
            downloadedPackageName = "com.apkforge.gad",
            downloadedVersionCode = 5L,
            downloadedSignerSha256 = setOf("aaa111")
        )
        assertFalse(downgrade.ok)

        val valid = GitHubUpdaterClient.verifyApkIdentity(
            expectedPackageName = "com.apkforge.gad",
            installedVersionCode = 1L,
            installedSignerSha256 = setOf("aaa111"),
            downloadedPackageName = "com.apkforge.gad",
            downloadedVersionCode = 2L,
            downloadedSignerSha256 = setOf("AAA111")
        )
        assertTrue(valid.ok)
    }
}
