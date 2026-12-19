package com.example

import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.ui.CloneBatchPlanner
import com.example.apkforge.ui.CloneNumberingHelper
import com.example.apkforge.updater.GitHubReleaseInfo
import com.example.apkforge.updater.GitHubUpdaterClient
import com.example.apkforge.updater.UpdateCheckResult
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest

/**
 * Reproduce-first verification suite for v1.0.1 hypotheses (Section 3 of master prompt).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReproduceBugsV101Test {

    private fun startServer(handler: (HttpServer) -> Unit): Pair<HttpServer, String> {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        handler(server)
        server.start()
        return server to "http://127.0.0.1:${server.address.port}"
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun u4_http404ReturnsNoReleasesYetResult() {
        val (server, baseUrl) = startServer { s ->
            s.createContext("/repos/owner/repo/releases/latest") { ex ->
                val body = """{"message":"Not Found"}""".toByteArray()
                ex.sendResponseHeaders(404, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
        }
        try {
            val client = GitHubUpdaterClient("1.0.1", "owner", "repo", baseUrl, setOf("127.0.0.1"), requireHttps = false)
            val res = client.checkLatestRelease(null)
            assertTrue("Expected UpToDate or NoReleasesYet for 404, got $res", res is UpdateCheckResult.NoReleasesYet)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun u4_ambiguousMultipleApksWithoutPreferredNameReturnsNullOrError() {
        val client = GitHubUpdaterClient("1.0.1", "owner", "repo")
        val ambiguousJson = """
            {
              "tag_name": "v1.0.2",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"id": 1, "name": "app-arm64.apk", "browser_download_url": "https://github.com/o/r/releases/download/v1.0.2/app-arm64.apk", "size": 100},
                {"id": 2, "name": "app-x86.apk", "browser_download_url": "https://github.com/o/r/releases/download/v1.0.2/app-x86.apk", "size": 100}
              ]
            }
        """.trimIndent()
        assertNull("Ambiguous multi-APK release must not guess first APK", client.parseReleaseJson(ambiguousJson))
    }

    @Test
    fun u4_preferredAssetNameIsSelectedDeterministically() {
        val client = GitHubUpdaterClient("1.0.1", "owner", "repo")
        val json = """
            {
              "tag_name": "v1.0.2",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"id": 1, "name": "other-debug.apk", "browser_download_url": "https://github.com/o/r/releases/download/v1.0.2/other-debug.apk", "size": 100},
                {"id": 2, "name": "APK-Forge-1.0.2.apk", "browser_download_url": "https://github.com/o/r/releases/download/v1.0.2/APK-Forge-1.0.2.apk", "size": 200}
              ]
            }
        """.trimIndent()
        val parsed = client.parseReleaseJson(json)
        assertNotNull(parsed)
        assertEquals("APK-Forge-1.0.2.apk", parsed!!.apkAssetName)
        assertEquals(200L, parsed.apkSizeBytes)
    }

    @Test
    fun u4_completePartFileHandlingOn416RecoversWithoutPermanentFailure() {
        val payload = "complete-release-payload-bytes".toByteArray()
        val expectedHash = sha256(payload)
        val (server, baseUrl) = startServer { s ->
            s.createContext("/release.apk") { ex ->
                val range = ex.requestHeaders.getFirst("Range")
                if (range != null) {
                    ex.responseHeaders.add("Content-Range", "bytes */${payload.size}")
                    ex.sendResponseHeaders(416, -1)
                    ex.close()
                } else {
                    ex.sendResponseHeaders(200, payload.size.toLong())
                    ex.responseBody.use { it.write(payload) }
                }
            }
        }
        val dest = File.createTempFile("upd_416_", ".apk").apply { delete() }
        val part = File(dest.parentFile, "${dest.name}.part")
        part.writeBytes(payload)
        try {
            val client = GitHubUpdaterClient("1.0.1", "owner", "repo", baseUrl, setOf("127.0.0.1"), requireHttps = false)
            val rel = GitHubReleaseInfo(
                tagName = "v1.0.2",
                versionName = "1.0.2",
                changelogShort = "",
                htmlUrl = "$baseUrl/rel",
                apkAssetName = "APK-Forge-1.0.2.apk",
                apkDownloadUrl = "$baseUrl/release.apk",
                apkSizeBytes = payload.size.toLong(),
                expectedSha256Hex = expectedHash,
                sha256AssetUrl = null
            )
            val result = client.downloadReleaseApk(rel, dest, isCancelled = { false }) { _, _ -> }
            assertTrue("Expected 416 with complete matching part to succeed, got $result", result.isSuccess)
            assertTrue(dest.exists())
            assertEquals(expectedHash, sha256(dest.readBytes()))
        } finally {
            dest.delete()
            part.delete()
            server.stop(0)
        }
    }

    @Test
    fun u4_sizeMismatchIsRejectedEvenWithoutHash() {
        val payload = "short".toByteArray()
        val (server, baseUrl) = startServer { s ->
            s.createContext("/short.apk") { ex ->
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }
        val dest = File.createTempFile("upd_size_", ".apk").apply { delete() }
        try {
            val client = GitHubUpdaterClient("1.0.1", "owner", "repo", baseUrl, setOf("127.0.0.1"), requireHttps = false)
            val rel = GitHubReleaseInfo(
                tagName = "v1.0.2",
                versionName = "1.0.2",
                changelogShort = "",
                htmlUrl = "$baseUrl/rel",
                apkAssetName = "short.apk",
                apkDownloadUrl = "$baseUrl/short.apk",
                apkSizeBytes = 9999L,
                expectedSha256Hex = null,
                sha256AssetUrl = null
            )
            val result = client.downloadReleaseApk(rel, dest, isCancelled = { false }) { _, _ -> }
            assertTrue("Size mismatch must fail download", result.isFailure)
            assertFalse(dest.exists())
        } finally {
            dest.delete()
            File(dest.parentFile, "${dest.name}.part").delete()
            server.stop(0)
        }
    }

    @Test
    fun q3_basePackageEndingInDigitsDoesNotGetCorrupted() {
        val s = CloneNumberingHelper.suggestNextIdentity(
            basePackageName = "com.example.v2",
            baseAppLabel = "App V2",
            selfPackageName = "com.apkforge.gad",
            existingPackages = emptySet(),
            existingLabels = emptySet(),
            isPackageInstalled = { false }
        )
        assertTrue(
            "Expected legitimate digit suffix 'v2' to be preserved in ${s.packageId}",
            s.packageId.startsWith("com.example.v2")
        )
    }

    @Test
    fun q2_batchPlannerAllowsUpTo20Copies() {
        val planned = CloneBatchPlanner.planIdentities(
            basePackageName = "com.demo.app",
            baseAppLabel = "Demo",
            requestedPackageId = null,
            requestedLabel = null,
            copiesCount = 12,
            selfPackageName = "com.apkforge.gad",
            existingPackages = emptySet(),
            existingLabels = emptySet(),
            isPackageInstalled = { false }
        )
        assertEquals(12, planned.size)
        assertEquals(12, planned.map { it.packageId }.toSet().size)
    }

    @Test
    fun i1_failedConfirmLaunchRetainsPendingIntent() {
        InstallSessionBus.clearState()
        val fakeIntent = android.content.Intent("com.example.ACTION_CONFIRM")
        InstallSessionBus.setPendingConfirmForRetry(fakeIntent, "com.demo.app", com.example.apkforge.UiError("Launch failed", "ActivityNotFound"))
        assertNotNull(InstallSessionBus.uiState.value.pendingConfirmIntent)
        assertNotNull(InstallSessionBus.uiState.value.error)
        InstallSessionBus.clearState()
    }
}
