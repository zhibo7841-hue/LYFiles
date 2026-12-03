package me.zhanghai.android.files.provider.smb.client;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.mserref.NtStatus;
import com.hierynomus.mssmb2.*;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.*;
import java.util.EnumSet;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class CopyDestinationTest {
    private final DiskShare share = mock(DiskShare.class);
    private final Authority authority = new Authority("fixture.invalid", 445, "", null);
    private Map<Authority,Session> cache;

    @Before @SuppressWarnings("unchecked") public void bindFixture() throws Exception {
        Session session = mock(Session.class, RETURNS_DEEP_STUBS);
        when(session.getConnection().isConnected()).thenReturn(true);
        when(session.connectShare("fixture")).thenReturn(share);
        java.lang.reflect.Field field = Client.class.getDeclaredField("sessions");
        field.setAccessible(true);
        cache = (Map<Authority,Session>)field.get(null);
        assertNull(cache.put(authority, session));
    }

    @After public void releaseFixture() {
        if (cache != null) cache.remove(authority);
    }

    private Client.Path path(String name) {
        Client.Path path = mock(Client.Path.class);
        when(path.getAuthority()).thenReturn(authority);
        when(path.getSharePath()).thenReturn(new Client.Path.SharePath("fixture", name));
        return path;
    }

    @Test public void copyDeletePinsOriginalSourceNameAndOnlyDeletesAfterSuccess() throws Exception {
        DiskEntry entry = mock(DiskEntry.class);
        when(share.open(eq("original"), eq(EnumSet.of(AccessMask.DELETE)), isNull(),
                eq(EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ)), eq(SMB2CreateDisposition.FILE_OPEN),
                eq(EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT)))).thenReturn(entry);
        Client.Path original = path("original");
        assertThrows(IllegalStateException.class, () -> Client.INSTANCE.copyThenDeleteSource(original,
                () -> { throw new IllegalStateException("copy failed"); }));
        verify(entry, never()).deleteOnClose();
        Client.INSTANCE.copyThenDeleteSource(original, () -> kotlin.Unit.INSTANCE);
        verify(entry).deleteOnClose();
        verify(entry, times(2)).close();
    }

    @Test public void recursiveCleanupOnlyDeletesTheVisitedDirectoryHandle() throws Exception {
        DiskEntry directory = mock(DiskEntry.class, RETURNS_DEEP_STUBS);
        when(share.open(eq("folder"), any(), isNull(), any(), eq(SMB2CreateDisposition.FILE_OPEN),
                eq(EnumSet.of(SMB2CreateOptions.FILE_DIRECTORY_FILE, SMB2CreateOptions.FILE_OPEN_REPARSE_POINT))))
                .thenReturn(directory);
        Client.Path path = path("folder");
        assertThrows(java.io.IOException.class, () -> Client.INSTANCE.removeMovedDirectory(path, 0L));
        verifyNoInteractions(share);
        com.hierynomus.msfscc.fileinformation.FileInternalInformation info =
                mock(com.hierynomus.msfscc.fileinformation.FileInternalInformation.class);
        when(info.getIndexNumber()).thenReturn(27L);
        doReturn(info).when(directory).getFileInformation(com.hierynomus.msfscc.fileinformation.FileInternalInformation.class);
        assertThrows(java.io.IOException.class, () -> Client.INSTANCE.removeMovedDirectory(path, 18L));
        verify(directory, never()).deleteOnClose();
        Client.INSTANCE.removeMovedDirectory(path, 27L);
        verify(directory).deleteOnClose();
        verify(directory, times(2)).close();
    }

    @Test public void renamePreservesTheCallersReplaceFlagOnTheWire() throws Exception {
        DiskEntry entry = mock(DiskEntry.class);
        when(share.open(eq("old"), any(), isNull(), any(), eq(SMB2CreateDisposition.FILE_OPEN), any())).thenReturn(entry);
        Client.Path old = path("old"), target = path("new");
        Client.INSTANCE.rename(old, target, false);
        Client.INSTANCE.rename(old, target, true);
        verify(entry).rename("new", false);
        verify(entry).rename("new", true);
        verify(entry, times(2)).close();
    }

    @Test public void pinnedDiskShareAcceptsTheCopyTargetsEmptyAttributes() throws Exception {
        File file = mock(File.class, RETURNS_DEEP_STUBS);
        when(share.openFile(anyString(), any(), any(), any(), any(), any())).thenCallRealMethod();
        when(share.open(eq("new"), any(), any(), any(), eq(SMB2CreateDisposition.FILE_CREATE), any())).thenReturn(file);
        Client.INSTANCE.openCopyTarget(path("new")).close();
        verify(file).close();
    }

    @Test public void writeOnlyAclRetryStillCreatesExclusively() throws Exception {
        File file = mock(File.class, RETURNS_DEEP_STUBS);
        when(share.openFile(eq("new"), eq(EnumSet.of(AccessMask.GENERIC_WRITE, AccessMask.DELETE)),
                any(), any(), eq(SMB2CreateDisposition.FILE_CREATE), any()))
                .thenThrow(new SMBApiException(NtStatus.STATUS_ACCESS_DENIED.getValue(), SMB2MessageCommandCode.SMB2_CREATE, null));
        when(share.openFile(eq("new"), eq(EnumSet.of(AccessMask.GENERIC_WRITE)),
                any(), any(), eq(SMB2CreateDisposition.FILE_CREATE), any())).thenReturn(file);
        Client.INSTANCE.openCopyTarget(path("new")).close();
        verify(file).close();
        verify(share, times(2)).openFile(eq("new"), any(), any(), any(), eq(SMB2CreateDisposition.FILE_CREATE), any());
    }

    @Test public void unconfirmedCreateNeverRetriesTheDestination() {
        when(share.openFile(eq("new"), any(), any(), any(), any(), any()))
                .thenThrow(new com.hierynomus.smbj.common.SMBRuntimeException("result unknown"));
        assertThrows(ClientException.class, () -> Client.INSTANCE.openCopyTarget(path("new")));
        verify(share).openFile(eq("new"), any(), any(), any(), eq(SMB2CreateDisposition.FILE_CREATE), any());
    }
}
