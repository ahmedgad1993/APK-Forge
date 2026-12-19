package com.example

import com.example.apkforge.tools.ApkToolsEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkToolsEngineTest {

    private fun createSampleZip(): File {
        val f = File.createTempFile("tools_sample_", ".apk")
        ZipOutputStream(FileOutputStream(f)).use { zos ->
            zos.putNextEntry(ZipEntry("META-INF/hello.txt"))
            zos.write("hello world".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("assets/data.json"))
            zos.write("""{"ok":true}""".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00))
            zos.closeEntry()
        }
        return f
    }

    @Test
    fun archiveBrowserListsFiltersPreviewsAndExtracts() {
        val sample = createSampleZip()
        val outZip = File.createTempFile("tools_extract_", ".zip").apply { delete() }
        try {
            val all = ApkToolsEngine.listArchiveEntries(sample)
            assertEquals(3, all.size)

            val filtered = ApkToolsEngine.listArchiveEntries(sample, "json")
            assertEquals(1, filtered.size)
            assertTrue(filtered.first().isTextPreviewable)

            val preview = ApkToolsEngine.readEntryTextPreview(sample, "META-INF/hello.txt")
            assertEquals("hello world", preview)

            val count = ApkToolsEngine.extractSelectedEntriesToZip(
                sample,
                setOf("META-INF/hello.txt", "../evil.txt", "assets/data.json"),
                outZip
            )
            assertEquals(2, count)
            assertTrue(outZip.exists() && outZip.length() > 0L)
        } finally {
            sample.delete()
            outZip.delete()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun archiveBrowserBlocksPathTraversal() {
        val sample = createSampleZip()
        try {
            ApkToolsEngine.readEntryTextPreview(sample, "../../etc/passwd")
        } finally {
            sample.delete()
        }
    }

    @Test
    fun resignAndAlignProducesDifferentSignerAndValidAlignment() {
        val sample = File.createTempFile("tools_real_", ".apk")
        javaClass.classLoader!!.getResourceAsStream("fixtures/sample_universal.apk")!!.use { inp ->
            sample.outputStream().use { out -> inp.copyTo(out) }
        }
        val signed = File.createTempFile("tools_signed_", ".apk").apply { delete() }
        try {
            val outcome = ApkToolsEngine.resignAndAlignApk(
                inputApk = sample,
                outputApk = signed,
                enable16Kb = true,
                enableV1 = true,
                enableV2 = true,
                enableV3 = true
            )
            assertTrue(signed.exists() && signed.length() > 0L)
            assertTrue(outcome.is4ByteAligned)
            assertTrue(outcome.is16KbAligned)
            assertTrue(outcome.afterSha256.isNotBlank())
            assertNotEquals(outcome.beforeSha256, outcome.afterSha256)
        } finally {
            sample.delete()
            signed.delete()
        }
    }

    @Test
    fun computeHashesReturnsValidLengths() {
        val sample = createSampleZip()
        try {
            val (md5, sha1, sha256) = ApkToolsEngine.computeHashes(sample)
            assertEquals(32, md5.length)
            assertEquals(40, sha1.length)
            assertEquals(64, sha256.length)
        } finally {
            sample.delete()
        }
    }
}
