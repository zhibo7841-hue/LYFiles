package com.hierynomus.smbj.connection;

import com.hierynomus.mssmb2.messages.SMB2ChangeNotifyResponse;
import com.hierynomus.smbj.share.Directory;
import java8.nio.file.StandardWatchEventKinds;
import java8.nio.file.WatchEvent;
import me.zhanghai.android.files.provider.smb.SmbPath;
import me.zhanghai.android.files.provider.smb.SmbWatchKey;
import me.zhanghai.android.files.provider.smb.SmbWatchService;
import org.junit.Test;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class SmbWatchStopTest {
    private final Request notice = new Request(null, 1, UUID.randomUUID());
    private final Directory directory = mock(Directory.class);
    private final SmbWatchService service = new SmbWatchService(path -> directory);

    private SmbWatchKey register() throws Exception {
        doReturn(notice.<SMB2ChangeNotifyResponse>getFuture(() -> fail("unexpected wire CANCEL")))
                .when(directory).watchAsync(anySet(), eq(false));
        SmbWatchKey key = service.register(mock(SmbPath.class),
                new WatchEvent.Kind<?>[]{StandardWatchEventKinds.ENTRY_CREATE});
        await(() -> notice.getPromise().hasWaiters());
        return key;
    }

    private static void await(BooleanSupplier ready) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!ready.getAsBoolean() && System.nanoTime() < end) Thread.yield();
        assertTrue(ready.getAsBoolean());
    }

    private void stop(boolean closeService) throws Exception {
        SequenceWindow credits = new SequenceWindow();
        credits.creditsGranted(1); // one close, followed by one independent operation
        AtomicReference<Thread> owner = new AtomicReference<>();
        AtomicBoolean cleanClose = new AtomicBoolean();
        doAnswer(inv -> {
            owner.set(Thread.currentThread());
            if (!Thread.currentThread().isInterrupted()) {
                credits.get(1);
                cleanClose.set(true);
            }
            return null;
        }).when(directory).close();
        SmbWatchKey key = register();
        if (closeService) {
            service.close();
        } else {
            key.cancel();
            assertNull(service.poll());
            service.close();
        }
        key.cancel();
        assertFalse(key.isValid());
        assertTrue(cleanClose.get());
        assertNotNull(owner.get());
        assertFalse(owner.get().isAlive());
        assertEquals(1, credits.get(1).length);
        verify(directory, times(1)).close();
    }

    @Test public void keyStopWakesRealPromiseAndClosesWithoutSignallingFailure() throws Exception {
        stop(false);
    }

    @Test public void serviceStopWakesRealPromiseAndClosesDirectoryOnce() throws Exception {
        stop(true);
    }

    @Test public void stopDuringIndependentCleanupDoesNotInterruptItsClose() throws Exception {
        CountDownLatch enteredClose = new CountDownLatch(1), finishClose = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        doAnswer(inv -> {
            enteredClose.countDown();
            finished.set(finishClose.await(2, TimeUnit.SECONDS));
            return null;
        }).when(directory).close();
        SmbWatchKey key = register();
        notice.getPromise().deliverError(new IOException("fixture notification ended"));
        assertTrue(enteredClose.await(2, TimeUnit.SECONDS));
        assertSame(key, service.poll());
        Thread cancelling = new Thread(key::cancel);
        cancelling.setDaemon(true);
        cancelling.start();
        try {
            await(() -> cancelling.getState() == Thread.State.WAITING);
        } finally {
            finishClose.countDown();
        }
        cancelling.join(2_000);
        key.cancel();
        service.close();
        assertFalse(cancelling.isAlive());
        assertTrue(finished.get());
        verify(directory, times(1)).close();
    }
}
