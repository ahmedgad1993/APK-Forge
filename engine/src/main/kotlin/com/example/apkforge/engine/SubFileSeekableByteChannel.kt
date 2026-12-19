package com.example.apkforge.engine

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.SeekableByteChannel
import java.util.concurrent.atomic.AtomicLong

/**
 * Bounded read-only slice over a parent SeekableByteChannel.
 * Enables zero-copy in-place inspection of STORED inner APKs inside split bundles (.apks/.apkm/.xapk)
 * without extracting any files to disk.
 */
class SliceSeekableByteChannel(
    private val parent: SeekableByteChannel,
    private val offset: Long,
    private val sliceSize: Long,
    private val closeParentOnClose: Boolean = false
) : SeekableByteChannel {

    private var pos = 0L
    @Volatile
    private var closed = false

    override fun isOpen(): Boolean = !closed && parent.isOpen

    override fun close() {
        closed = true
        if (closeParentOnClose) {
            parent.close()
        }
    }

    override fun position(): Long {
        if (closed) throw ClosedChannelException()
        return pos
    }

    override fun position(newPosition: Long): SeekableByteChannel {
        if (closed) throw ClosedChannelException()
        if (newPosition < 0L) throw IllegalArgumentException("Negative position: $newPosition")
        pos = newPosition
        return this
    }

    override fun size(): Long {
        if (closed) throw ClosedChannelException()
        return sliceSize
    }

    override fun read(dst: ByteBuffer): Int {
        if (closed) throw ClosedChannelException()
        if (pos >= sliceSize) return -1
        val remainingInSlice = sliceSize - pos
        val oldLimit = dst.limit()
        if (dst.remaining() > remainingInSlice) {
            dst.limit(dst.position() + remainingInSlice.toInt())
        }
        return try {
            synchronized(parent) {
                parent.position(offset + pos)
                val read = parent.read(dst)
                if (read > 0) pos += read
                read
            }
        } finally {
            dst.limit(oldLimit)
        }
    }

    override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException("Read-only channel")

    override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException("Read-only channel")
}

/**
 * Thread-safe byte-counting SeekableByteChannel wrapper used to observe and verify
 * bounded central-directory I/O on large APKs/bundles.
 */
class CountingSeekableByteChannel(
    private val delegate: SeekableByteChannel
) : SeekableByteChannel {

    private val bytesRead = AtomicLong(0L)
    private val seekCount = AtomicLong(0L)

    val totalBytesRead: Long
        get() = bytesRead.get()

    val totalSeeks: Long
        get() = seekCount.get()

    override fun isOpen(): Boolean = delegate.isOpen

    override fun close() = delegate.close()

    override fun position(): Long = delegate.position()

    override fun position(newPosition: Long): SeekableByteChannel {
        seekCount.incrementAndGet()
        delegate.position(newPosition)
        return this
    }

    override fun size(): Long = delegate.size()

    override fun read(dst: ByteBuffer): Int {
        val n = delegate.read(dst)
        if (n > 0) bytesRead.addAndGet(n.toLong())
        return n
    }

    override fun write(src: ByteBuffer): Int = delegate.write(src)

    override fun truncate(size: Long): SeekableByteChannel = delegate.truncate(size)

    companion object {
        fun isSeekable(channel: SeekableByteChannel): Boolean {
            return try {
                val sz = channel.size()
                if (sz <= 0L) return false
                val orig = channel.position()
                channel.position(sz)
                channel.position(orig)
                true
            } catch (_: IOException) {
                false
            } catch (_: UnsupportedOperationException) {
                false
            }
        }
    }
}

/**
 * Delegating SeekableByteChannel whose close() is a no-op so helper ZipFile.close() calls
 * do not close an outer channel still owned and closed by the caller's .use {} block.
 */
class NonClosingSeekableByteChannel(
    private val delegate: SeekableByteChannel
) : SeekableByteChannel by delegate {
    override fun close() {
        // No-op: outer owner manages delegate lifecycle.
    }
}
