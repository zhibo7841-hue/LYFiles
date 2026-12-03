package com.hierynomus.smbj.share;

import com.hierynomus.mssmb2.messages.SMB2ReadResponse;
import com.hierynomus.smbj.connection.AuthenticatedTransportFactory;
import com.hierynomus.smbj.connection.Connection;
import me.zhanghai.android.files.provider.smb.client.FileByteChannel;
import org.junit.Test;
import org.mockito.MockedStatic;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ChannelReadOwnershipTest {
    private final File file = mock(File.class, RETURNS_DEEP_STUBS);
    private final Connection owner = file.getDiskShare().getTreeConnect().getSession().getConnection();
    private final SMB2ReadResponse reply = mock(SMB2ReadResponse.class, RETURNS_DEEP_STUBS);

    private FileByteChannel open(CompletableFuture<SMB2ReadResponse> pending) throws Exception {
        when(file.getDiskShare().getTreeConnect().getConfig().getReadTimeout()).thenReturn(60000L);
        when(owner.isConnected()).thenReturn(true);
        when(reply.getData()).thenReturn(new byte[] {12});
        doReturn(CompletableFuture.completedFuture(reply)).doReturn(pending).when(file).readAsync(anyLong(), anyInt());
        FileByteChannel channel = new FileByteChannel(file, false);
        assertEquals(1, channel.read(ByteBuffer.allocate(1)));
        return channel;
    }

    @Test public void seekCollectsLatePrefetchWithoutCancellingOrRetiring() throws Exception {
        CompletableFuture<SMB2ReadResponse> late = new CompletableFuture<SMB2ReadResponse>() {
            @Override public SMB2ReadResponse get(long remaining, TimeUnit unit) {
                assertTrue(remaining > 0 && unit.toSeconds(remaining) <= 60);
                complete(reply);
                return reply;
            }
        };
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class);
             FileByteChannel channel = open(late)) {
            channel.position(30);
            assertTrue(late.isDone());
            assertFalse(late.isCancelled());
            transport.verifyNoInteractions();
        }
    }

    @Test public void exactHandleCloseCanFinishPrefetchBeforeRetiringAnyConnection() throws Exception {
        CompletableFuture<SMB2ReadResponse> pending = new CompletableFuture<>();
        doAnswer(call -> {
            assertFalse(Thread.currentThread().isInterrupted());
            pending.complete(reply);
            return null;
        }).when(file).close();
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            FileByteChannel channel = open(pending);
            Thread.currentThread().interrupt();
            channel.close();
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(pending.isDone());
            transport.verifyNoInteractions();
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void closingAbandonedReadRetiresOnlyItsOwnerWhenItsWaitExpires() throws Exception {
        CompletableFuture<SMB2ReadResponse> unanswered = new CompletableFuture<SMB2ReadResponse>() {
            @Override public SMB2ReadResponse get(long remaining, TimeUnit unit) throws TimeoutException {
                assertTrue(remaining > 0 && unit.toSeconds(remaining) <= 60);
                throw new TimeoutException("original read deadline");
            }
        };
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            FileByteChannel channel = open(unanswered);
            channel.close();
            channel.close();
            transport.verify(() -> AuthenticatedTransportFactory.retire(eq(owner), any()));
            verify(file).close();
            assertFalse(unanswered.isCancelled());
        }
    }
}
