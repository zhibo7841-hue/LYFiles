package com.hierynomus.smbj.share;

import com.hierynomus.smbj.connection.ConnectionAccessor.CreditsNotAcquired;
import com.hierynomus.smbj.connection.ConnectionAccessor;
import com.hierynomus.smbj.connection.SequenceWindow;
import me.zhanghai.android.files.provider.smb.client.ClientException;
import java.io.InterruptedIOException;

import com.hierynomus.mserref.NtStatus;
import com.hierynomus.mssmb2.SMB2Dialect;
import com.hierynomus.mssmb2.SMB2FileId;
import com.hierynomus.mssmb2.SMB2MessageCommandCode;
import com.hierynomus.mssmb2.SMB2Packet;
import com.hierynomus.mssmb2.SMB2PacketHeader;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.mssmb2.messages.SMB2Close;
import com.hierynomus.mssmb2.messages.SMB2CreateRequest;
import com.hierynomus.mssmb2.messages.SMB2CreateResponse;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.common.SMBRuntimeException;
import com.hierynomus.smbj.common.SmbPath;
import com.hierynomus.smbj.connection.AuthenticatedTransportFactory;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.connection.NegotiatedProtocol;
import com.hierynomus.smbj.session.Session;

import org.junit.Test;
import org.mockito.MockedStatic;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** The public PipeShare methods execute the instrumented SMBJ Share methods. No socket is used. */
public class ShareOwnershipTest {
    private final Connection connection = mock(Connection.class);
    private final Session session = mock(Session.class);
    private final SMB2FileId fileId = mock(SMB2FileId.class);
    private final PipeShare share;

    public ShareOwnershipTest() {
        TreeConnect tree = mock(TreeConnect.class);
        SmbConfig config = mock(SmbConfig.class);
        NegotiatedProtocol protocol = mock(NegotiatedProtocol.class);
        when(session.getConnection()).thenReturn(connection);
        when(tree.getSession()).thenReturn(session);
        when(tree.getConfig()).thenReturn(config);
        when(config.getTransactTimeout()).thenReturn(100L);
        when(tree.getNegotiatedProtocol()).thenReturn(protocol);
        when(protocol.getDialect()).thenReturn(SMB2Dialect.SMB_3_1_1);
        share = new PipeShare(new SmbPath("fixture", "share"), tree);
    }

    private SMB2FileId open() {
        return share.openFileId("entry", null, null, null, null, null, null);
    }

    private <T extends SMB2Packet> T response(Class<T> type, SMB2MessageCommandCode command, NtStatus status) {
        T packet = mock(type);
        SMB2PacketHeader header = mock(SMB2PacketHeader.class);
        when(packet.getHeader()).thenReturn(header);
        when(header.getMessage()).thenReturn(command);
        when(header.getStatusCode()).thenReturn(status.getValue());
        return packet;
    }

    @Test public void explicitOpenAndCloseResponsesKeepHealthySession() throws Exception {
        SMB2CreateResponse created = response(SMB2CreateResponse.class, SMB2MessageCommandCode.SMB2_CREATE, NtStatus.STATUS_SUCCESS);
        when(created.getFileId()).thenReturn(fileId);
        SMB2Close closed = response(SMB2Close.class, SMB2MessageCommandCode.SMB2_CLOSE, NtStatus.STATUS_SUCCESS);
        SMB2Close alreadyClosed = response(SMB2Close.class, SMB2MessageCommandCode.SMB2_CLOSE, NtStatus.STATUS_FILE_CLOSED);
        when(session.<SMB2Packet>send(any(SMB2CreateRequest.class))).thenReturn(CompletableFuture.completedFuture(created));
        when(session.<SMB2Packet>send(any(SMB2Close.class))).thenReturn(CompletableFuture.completedFuture(closed))
                .thenReturn(CompletableFuture.completedFuture(alreadyClosed));
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            assertSame(fileId, open());
            share.closeFileId(fileId);
            share.closeFileId(fileId);
            transport.verifyNoInteractions();
        }
    }

    @Test public void creditFailureHasDifferentOwnersForCreateAndClose() throws Exception {
        SequenceWindow window = new SequenceWindow();
        Thread.currentThread().interrupt();
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            CreditsNotAcquired failure =
                    assertThrows(CreditsNotAcquired.class,
                            () -> ConnectionAccessor.acquireCredits(window, 1));
            assertEquals(1, window.available());
            when(session.send(any())).thenThrow(failure);
            assertSame(failure, assertThrows(SMBRuntimeException.class, this::open));
            transport.verifyNoInteractions();
            assertTrue(new ClientException(failure)
                    .toIOException("file", null) instanceof InterruptedIOException);
            assertSame(failure, assertThrows(SMBRuntimeException.class, () -> share.closeFileId(fileId)));
            transport.verify(() -> AuthenticatedTransportFactory.retire(connection, failure));
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void rejectedCreateKeepsOriginalStatusAndHealthySession() throws Exception {
        SMB2CreateResponse rejected = response(SMB2CreateResponse.class, SMB2MessageCommandCode.SMB2_CREATE, NtStatus.STATUS_ACCESS_DENIED);
        when(session.<SMB2Packet>send(any())).thenReturn(CompletableFuture.completedFuture(rejected));
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            assertEquals(NtStatus.STATUS_ACCESS_DENIED, assertThrows(SMBApiException.class, this::open).getStatus());
            transport.verifyNoInteractions();
        }
    }

    @Test public void unansweredCreateRetiresItsOwnConnectionBeforeReturningAndNeverReplays() throws Exception {
        SMB2CreateResponse late = response(SMB2CreateResponse.class, SMB2MessageCommandCode.SMB2_CREATE, NtStatus.STATUS_SUCCESS);
        when(late.getFileId()).thenReturn(fileId);
        CompletableFuture<SMB2Packet> original = new CompletableFuture<SMB2Packet>() {
            @Override public SMB2Packet get(long timeout, TimeUnit unit) throws TimeoutException {
                throw new TimeoutException("local clock deadline");
            }
        };
        when(session.<SMB2Packet>send(any())).thenReturn(original);
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            SMBRuntimeException failure = assertThrows(SMBRuntimeException.class, this::open);
            transport.verify(() -> AuthenticatedTransportFactory.retire(connection, failure));
            assertTrue(original.complete(late));
            verify(session, times(1)).send(any(SMB2CreateRequest.class));
            verify(session, never()).send(any(SMB2Close.class));
        }
    }

    @Test public void interruptedCreatePreservesInterruptAndRetires() throws Exception {
        @SuppressWarnings("unchecked") Future<SMB2Packet> future = mock(Future.class);
        when(future.get(anyLong(), any())).thenThrow(new InterruptedException("local cancel"));
        when(session.<SMB2Packet>send(any())).thenReturn(future);
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            SMBRuntimeException failure = assertThrows(SMBRuntimeException.class, this::open);
            assertTrue(Thread.currentThread().isInterrupted());
            transport.verify(() -> AuthenticatedTransportFactory.retire(connection, failure));
        } finally {
            Thread.interrupted();
        }
    }

    @Test public void sendFailureBeforeFutureRetiresCreateAndCloseWithoutReplay() throws Exception {
        when(session.send(any())).thenThrow(new TransportException("local send failed"));
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            SMBRuntimeException create = assertThrows(SMBRuntimeException.class, this::open);
            SMBRuntimeException close = assertThrows(SMBRuntimeException.class, () -> share.closeFileId(fileId));
            transport.verify(() -> AuthenticatedTransportFactory.retire(connection, create));
            transport.verify(() -> AuthenticatedTransportFactory.retire(connection, close));
            verify(session, times(1)).send(any(SMB2CreateRequest.class));
            verify(session, times(1)).send(any(SMB2Close.class));
        }
    }

    @Test public void closeRejectionAndMissingAcknowledgementPreserveErrorsAndRetire() throws Exception {
        SMB2Close denied = response(SMB2Close.class, SMB2MessageCommandCode.SMB2_CLOSE, NtStatus.STATUS_ACCESS_DENIED);
        @SuppressWarnings("unchecked") Future<SMB2Packet> unanswered = mock(Future.class);
        when(unanswered.get(anyLong(), any())).thenThrow(new TimeoutException("local clock deadline"));
        when(session.<SMB2Packet>send(any())).thenReturn(CompletableFuture.completedFuture(denied)).thenReturn(unanswered);
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            SMBApiException refused = assertThrows(SMBApiException.class, () -> share.closeFileId(fileId));
            assertEquals(NtStatus.STATUS_ACCESS_DENIED, refused.getStatus());
            transport.verify(() -> AuthenticatedTransportFactory.retire(connection, refused));
            SMBRuntimeException timeout = assertThrows(SMBRuntimeException.class, () -> share.closeFileId(fileId));
            transport.verify(() -> AuthenticatedTransportFactory.retire(connection, timeout));
            verify(session, times(2)).send(any(SMB2Close.class));
        }
    }
}
