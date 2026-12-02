package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.mssmb2.messages.SMB2ReadResponse
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.share.File
import com.hierynomus.smbj.share.FileAccessor
import me.zhanghai.android.files.util.findCauseByClass
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** A file job owns one bounded window. The ordinary NIO reader is never entered. */
internal class SmbDownload private constructor(private val depth: Int) {
    private class Request(val offset: Long, val length: Int, val deadline: Long,
                          val response: Future<SMB2ReadResponse>) {
        private var previousCause: Throwable? = null

        // In 0.11.5 PromiseBackedFuture.isDone() checks isDelivered(), excluding terminal errors.
        // A fresh probe timeout is transient. A promise returning the same stored cause is terminal.
        fun hasTerminated(): Boolean = try {
            response.get(1, TimeUnit.NANOSECONDS)
            true
        } catch (e: ExecutionException) {
            val waitFailure = e.findCauseByClass<TimeoutException>()
                ?: e.findCauseByClass<InterruptedException>()
            val terminal = waitFailure == null || waitFailure === previousCause
            previousCause = waitFailure
            terminal
        } catch (_: TimeoutException) {
            false
        } catch (_: InterruptedException) {
            false
        }
    }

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
                val deadline = System.nanoTime() + timeoutNs
                return Request(offset, length, deadline, read(offset, length))
            }
            var next = 0L
            var committed = 0L
            var reported = 0L
            var lastReport = System.nanoTime()
            while (committed < size) {
                while (pending.size < depth && next < size) {
                    val length = minOf(size - next, blockSize.toLong()).toInt()
                    pending.addLast(request(next, length))
                    next += length
                }
                checkInterrupted()
                val head = pending.first
                check(head.offset == committed)
                val response = head.response.get((head.deadline - System.nanoTime()).coerceAtLeast(1), TimeUnit.NANOSECONDS)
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
                val now = System.nanoTime()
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

    // SMBJ may still receive late responses after timeout or interruption. Keep their slots charged
    // without cancelling requests or closing a transport shared with other jobs.
    private fun releaseAfterResponses(probe: Boolean = false) {
        // DirectTcpTransport.disconnect() stops the reader and closes the socket. A forced
        // disconnect in SMBJ 0.11.5 can leave its old promises permanently undelivered.
        if (pending.isEmpty() || connection?.isConnected == false ||
            pending.all { it.response.isDone || (probe && it.hasTerminated()) }) {
            pending.clear()
            connection = null
            memory.release(reservedUnits)
            if (probe) retiringUnits.addAndGet(-reservedUnits)
        } else {
            if (!probe) retiringUnits.addAndGet(reservedUnits)
            retirement.schedule({ releaseAfterResponses(true) }, 100, TimeUnit.MILLISECONDS)
        }
    }

    companion object {
        private const val MAX_BLOCK = 1024 * 1024
        // Units are MiB. Each request owns one response slot (including returned out-of-order data).
        // Also reserve the channel's 1 MiB NIO buffer and 8 MiB for a reader's frame/decrypt/copy
        // workspace. These are transfer admission estimates, not limits on the whole process RSS.
        private const val FIXED_UNITS = 1 + 8
        private val memory = Semaphore(32, true)
        private val retiringUnits = AtomicInteger()
        private val retirement = ScheduledThreadPoolExecutor(1) { work ->
            Thread(work, "SMB download cleanup").apply { isDaemon = true }
        }.apply {
            setKeepAliveTime(2, TimeUnit.SECONDS)
            allowCoreThreadTimeOut(true)
        }

        fun withWindow(depth: Int, copy: (SmbDownload) -> Unit) {
            require(depth in 1..4)
            val window = SmbDownload(depth)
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
            if (e.findCauseByClass<InterruptedException>() != null) InterruptedIOException().apply { initCause(e) }
            else IOException("SMB READ failed", e)

        private fun checkInterrupted() {
            if (Thread.interrupted()) throw InterruptedIOException()
        }
    }
}
