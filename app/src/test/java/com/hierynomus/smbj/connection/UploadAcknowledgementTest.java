package com.hierynomus.smbj.connection;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import org.mockito.MockedStatic;

import com.hierynomus.smbj.io.ByteChunkProvider;
import com.hierynomus.smbj.share.File;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import kotlin.Unit;
import me.zhanghai.android.files.provider.smb.client.SmbUpload;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class UploadAcknowledgementTest {
    private static final byte[] CONTENT = {1, 2, 3, 4, 5, 6, 7, 8};

    private static final class Copy {
        final File file = mock(File.class, RETURNS_DEEP_STUBS);
        final List<Long> offsets = new ArrayList<>();
        final List<Long> progress = new ArrayList<>();
        final ByteArrayOutputStream destination = new ByteArrayOutputStream();

        Copy(CompletableFuture<Integer> finalReply) {
            Connection connection = file.getDiskShare().getTreeConnect().getSession().getConnection();
            connection.sequenceWindow = new SequenceWindow();
            connection.sequenceWindow.creditsGranted(4);
            when(file.getDiskShare().getTreeConnect().getConfig().getWriteTimeout()).thenReturn(60000L);
            doAnswer(call -> {
                ByteChunkProvider chunk = call.getArgument(0);
                offsets.add(chunk.getOffset());
                chunk.prepareWrite(4);
                chunk.writeChunk(destination);
                return offsets.size() == 1
                        ? CompletableFuture.completedFuture(chunk.getLastWriteSize()) : finalReply;
            }).when(file).writeAsync(any(ByteChunkProvider.class));
        }

        void run() {
            new SmbUpload(file, 4, 2).copy(new ByteArrayInputStream(CONTENT), 0, bytes -> {
                progress.add(bytes);
                return Unit.INSTANCE;
            });
        }

        void assertSentOnce() {
            assertEquals(Arrays.asList(0L, 4L), offsets);
            assertArrayEquals(CONTENT, destination.toByteArray());
        }
    }

    @Test public void expiredOutstandingWriteRetiresItsConnectionWithoutReplaying() {
        AtomicLong now = new AtomicLong();
        Copy copy = new Copy(new CompletableFuture<Integer>() {
            @Override public Integer get(long timeout, TimeUnit unit)
                    throws TimeoutException {
                now.set(TimeUnit.SECONDS.toNanos(60));
                throw new TimeoutException();
            }
        });
        Connection connection = copy.file.getDiskShare().getTreeConnect().getSession().getConnection();
        try (MockedStatic<AuthenticatedTransportFactory> transport = mockStatic(AuthenticatedTransportFactory.class)) {
            assertThrows(IOException.class, () -> new SmbUpload(copy.file, 4, 2, now::get)
                    .copy(new ByteArrayInputStream(CONTENT), 0, null));
            transport.verify(() -> AuthenticatedTransportFactory.retire(eq(connection), any(Throwable.class)));
            copy.assertSentOnce();
        }
    }

    @Test public void lostConfirmationDoesNotReplayAnAlreadyWrittenRange() {
        CompletableFuture<Integer> reply = new CompletableFuture<>();
        reply.completeExceptionally(new IOException("No confirmation"));
        Copy copy = new Copy(reply);
        assertThrows(IOException.class, copy::run);
        copy.assertSentOnce();
        assertEquals(Arrays.asList(4L), copy.progress);
    }

    @Test public void incompleteConfirmationIsNotReportedAsSuccessOrRetried() {
        Copy copy = new Copy(CompletableFuture.completedFuture(2));
        assertThrows(IOException.class, copy::run);
        copy.assertSentOnce();
        assertEquals(Arrays.asList(4L), copy.progress);
    }

    @Test public void fullyAcknowledgedCopyCountsEachByteOnce() {
        Copy copy = new Copy(CompletableFuture.completedFuture(4));
        copy.run();
        copy.assertSentOnce();
        assertEquals(8L, copy.progress.stream().mapToLong(Long::longValue).sum());
    }
}
