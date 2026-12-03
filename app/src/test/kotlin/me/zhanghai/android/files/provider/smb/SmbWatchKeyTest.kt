package me.zhanghai.android.files.provider.smb

import com.hierynomus.mssmb2.messages.SMB2ChangeNotifyResponse
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.share.Directory
import java8.nio.file.StandardWatchEventKinds
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SmbWatchKeyTest {
    @Test
    fun interruptedJoinPreservesCallerInterruptWhileNotifierFinishesClose() {
        val directory = mock(Directory::class.java)
        doReturn(CompletableFuture<SMB2ChangeNotifyResponse>()).`when`(directory).watchAsync(anySet(), eq(false))
        val closing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        doAnswer {
            closing.countDown()
            finish.await(2, TimeUnit.SECONDS)
            closed.countDown()
            null
        }.`when`(directory).close()
        val service = SmbWatchService { directory }
        val key = service.register(mock(SmbPath::class.java), arrayOf(StandardWatchEventKinds.ENTRY_CREATE))
        val cancel = FutureTask { key.cancel(); Thread.currentThread().isInterrupted }
        val caller = thread(isDaemon = true) { cancel.run() }
        try {
            assertTrue(closing.await(2, TimeUnit.SECONDS))
            caller.interrupt()
            assertTrue(cancel.get(2, TimeUnit.SECONDS))
        } finally {
            finish.countDown()
        }
        assertTrue(closed.await(2, TimeUnit.SECONDS))
        service.close()
        verify(directory).close()
    }

    @Test
    fun closedServiceRejectsRegistrationBeforeOpeningADirectory() {
        val service = SmbWatchService { throw AssertionError("directory opened after shutdown") }
        service.close()
        org.junit.Assert.assertThrows(java8.nio.file.ClosedWatchServiceException::class.java) {
            service.register(org.mockito.Mockito.mock(SmbPath::class.java), emptyArray())
        }
    }

    @Test
    fun cancelAndReregisterCloseEachDirectoryExactlyOnce() {
        val first = mock(Directory::class.java)
        val second = mock(Directory::class.java)
        for (directory in listOf(first, second)) {
            doReturn(CompletableFuture<SMB2ChangeNotifyResponse>())
                .`when`(directory).watchAsync(anySet(), eq(false))
        }
        val directories = listOf(first, second).iterator()
        val service = SmbWatchService { directories.next() }
        val path = mock(SmbPath::class.java)
        val kinds = arrayOf<java8.nio.file.WatchEvent.Kind<*>>(StandardWatchEventKinds.ENTRY_CREATE)
        val previous = service.register(path, kinds)
        val cancellation = FutureTask { previous.cancel() }
        val cancellingThread = thread(isDaemon = true) { cancellation.run() }
        cancellation.get(2, TimeUnit.SECONDS)
        cancellingThread.join(2_000)
        assertFalse(cancellingThread.isAlive)
        assertFalse(previous.isValid())
        verify(first, times(1)).close()

        val current = service.register(path, kinds)
        previous.cancel()
        assertTrue(current.isValid())
        verify(second, never()).close()
        service.close()
        current.cancel()
        assertFalse(current.isValid())
        verify(second, times(1)).close()
    }

    @Test
    fun firstNotificationFailureClosesDirectoryBeforeRegisterReturns() {
        val directory = mock(Directory::class.java)
        doThrow(SMBRuntimeException("notification unavailable"))
            .`when`(directory).watchAsync(anySet(), eq(false))
        val service = SmbWatchService { directory }
        val path = mock(SmbPath::class.java)
        assertThrows(IOException::class.java) {
            service.register(path, arrayOf(StandardWatchEventKinds.ENTRY_CREATE))
        }
        verify(directory, times(1)).close()
        service.close()
        verify(directory, times(1)).close()
    }
}
