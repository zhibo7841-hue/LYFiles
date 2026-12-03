package me.zhanghai.android.files.provider.smb.client

import com.hierynomus.smbj.connection.AuthenticatedTransportFactory
import com.hierynomus.smbj.connection.ConnectionAccessor
import com.hierynomus.smbj.io.ArrayByteChunkProvider
import com.hierynomus.smbj.share.File
import me.zhanghai.android.files.util.findCauseByClass
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.ArrayDeque
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** Sequential upload to a newly created SMB file. Each pending slot owns one wire request. */
internal class SmbUpload @JvmOverloads constructor(
    private val file: File, private val blockSize: Int, private val depth: Int,
    private val clock: () -> Long = System::nanoTime
) {
    private val tree = file.diskShare.treeConnect
    private val connection = tree.session.connection
    private val timeoutNanos = TimeUnit.MILLISECONDS.toNanos(tree.config.writeTimeout)
    private val pending = ArrayDeque<Block>()
    private val remainder = ArrayDeque<Block>()
    private val free = ArrayDeque<Block>()

    init {
        require(depth in 1..4 && blockSize > 0 && blockSize.toLong() * depth <= 4L * 1024 * 1024)
    }

    fun copy(input: InputStream, intervalMillis: Long, listener: ((Long) -> Unit)?) {
        var nextOffset = 0L
        var eof = false
        var progress = 0L
        var lastProgress = clock()
        try {
            while (true) {
                checkInterrupted()
                val credits = ConnectionAccessor.availableCredits(connection)
                if ((!eof || remainder.isNotEmpty()) && pending.size < depth &&
                    (pending.isEmpty() || credits > 1)) {
                    val block = remainder.pollFirst() ?: run {
                        val next = free.pollFirst() ?: Block(ByteArray(blockSize))
                        next.length = input.read(next.bytes)
                        next.offset = nextOffset
                        next.consumed = 0
                        next
                    }
                    if (block.length < 0) {
                        eof = true
                        continue
                    }
                    if (block.length == 0) throw IOException("Local upload source made no progress")
                    if (block.consumed == 0) nextOffset += block.length
                    checkInterrupted()
                    submit(block, credits)
                } else if (pending.isNotEmpty()) {
                    val block = pending.first
                    val acknowledged = await(block)
                    if (acknowledged <= 0 || acknowledged != block.sent) {
                        throw IOException("Incomplete SMB WRITE acknowledgement")
                    }
                    pending.removeFirst()
                    block.consumed += acknowledged
                    if (block.consumed < block.length) remainder.addLast(block) else free.addLast(block)
                    progress += acknowledged
                    val now = clock()
                    if (listener != null && now - lastProgress >= TimeUnit.MILLISECONDS.toNanos(intervalMillis)) {
                        listener(progress)
                        progress = 0
                        lastProgress = now
                    }
                } else {
                    break
                }
            }
            listener?.invoke(progress)
            checkInterrupted()
        } catch (failure: Throwable) {
            // A cancellation of this file must not cancel SMB requests on the shared transport.
            // Finish outstanding operations (bounded by their deadlines) before the owner closes it.
            val interrupted = Thread.interrupted()
            for (block in pending) drain(block, failure)
            when {
                failure is InterruptedIOException || failure is Error -> throw failure
                interrupted || failure.localSmbInterrupt() != null ->
                    throw InterruptedIOException().apply { initCause(failure) }
                failure is IOException -> throw failure
                else -> throw IOException("SMB upload failed", failure)
            }
        }
    }

    private fun submit(block: Block, credits: Int) {
        // Leave one credit for metadata whenever the observed window permits it. SMBJ rechecks
        // under its connection lock, including when other jobs consume credits in the meantime.
        val creditBytes = (credits.toLong() - 1).coerceAtLeast(1) * 65536
        val length = minOf((block.length - block.consumed).toLong(), creditBytes).toInt()
        val provider = SingleRequest(block.bytes, block.consumed, length, block.offset + block.consumed)
        block.started = clock()
        block.response = file.writeAsync(provider)
        pending.addLast(block)
        block.sent = provider.lastWriteSize
        if (block.sent !in 1..length) throw IOException("SMBJ did not serialize a valid WRITE length")
    }

    private fun await(block: Block): Int {
        val remaining = timeoutNanos - (clock() - block.started)
        // A zero configured timeout means unlimited in SMBJ.
        return if (timeoutNanos == 0L) block.response.get()
            else block.response.get(remaining.coerceAtLeast(1), TimeUnit.NANOSECONDS)
    }

    private fun drain(block: Block, failure: Throwable) {
        // Bound cancellation cleanup even with an explicitly unlimited normal write timeout.
        val limit = if (timeoutNanos > 0) timeoutNanos else TimeUnit.SECONDS.toNanos(60)
        var previousInterrupt: InterruptedException? = null
        while (true) {
            val remaining = limit - (clock() - block.started)
            try {
                block.response.get(remaining.coerceAtLeast(1), TimeUnit.NANOSECONDS)
                return
            } catch (e: Exception) {
                // A terminal exception stored in an SMBJ promise is returned on every get().
                val interrupt = e.findCauseByClass<InterruptedException>()
                if (interrupt != null && interrupt !== previousInterrupt && remaining > 0) {
                    previousInterrupt = interrupt
                    Thread.interrupted()
                    continue
                }
                // A timed-out wait does not remove SMBJ's registered WRITE. No caller remains
                // to collect it after this drain. Fail the old connection without resending data.
                if (clock() - block.started >= limit && !block.response.isDone) {
                    AuthenticatedTransportFactory.retire(connection, failure)
                }
                if (e !== failure) failure.addSuppressed(e)
                return
            }
        }
    }

    private fun checkInterrupted() {
        if (Thread.interrupted()) throw InterruptedIOException()
    }

    private class Block(val bytes: ByteArray) {
        var offset = 0L
        var length = 0
        var consumed = 0
        var sent = 0
        var started = 0L
        lateinit var response: Future<Int>
    }

    // SMB2Writer normally loops over the provider and can create many wire requests per Future.
    // Submit once. A reduced negotiated or credit-limited length leaves a separately bounded tail.
    private class SingleRequest(bytes: ByteArray, start: Int, length: Int, offset: Long) :
        ArrayByteChunkProvider(bytes, start, length, offset) {
        private var submitted = false
        override fun isAvailable() = !submitted && super.isAvailable()
        override fun prepareWrite(maxBytesToPrepare: Int) { submitted = true }
    }
}
