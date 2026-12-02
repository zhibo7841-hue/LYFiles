package me.zhanghai.android.files.filejob

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.asLiveData
import java8.nio.file.Path
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal data class TransferFrame(
    val source: Path, val target: Path, val type: CopyMoveType,
    val fileCount: Int, val fileIndex: Int, val done: Long, val total: Long?,
    val reportedBytes: Long
)

internal class TransferSpeedSampler(private var previousTime: Long) {
    private var previousBytes = 0L

    fun sample(now: Long, reportedBytes: Long): Long {
        val elapsed = now - previousTime
        if (elapsed <= 0) return 0
        val delta = (reportedBytes - previousBytes).coerceAtLeast(0)
        previousTime = now
        previousBytes = reportedBytes
        return (delta * 1000.0 / elapsed).toLong()
    }
}

internal fun remainingSeconds(total: Long?, done: Long, bytesPerSecond: Long): Long? {
    if (total == null || bytesPerSecond <= 0) return null
    val remaining = (total - done).coerceAtLeast(0)
    return if (remaining == 0L) 0 else 1 + (remaining - 1) / bytesPerSecond
}

internal data class TransferDetails(
    val title: String, val file: String, val source: String, val target: String,
    val amount: String, val progress: Int?, val speed: String, val remaining: String
)

internal fun Path.transferLocation(): String =
    if (this is me.zhanghai.android.files.provider.smb.SmbPath) "//" + authority.host + this else toString()

internal object ActiveTransfers {
    private val entries = MutableStateFlow(emptyMap<Int, TransferDetails>())
    val rows = entries.asLiveData()
    val current get() = entries.value

    fun show(id: Int, details: TransferDetails) {
        entries.update { it + (id to details) }
    }

    fun remove(id: Int) {
        entries.update { it - id }
    }
}

/** Workers only replace the latest counters. Both displays use the same sampled frame. */
internal class TransferProgress(
    private val publish: (TransferFrame, Long) -> Unit,
    private val clear: () -> Unit,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val now: () -> Long = SystemClock::elapsedRealtime
) : Runnable {
    private var latest: TransferFrame? = null
    private var window: TransferSpeedSampler? = null
    private var closed = false

    @Synchronized
    fun update(frame: TransferFrame) {
        if (closed) return
        latest = frame
        if (window == null) {
            window = TransferSpeedSampler(now())
            handler.postDelayed(this, INTERVAL_MILLIS)
        }
    }

    @Synchronized
    override fun run() {
        val frame = latest ?: return
        publish(frame, window!!.sample(now(), frame.reportedBytes))
        handler.postDelayed(this, INTERVAL_MILLIS)
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        latest = null
        window = null
        handler.removeCallbacks(this)
        clear()
    }

    private companion object {
        const val INTERVAL_MILLIS = 1000L
    }
}
