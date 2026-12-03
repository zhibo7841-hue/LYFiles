package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.io.ByteChunkProvider
import com.hierynomus.smbj.share.File
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import me.zhanghai.android.files.file.openProxy
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.ClosedChannelException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class FileByteChannelCloseTest {
    @Test fun proxyAllocationTransfersOwnershipOnlyAfterSuccess() {
        val channel = mock(java8.nio.channels.SeekableByteChannel::class.java)
        assertEquals(7, channel.openProxy { 7 })
        verify(channel, never()).close()
        val failed = java.io.IOException("allocation failed")
        val cleanup = java.io.IOException("close failed")
        doThrow(cleanup).`when`(channel).close()
        assertSame(failed, assertThrows(java.io.IOException::class.java) { channel.openProxy { throw failed } })
        assertArrayEquals(arrayOf(cleanup), failed.suppressed)
        verify(channel).close()
    }

    private fun verifyConcurrentClose(failure: SMBRuntimeException, remoteAlreadyClosed: Boolean) {
        val file = mock(File::class.java, RETURNS_DEEP_STUBS)
        val entered = CountDownLatch(1)
        val finishIo = CountDownLatch(1)
        doAnswer {
            entered.countDown()
            check(finishIo.await(2, TimeUnit.SECONDS))
            throw failure
        }.`when`(file).write(any(ByteChunkProvider::class.java))
        val channel = FileByteChannel(file, false)
        fun write() = channel.write(ByteBuffer.wrap(byteArrayOf(1)))
        val inFlight = FutureTask { assertThrows(AsynchronousCloseException::class.java) { write() } }
        thread(isDaemon = true) { inFlight.run() }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val queued = FutureTask { assertThrows(ClosedChannelException::class.java) { write() } }
        val queuedWriter = thread(isDaemon = true) { queued.run() }
        val closer = FutureTask { channel.close() }
        try {
            awaitCondition { queuedWriter.state == Thread.State.BLOCKED }
            thread(isDaemon = true) { closer.run() }
            awaitCondition { !channel.isOpen() }
            assertThrows(ClosedChannelException::class.java) { write() }
        } finally {
            finishIo.countDown()
        }
        val error = inFlight.get(2, TimeUnit.SECONDS)
        assertSame(failure, error.cause)
        assertEquals(!remoteAlreadyClosed, error is ClosedByInterruptException)
        queued.get(2, TimeUnit.SECONDS)
        closer.get(2, TimeUnit.SECONDS)
        channel.close()
        verify(file, times(1)).write(any(ByteChunkProvider::class.java))
        verify(file, times(if (remoteAlreadyClosed) 0 else 1)).close()
    }

    private fun awaitCondition(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!condition() && System.nanoTime() < deadline) Thread.yield()
        assertTrue(condition())
    }

    @Test
    fun alreadyClosedResponseAndConcurrentCloseReleaseBothCallers() {
        verifyConcurrentClose(
            SMBApiException(NtStatus.STATUS_FILE_CLOSED.value, SMB2MessageCommandCode.SMB2_WRITE, "closed", null),
            remoteAlreadyClosed = true
        )
    }

    @Test
    fun interruptedIoAndConcurrentCloseReleaseTheSingleOwner() {
        verifyConcurrentClose(SMBRuntimeException(InterruptedException("local cancellation")), remoteAlreadyClosed = false)
    }

    @Test
    fun borrowedFileRemainsOwnedByTheOuterCopyUntilItUnwinds() {
        val file = mock(File::class.java, RETURNS_DEEP_STUBS)
        val interruption = SMBRuntimeException(InterruptedException("local cancellation"))
        doThrow(interruption).`when`(file).write(any(ByteChunkProvider::class.java))
        val error = assertThrows(ClosedByInterruptException::class.java) {
            file.use {
                val channel = FileByteChannel(it, false, ownsFile = false)
                try {
                    channel.write(ByteBuffer.wrap(byteArrayOf(1)))
                } finally {
                    channel.close()
                    verify(file, never()).close()
                }
            }
        }
        assertSame(interruption, error.cause)
        verify(file, times(1)).close()
    }

    @Test
    fun confirmedRemoteCloseStillReleasesLocalPrefetch() {
        val prefetch = CompletableFuture<ByteBuffer>()
        val channel = object : AbstractFileByteChannel(false) {
            private var reads = 0
            fun remoteClosed() = setClosed()
            override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> =
                if (++reads == 1) CompletableFuture.completedFuture(ByteBuffer.wrap(byteArrayOf(7))) else prefetch
            override fun onWrite(position: Long, source: ByteBuffer) = throw AssertionError()
            override fun onTruncate(size: Long) = throw AssertionError()
            override fun onSize() = 1L
            override fun onClose() = throw AssertionError("peer already closed handle")
        }
        assertEquals(1, channel.read(ByteBuffer.allocate(1)))
        channel.remoteClosed()
        channel.close()
        channel.close()
        assertTrue(prefetch.isCancelled)
    }
}
