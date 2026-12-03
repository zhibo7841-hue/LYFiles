package me.zhanghai.android.files.provider.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import com.hierynomus.smbj.share.File
import me.zhanghai.android.files.provider.smb.client.ClientException
import me.zhanghai.android.files.provider.smb.client.FileByteChannel
import org.junit.Assert.*
import org.junit.Test
import org.mockito.Mockito.*
import java.io.IOException

class SmbCopyOwnershipTest {
    @Test fun fileJobNeverAutomaticallyRetriesAnUnconfirmedRenameOrClose() {
        val source = mock(SmbPath::class.java)
        val target = mock(SmbPath::class.java)
        fun fallback(error: IOException) = me.zhanghai.android.files.filejob.checkMoveFallback(source, target, error)
        val uncertain = IOException("reply unavailable")
        assertSame(uncertain, assertThrows(IOException::class.java) { fallback(uncertain) })
        fallback(java8.nio.file.AtomicMoveNotSupportedException("a", "b", null))
        fallback(java8.nio.file.FileAlreadyExistsException("b"))
        val close = ClientException(SMBApiException(NtStatus.STATUS_OBJECT_NAME_COLLISION.value,
            SMB2MessageCommandCode.SMB2_CLOSE, null)).toIOException("a", "b")
        assertSame(close, assertThrows(IOException::class.java) { fallback(close) })
    }

    @Test fun renameFallbackRequiresAnExplicitUnsupportedRename() {
        fun response(command: SMB2MessageCommandCode, status: NtStatus) =
            ClientException(SMBApiException(status.value, command, null))
        val rename = SMB2MessageCommandCode.SMB2_SET_INFO
        assertTrue(response(rename, NtStatus.STATUS_NOT_SAME_DEVICE).canFallbackFromRename())
        assertTrue(response(rename, NtStatus.STATUS_NOT_SUPPORTED).canFallbackFromRename())
        assertFalse(response(rename, NtStatus.STATUS_ACCESS_DENIED).canFallbackFromRename())
        assertFalse(response(SMB2MessageCommandCode.SMB2_CLOSE, NtStatus.STATUS_NOT_SUPPORTED).canFallbackFromRename())
        assertFalse(ClientException(IOException("response unavailable")).canFallbackFromRename())
    }

    @Test fun unfinishedUploadMarksOnlyItsOwnedHandleBeforeClose() {
        val file = mock(File::class.java, RETURNS_DEEP_STUBS)
        val channel = FileByteChannel(file, false)
        val failure = IOException("input")
        assertSame(failure, assertThrows(IOException::class.java) { channel.writeNewCopy { throw failure } })
        val order = inOrder(file)
        order.verify(file).deleteOnClose()
        order.verify(file).close()
    }

    @Test fun completedUploadSurvivesUnconfirmedClose() {
        val file = mock(File::class.java, RETURNS_DEEP_STUBS)
        val channel = FileByteChannel(file, false)
        doThrow(SMBRuntimeException("unconfirmed")).`when`(file).close()
        assertThrows(IOException::class.java) { channel.writeNewCopy {} }
        verify(file, never()).deleteOnClose()
        verify(file).close()
    }
}
