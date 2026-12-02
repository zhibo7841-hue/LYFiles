package me.zhanghai.android.files.filejob

import android.os.Handler
import java8.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify

class TransferProgressTest {
    @Test
    fun usesOnlyTheLastIntervalAndReachesZeroOnTheFirstIdleTick() {
        val window = TransferSpeedSampler(0)
        assertEquals(3_000L, window.sample(1_000, 3_000))
        assertEquals(0L, window.sample(2_000, 3_000))
        assertEquals(0L, window.sample(3_000, 3_000))
        assertEquals(0L, window.sample(4_000, 3_000))
        assertEquals(1_500L, window.sample(5_000, 4_500))
    }

    @Test
    fun constantRateUsesActualElapsedTimeAndLongCounters() {
        val start = 10_000L
        val window = TransferSpeedSampler(start)
        val rate = 80_000_000L
        for (elapsed in listOf(1_007L, 2_203L, 3_223L, 6_090L, 62_000L)) {
            assertEquals(rate, window.sample(start + elapsed, elapsed * rate / 1_000))
        }
    }

    @Test
    fun resetsAndUnknownOrStalledEstimates() {
        val sampler = TransferSpeedSampler(100)
        assertEquals(0L, sampler.sample(100, 10))
        assertEquals(20L, sampler.sample(1100, 20))
        assertEquals(0L, sampler.sample(2100, 5))
        assertEquals(7L, sampler.sample(3100, 12))
        assertEquals(null, remainingSeconds(null, 0, 1))
        assertEquals(null, remainingSeconds(100, 10, 0))
        assertEquals(3L, remainingSeconds(101, 80, 10))
        assertEquals(0L, remainingSeconds(100, 101, 10))
        assertEquals(Long.MAX_VALUE, remainingSeconds(Long.MAX_VALUE, 0, 1))
    }

    private val handler = mock(Handler::class.java)
    private val path = mock(Path::class.java)
    private var now = 0L
    private var clears = 0
    private val samples = mutableListOf<Pair<TransferFrame, Long>>()
    private val progress = TransferProgress(
        { frame, speed -> samples += frame to speed }, { ++clears }, handler, { now }
    )
    private fun frame(done: Long, reported: Long = done, total: Long? = null) =
        TransferFrame(path, path, CopyMoveType.COPY, 1, 1, done, total, reported)

    @Test
    fun shortJobCancelsFirstTickAndLateCallbacksCannotReviveIt() {
        progress.update(frame(127))
        now = 75
        progress.close()
        progress.update(frame(250))
        progress.run()
        progress.close()
        verify(handler).postDelayed(progress, 1_000L)
        verify(handler).removeCallbacks(progress)
        assertTrue(samples.isEmpty())
        assertEquals(1, clears)
    }

    @Test
    fun workerUpdatesCoalesceAndRetryDoesNotCountTwiceTowardsCompletion() {
        progress.update(frame(0))
        repeat(60) { progress.update(frame((it + 1L) * 100)) }
        verify(handler).postDelayed(progress, 1_000L)
        now = 1_000
        progress.run()
        assertEquals(frame(6_000) to 6_000L, samples.single())

        val retry = frame(done = 1_000, reported = 7_000, total = 10_000)
        progress.update(retry)
        now = 2_000
        progress.run()
        assertEquals(retry to 1_000L, samples.last())
        progress.close()
        now = 3_000
        progress.run()
        assertEquals(2, samples.size)
        verify(handler, times(3)).postDelayed(progress, 1_000L)
    }
}
