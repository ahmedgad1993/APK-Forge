package com.example.apkforge.engine

import org.apache.commons.compress.archivers.zip.ZipFile as ApacheZipFile
import java.io.File
import java.nio.channels.SeekableByteChannel

/**
 * Compatibility helper for opening Commons Compress ZipFile safely from Files or SeekableByteChannels
 * across Android API 26+ and Robolectric JVM runtimes.
 */
object ZipCompat {
    @Suppress("DEPRECATION")
    fun openZip(file: File): ApacheZipFile = ApacheZipFile(file)

    @Suppress("DEPRECATION")
    fun openZip(channel: SeekableByteChannel, name: String = "stream.zip"): ApacheZipFile =
        ApacheZipFile(NonClosingSeekableByteChannel(channel), name, "UTF8", true)
}
