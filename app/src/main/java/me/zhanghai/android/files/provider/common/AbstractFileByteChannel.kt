/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout
import me.zhanghai.android.files.util.closeSafe
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonReadableChannelException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

abstract class AbstractFileByteChannel(
    private val isAppend: Boolean,
    private val shouldCancelRead: Boolean = true,
    private val joinCancelledRead: Boolean = false,
    private val readWaitTimeoutMillis: Long? = null
) : ForceableChannel, SeekableByteChannel {
    private var position = 0L
    private val readBuffer = ReadBuffer()
    private val ioLock = Any()

    private enum class State { OPEN, CLOSING, REMOTE_CLOSED, CLOSED }

    private var state = State.OPEN
    private val closeLock = Any()

    @Throws(IOException::class)
    final override fun read(destination: ByteBuffer): Int {
        ensureOpen()
        if (isAppend) {
            throw NonReadableChannelException()
        }
        val remaining = destination.remaining()
        if (remaining == 0) {
            return 0
        }
        return withOpenIo {
            readBuffer.read(destination).also {
                if (it != -1) {
                    position += it
                }
            }
        }
    }

    protected open fun onReadAsync(
        position: Long,
        size: Int,
        timeoutMillis: Long
    ): Future<ByteBuffer> =
        @OptIn(DelicateCoroutinesApi::class)
        GlobalScope.async(Dispatchers.IO) {
            withTimeout(timeoutMillis) {
                runInterruptible {
                    onRead(position, size)
                }
            }
        }
            .asFuture()

    @Throws(IOException::class)
    protected open fun onRead(position: Long, size: Int): ByteBuffer {
        throw NotImplementedError()
    }

    @Throws(IOException::class)
    final override fun write(source: ByteBuffer): Int {
        ensureOpen()
        val remaining = source.remaining()
        if (remaining == 0) {
            return 0
        }
        return withOpenIo {
            if (isAppend) {
                onAppend(source)
                position = onSize()
            } else {
                onWrite(position, source)
                position += remaining - source.remaining()
            }
            remaining
        }
    }

    @Throws(IOException::class)
    protected abstract fun onWrite(position: Long, source: ByteBuffer)

    @Throws(IOException::class)
    protected open fun onAppend(source: ByteBuffer) {
        val position = onSize()
        onWrite(position, source)
    }

    @Throws(IOException::class)
    final override fun position(): Long {
        ensureOpen()
        return withOpenIo {
            if (isAppend) {
                position = onSize()
            }
            position
        }
    }

    final override fun position(newPosition: Long): SeekableByteChannel {
        ensureOpen()
        if (isAppend) {
            // Ignored.
            return this
        }
        withOpenIo {
            readBuffer.reposition(position, newPosition)
            position = newPosition
        }
        return this
    }

    @Throws(IOException::class)
    final override fun size(): Long {
        ensureOpen()
        return withOpenIo { onSize() }
    }

    @Throws(IOException::class)
    final override fun truncate(size: Long): SeekableByteChannel {
        ensureOpen()
        require(size >= 0)
        withOpenIo {
            val currentSize = onSize()
            if (size >= currentSize) {
                return this
            }
            onTruncate(size)
            position = position.coerceAtMost(size)
        }
        return this
    }

    @Throws(IOException::class)
    protected abstract fun onTruncate(size: Long)

    @Throws(IOException::class)
    protected abstract fun onSize(): Long

    @Throws(IOException::class)
    final override fun force(metaData: Boolean) {
        ensureOpen()
        withOpenIo {
            onForce(metaData)
        }
    }

    @Throws(IOException::class)
    protected open fun onForce(metaData: Boolean) {}

    @Throws(ClosedChannelException::class)
    private fun ensureOpen() {
        synchronized(closeLock) {
            if (state != State.OPEN) {
                throw ClosedChannelException()
            }
        }
    }

    private inline fun <T> withOpenIo(block: () -> T): T = synchronized(ioLock) {
        // A caller may have queued before close published its intent.
        ensureOpen()
        block()
    }

    final override fun isOpen(): Boolean = synchronized(closeLock) { state == State.OPEN }

    @Throws(IOException::class)
    final override fun close() {
        synchronized(closeLock) {
            if (state == State.OPEN) state = State.CLOSING
        }
        // Publish closure before waiting for I/O. An interrupted caller can reenter here
        // while it holds ioLock. Concurrent closers wait for the one cleanup to finish.
        synchronized(ioLock) {
            val closeHandle = synchronized(closeLock) {
                if (state == State.CLOSED) return
                val needed = state != State.REMOTE_CLOSED
                state = State.CLOSED
                needed
            }
            if (shouldCancelRead) {
                readBuffer.closeSafe()
                if (closeHandle) onClose()
            } else {
                // The SMB server gets the original handle CLOSE before we wait for its last READ.
                try {
                    if (closeHandle) onClose()
                } finally {
                    readBuffer.closeSafe()
                }
            }
        }
    }

    protected fun setClosed() {
        synchronized(closeLock) {
            // A peer-confirmed close still leaves local read-buffer cleanup to close().
            if (state != State.CLOSED) state = State.REMOTE_CLOSED
        }
    }

    @Throws(IOException::class)
    protected open fun onClose() {}

    // SMB retains a submitted READ until its response or original deadline.
    protected open fun onDiscardedRead(read: Future<ByteBuffer>) {}

    private inner class ReadBuffer : Closeable {
        private val buffer = ByteBuffer.allocate(BUFFER_SIZE).apply { limit(0) }
        private var bufferedPosition = 0L

        private var pendingRead: Future<ByteBuffer>? = null
        private var pendingReadTimedOut = false
        private val pendingReadLock = Any()

        @Throws(IOException::class)
        fun read(destination: ByteBuffer): Int {
            if (!buffer.hasRemaining()) {
                readIntoBuffer()
                if (!buffer.hasRemaining()) {
                    return -1
                }
            }
            val length = destination.remaining().coerceAtMost(buffer.remaining())
            val bufferLimit = buffer.limit()
            buffer.limit(buffer.position() + length)
            destination.put(buffer)
            buffer.limit(bufferLimit)
            return length
        }

        @Throws(IOException::class)
        private fun readIntoBuffer() {
            val future = synchronized(pendingReadLock) {
                pendingRead?.also { pendingRead = null }
            } ?: readIntoBufferAsync()
            // Android may immediately retry a failed proxy read at the same offset. Poll the
            // retained request for a late reply without granting it a second full timeout.
            val waitMillis = if (pendingReadTimedOut) 1L else readWaitTimeoutMillis
            pendingReadTimedOut = false
            val newBuffer = try {
                if (waitMillis != null) {
                    future.get(waitMillis, TimeUnit.MILLISECONDS)
                } else {
                    future.get()
                }
            } catch (e: TimeoutException) {
                // The request still belongs to this offset. A subsequent read can consume its
                // late response without submitting a duplicate or cancelling a shared transport.
                if (readWaitTimeoutMillis != null) {
                    pendingReadTimedOut = true
                    synchronized(pendingReadLock) { pendingRead = future }
                }
                throw IOException("Timed out waiting for file data", e)
            } catch (e: CancellationException) {
                onDiscardedRead(future)
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: InterruptedException) {
                onDiscardedRead(future)
                throw InterruptedIOException().apply { initCause(e) }
            } catch (e: ExecutionException) {
                onDiscardedRead(future)
                val exception = e.cause ?: e
                if (exception is IOException) {
                    throw exception
                } else {
                    throw IOException(exception)
                }
            }
            buffer.clear()
            buffer.put(newBuffer)
            buffer.flip()
            if (!buffer.hasRemaining()) {
                return
            }
            bufferedPosition += buffer.remaining()
            if (isOpen()) {
                synchronized(pendingReadLock) {
                    pendingRead = readIntoBufferAsync()
                }
            }
        }

        private fun readIntoBufferAsync(): Future<ByteBuffer> =
            onReadAsync(bufferedPosition, BUFFER_SIZE, TIMEOUT_MILLIS)

        fun reposition(oldPosition: Long, newPosition: Long) {
            if (newPosition == oldPosition) {
                return
            }
            val newBufferPosition = buffer.position() + (newPosition - oldPosition)
            if (newBufferPosition in 0..buffer.limit()) {
                buffer.position(newBufferPosition.toInt())
            } else {
                cancelPendingRead()
                buffer.limit(0)
                bufferedPosition = newPosition
            }
        }

        override fun close() {
            cancelPendingRead()
        }

        private fun cancelPendingRead() {
            pendingReadTimedOut = false
            val future = synchronized(pendingReadLock) {
                pendingRead.also { pendingRead = null }
            } ?: return
            if (shouldCancelRead) {
                future.cancel(true)
                if (joinCancelledRead) {
                    try {
                        future.get()
                    } catch (_: Exception) {
                        // The original provider owns cancellation.
                    }
                }
            } else {
                onDiscardedRead(future)
            }
        }
    }

    companion object {
        private const val BUFFER_SIZE = 1024 * 1024
        private const val TIMEOUT_MILLIS = 15_000L
    }
}
