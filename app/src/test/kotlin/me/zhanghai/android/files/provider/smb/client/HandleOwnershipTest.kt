package me.zhanghai.android.files.provider.smb.client

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.Closeable
import java.io.IOException

class HandleOwnershipTest {
    @Test
    fun successfulHandoffLeavesOneOwner() {
        var closes = 0
        val handle = Closeable { ++closes }
        val owner = handle.transferTo { it }
        assertSame(handle, owner)
        assertEquals(0, closes)
        owner.close()
        assertEquals(1, closes)
    }

    @Test
    fun failedConsumerInitializationClosesOnceAndPreservesItsError() {
        repeat(32) {
            var closes = 0
            val failed = IOException("consumer setup")
            val closing = IOException("closing")
            val opened = Closeable {
                ++closes
                throw closing
            }
            val result = assertThrows(IOException::class.java) {
                opened.transferTo<Closeable, Unit> { throw failed }
            }
            assertSame(failed, result)
            assertArrayEquals(arrayOf<Throwable>(closing), result.suppressed)
            assertEquals(1, closes)
        }
    }

    @Test
    fun sharedTerminalFailureCannotSuppressItself() {
        val terminal = IOException("connection retired")
        val opened = Closeable { throw terminal }
        val result = assertThrows(IOException::class.java) {
            opened.transferTo<Closeable, Unit> { throw terminal }
        }
        assertSame(terminal, result)
        assertEquals(0, result.suppressed.size)
    }
}
