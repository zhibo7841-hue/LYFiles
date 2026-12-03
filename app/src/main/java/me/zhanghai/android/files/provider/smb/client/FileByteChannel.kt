/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.smbj.connection.AuthenticatedTransportFactory
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.io.ByteChunkProvider
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.FileAccessor
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.EMPTY
import me.zhanghai.android.files.provider.common.map
import me.zhanghai.android.files.util.closeSafe
import me.zhanghai.android.files.util.findCauseByClass
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ClosedByInterruptException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

class FileByteChannel @JvmOverloads constructor(
    private val file: File,
    isAppend: Boolean,
    private val ownsFile: Boolean = true
// A pending read can still receive a reply after a local wait ends.
) : AbstractFileByteChannel(
    isAppend, shouldCancelRead = false,
    readWaitTimeoutMillis = file.diskShare.treeConnect.config.readTimeout.takeIf { it > 0 } ?: 60_000L
) {
    private class Read(val wire: Future<*>, val deadline: Long, data: Future<ByteBuffer>) :
        Future<ByteBuffer> by data

    @Throws(IOException::class)
    override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> {
        val timeout = file.diskShare.treeConnect.config.readTimeout.takeIf { it > 0 } ?: 60_000L
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout)
        val wire = try {
            FileAccessor.readAsync(file, position, size)
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
        val data = wire.map(
            { response ->
                when (response.header.statusCode) {
                    NtStatus.STATUS_END_OF_FILE.value -> {
                        return@map ByteBuffer::class.EMPTY
                    }
                    NtStatus.STATUS_SUCCESS.value -> {}
                    else -> throw SMBApiException(response.header, "Read failed for $this")
                        .toIOException()
                }
                val data = response.data
                if (data.isEmpty()) {
                    return@map ByteBuffer::class.EMPTY
                }
                val length = data.size.coerceAtMost(size)
                ByteBuffer.wrap(data, 0, length)
            }, { e ->
                e.findCauseByClass<TimeoutException>()
                    ?: ExecutionException(SMBRuntimeException(e).toIOException())
            }
        )

        return Read(wire, deadline, data)
    }

    override fun onDiscardedRead(read: Future<ByteBuffer>) {
        val request = read as Read
        if (request.wire.isDone) return
        val owner = file.diskShare.treeConnect.session.connection
        var interrupted = Thread.interrupted()
        try {
            while (!request.wire.isDone && owner.isConnected) {
                val remaining = request.deadline - System.nanoTime()
                if (remaining <= 0) {
                    AuthenticatedTransportFactory.retire(owner, IOException("Abandoned SMB channel READ timed out"))
                    return
                }
                try {
                    request.wire.get(remaining, TimeUnit.NANOSECONDS)
                    return
                } catch (e: Exception) {
                    if (request.wire.isDone) return
                    if (e.localSmbInterrupt() != null || Thread.currentThread().isInterrupted) {
                        interrupted = true
                        Thread.interrupted()
                    } else {
                        // The pinned wire future reports an expired timed wait wrapped in ExecutionException.
                        AuthenticatedTransportFactory.retire(owner, e)
                        return
                    }
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        val sourcePosition = source.position()
        val bytesWritten = try {
            file.write(ByteBufferChunkProvider(source, position))
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
        source.position(sourcePosition + bytesWritten)
    }

    internal fun readFileInformation(): FileInformation = try {
        file.getFileInformation(FileAllInformation::class.java).toFileInformation()
    } catch (e: SMBRuntimeException) {
        throw e.toIOException()
    }

    // This handle came from an exclusive CREATE. Never reopen the pathname for rollback.
    internal fun writeNewCopy(copy: () -> Unit) = use {
        try {
            copy()
        } catch (failure: Throwable) {
            try {
                file.deleteOnClose()
            } catch (cleanup: Exception) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    // Only used on a newly created handle owned exclusively by one sequential upload.
    internal fun uploadFrom(
        input: InputStream, blockSize: Int, depth: Int, intervalMillis: Long, listener: ((Long) -> Unit)?
    ) = SmbUpload(file, blockSize, depth).copy(input, intervalMillis, listener)

    internal fun downloadTo(window: SmbDownload, output: OutputStream, size: Long,
                            block: Int, interval: Long, listener: ((Long) -> Unit)?) =
        window.copy(file, output, size, block, interval, listener)

    @Throws(IOException::class)
    override fun onTruncate(size: Long) {
        try {
            file.setLength(size)
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
    }

    @Throws(IOException::class)
    override fun onSize(): Long =
        try {
            file.getFileInformation(FileStandardInformation::class.java).endOfFile
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }

    @Throws(IOException::class)
    override fun onForce(metaData: Boolean) {
        try {
            file.flush()
        } catch (e: SMBRuntimeException) {
            throw e.toIOException()
        }
    }

    private fun SMBRuntimeException.toIOException(): IOException =
        when {
            findCauseByClass<SMBApiException>()
                .let { it != null && it.status == NtStatus.STATUS_FILE_CLOSED } -> {
                setClosed()
                AsynchronousCloseException().apply { initCause(this@toIOException) }
            }
            localSmbInterrupt() != null -> {
                closeSafe()
                ClosedByInterruptException().apply { initCause(this@toIOException) }
            }
            else -> IOException(this)
        }

    @Throws(IOException::class)
    override fun onClose() {
        if (!ownsFile) return
        val interrupted = Thread.interrupted()
        try {
            file.close()
        } catch (e: SMBRuntimeException) {
            throw when {
                e.localSmbInterrupt() != null ->
                    InterruptedIOException().apply { initCause(e) }
                else -> IOException(e)
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private class ByteBufferChunkProvider(
        private val buffer: ByteBuffer,
        offset: Long
    ) : ByteChunkProvider() {
        init {
            this.offset = offset
        }

        override fun isAvailable(): Boolean = buffer.hasRemaining()

        override fun bytesLeft(): Int = buffer.remaining()

        override fun prepareWrite(maxBytesToPrepare: Int) {}

        override fun getChunk(chunk: ByteArray): Int {
            val length = chunk.size.coerceAtMost(buffer.remaining())
            buffer.get(chunk, 0, length)
            return length
        }
    }
}
