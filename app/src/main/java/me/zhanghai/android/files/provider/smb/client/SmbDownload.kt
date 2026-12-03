package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.mssmb2.messages.SMB2ReadResponse
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.connection.AuthenticatedTransportFactory
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.FileAccessor
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** A file job owns one bounded window. The ordinary NIO reader is never entered. */
internal class SmbDownload private constructor(
    private val depth: Int, private val clock: () -> Long, private val cleanup: ScheduledExecutorService
) {
    private class Request(val offset: Long, val length: Int, val deadline: Long,
                          val response: Future<SMB2ReadResponse>)

    private val pending = ArrayDeque<Request>()
    private val reservedUnits = depth + FIXED_UNITS
    private var connection: Connection? = null

    fun copy(file: File, output: OutputStream, size: Long, blockSize: Int,
             intervalMillis: Long, listener: ((Long) -> Unit)?) {
        require(blockSize in 1..MAX_BLOCK)
        try {
            connection = file.diskShare.treeConnect.session.connection
            val before = file.getFileInformation(FileAllInformation::class.java).toFileInformation()
            if (before.endOfFile != size) throw IOException("SMB source size changed before copy")
            val timeout = file.diskShare.treeConnect.config.readTimeout
            val timeoutNs = TimeUnit.MILLISECONDS.toNanos(if (timeout > 0) timeout else 60_000L)
            fun read(offset: Long, length: Int) = FileAccessor.readAsync(file, offset, length)
            fun request(offset: Long, length: Int): Request {
                checkInterrupted()
                val deadline = clock() + timeoutNs
                return Request(offset, length, deadline, read(offset, length))
            }
            var next = 0L
            var committed = 0L
            var reported = 0L
            var lastReport = clock()
            while (committed < size) {
                while (pending.size < depth && next < size) {
                    val length = minOf(size - next, blockSize.toLong()).toInt()
                    pending.addLast(request(next, length))
                    next += length
                }
                checkInterrupted()
                val head = pending.first
                check(head.offset == committed)
                val response = head.response.get((head.deadline - clock()).coerceAtLeast(1), TimeUnit.NANOSECONDS)
                val status = response.header.statusCode
                if (status == NtStatus.STATUS_END_OF_FILE.value) throw EOFException("SMB source ended during download")
                if (status != NtStatus.STATUS_SUCCESS.value) throw IOException("SMB READ failed with status $status")
                val data = response.data
                val count = data.size
                if (count !in 1..head.length) throw IOException("Invalid SMB READ response length $count")
                checkInterrupted()
                output.write(data, 0, count)
                committed += count
                pending.removeFirst()
                if (count < head.length) pending.addFirst(request(committed, head.length - count))
                val now = clock()
                if (listener != null && now - lastReport >= TimeUnit.MILLISECONDS.toNanos(intervalMillis)) {
                    listener(committed - reported)
                    reported = committed
                    lastReport = now
                }
            }
            checkInterrupted()
            val after = file.getFileInformation(FileAllInformation::class.java).toFileInformation()
            if (after.endOfFile != size || after.lastWriteTime != before.lastWriteTime ||
                after.changeTime != before.changeTime || after.fileId != before.fileId) {
                throw IOException("SMB source changed during download")
            }
            listener?.invoke(committed - reported)
            checkInterrupted()
        } catch (e: InterruptedException) {
            throw InterruptedIOException().apply { initCause(e) }
        } catch (e: TimeoutException) {
            throw IOException("SMB READ timed out", e)
        } catch (e: ExecutionException) {
            throw ioFailure(e)
        } catch (e: SMBRuntimeException) {
            throw ioFailure(e)
        }
    }

    // These READ futures are never cancelled. isDone includes a delivered error in our pinned
    // PromiseBackedFuture. Preserve late replies up to each request's original response deadline.
    private fun releaseAfterResponses(deferred: Boolean = false) {
        val owner = connection
        if (deferred && owner != null && owner.isConnected) {
            val now = clock()
            if (pending.any { now - it.deadline >= 0 && !it.response.isDone }) {
                AuthenticatedTransportFactory.retire(owner, IOException("Abandoned SMB READ timed out"))
            }
        }
        if (pending.isEmpty() || owner?.isConnected == false || pending.all { it.response.isDone }) {
            pending.clear()
            connection = null
            if (deferred) retiringUnits.addAndGet(-reservedUnits)
            memory.release(reservedUnits)
        } else {
            if (!deferred) retiringUnits.addAndGet(reservedUnits)
            cleanup.schedule({ releaseAfterResponses(true) }, 100, TimeUnit.MILLISECONDS)
        }
    }

    companion object {
        private const val MAX_BLOCK = 1024 * 1024
        // Units are MiB. Each request owns one response slot (including returned out-of-order data).
        // Also reserve the channel's 1 MiB NIO buffer and 8 MiB for a reader's frame/decrypt/copy
        // workspace. These are transfer admission estimates, not limits on the whole process RSS.
        private const val FIXED_UNITS = 1 + 8
        private const val MEMORY_UNITS = 32
        private val memory = Semaphore(MEMORY_UNITS, true)
        private val retiringUnits = AtomicInteger()
        private val retirement = ScheduledThreadPoolExecutor(MEMORY_UNITS / (FIXED_UNITS + 1)) { work ->
            Thread(work, "SMB download cleanup").apply { isDaemon = true }
        }.apply {
            setKeepAliveTime(2, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }

        fun withWindow(depth: Int, clock: () -> Long = System::nanoTime,
                       cleanup: ScheduledExecutorService = retirement, copy: (SmbDownload) -> Unit) {
            require(depth in 1..4)
            val window = SmbDownload(depth, clock, cleanup)
            try {
                while (!memory.tryAcquire(window.reservedUnits, 60, TimeUnit.SECONDS)) {
                    if (retiringUnits.get() > 0) throw IOException("Previous SMB reads have not terminated")
                }
            } catch (e: InterruptedException) {
                throw InterruptedIOException().apply { initCause(e) }
            }
            try { copy(window) } finally { window.releaseAfterResponses() }
        }

        private fun ioFailure(e: Exception): IOException =
            if (e.localSmbInterrupt() != null) InterruptedIOException().apply { initCause(e) }
            else IOException("SMB READ failed", e)

        private fun checkInterrupted() {
            if (Thread.interrupted()) throw InterruptedIOException()
        }
    }
}
