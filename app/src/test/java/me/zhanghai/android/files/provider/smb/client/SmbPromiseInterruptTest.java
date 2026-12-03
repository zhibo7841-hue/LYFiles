package me.zhanghai.android.files.provider.smb.client;

import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.Condition;
import org.mockito.Mockito;

import com.hierynomus.protocol.commons.concurrent.Promise;
import com.hierynomus.smbj.common.SMBRuntimeException;
import org.junit.Test;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Drives the instrumented SMBJ Promise; only the waiter that was interrupted owns its cancellation. */
public class SmbPromiseInterruptTest {
    private static final class Result {
        Object value;
        ClientException failure;
        IOException translated;
        boolean interrupted;
    }

    private Result race(boolean replyFirst, boolean timed) throws Exception {
        Promise<Object, SMBRuntimeException> promise = new Promise<>("fixture", SMBRuntimeException.Wrapper);
        Object reply = new Object();
        Future<Object> original = promise.future();
        FutureTask<Result> job = new FutureTask<>(() -> {
            Result result = new Result();
            try {
                result.value = timed ? original.get(2, TimeUnit.SECONDS) : original.get();
                result.interrupted = Thread.currentThread().isInterrupted();
            } catch (ExecutionException error) {
                result.interrupted = Thread.currentThread().isInterrupted();
                result.failure = new ClientException(error);
                result.translated = result.failure.toIOException("entry", null);
                // A later operation on the same worker must not inherit the old cancellation.
                Thread.interrupted();
                assertFalse(result.failure.toIOException("later", null) instanceof InterruptedIOException);
            }
            return result;
        });
        Thread waiter = new Thread(job);
        waiter.setDaemon(true);
        waiter.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!promise.hasWaiters() && System.nanoTime() < deadline) Thread.yield();
        assertTrue(promise.hasWaiters());
        if (replyFirst) {
            promise.lock();
            try {
                promise.deliver(reply);
                waiter.interrupt();
            } finally {
                promise.unlock();
            }
        } else {
            waiter.interrupt();
        }
        Result result = job.get(2, TimeUnit.SECONDS);
        waiter.join(2_000);
        assertFalse(waiter.isAlive());
        if (replyFirst) {
            assertSame(reply, result.value);
            assertNull(result.failure);
        } else {
            promise.deliver(reply);
            assertNull(result.value);
            assertTrue(result.translated instanceof InterruptedIOException);
            assertSame(result.failure, result.translated.getCause());
            assertNotNull(result.translated.getCause().getCause());
        }
        assertTrue(result.interrupted);
        return result;
    }

    @Test public void wakeWithoutResultKeepsOnlyRemainingTime() throws Exception {
        ReentrantLock lock = Mockito.mock(ReentrantLock.class);
        Condition condition = Mockito.mock(Condition.class);
        Mockito.when(lock.newCondition()).thenReturn(condition);
        Promise<Object, SMBRuntimeException> promise = new Promise<>("fixture", SMBRuntimeException.Wrapper, lock);
        Object reply = new Object();
        Mockito.when(condition.awaitNanos(100L)).thenReturn(60L);
        Mockito.when(condition.awaitNanos(60L)).thenAnswer(call -> {
            promise.deliver(reply);
            return 50L;
        });
        assertSame(reply, promise.future().get(100, TimeUnit.NANOSECONDS));
        Mockito.verify(condition).awaitNanos(60L);
    }

    @Test public void deliveredErrorsAreTerminalForExistingFutures() {
        Promise<Object, SMBRuntimeException> promise = new Promise<>("fixture", SMBRuntimeException.Wrapper);
        Future<Object> original = promise.future();
        assertFalse(original.isDone());
        promise.deliverError(new IOException("terminal"));
        assertTrue(original.isDone());
        assertThrows(ExecutionException.class, original::get);
    }

    @Test public void responseSelectedBeforeInterruptRemainsDelivered() throws Exception {
        race(true, true);
    }

    @Test public void interruptedTimedAndUntimedWaitsMapToJobCancellation() throws Exception {
        race(false, true);
        race(false, false);
    }

    @Test public void sharedFailureCannotCancelAnotherJob() throws Exception {
        ClientException failure = race(false, true).failure;
        assertFalse(failure.toIOException("sibling", null) instanceof InterruptedIOException);
        Thread.currentThread().interrupt();
        try {
            assertFalse(failure.toIOException("sibling", null) instanceof InterruptedIOException);
            assertFalse(new ClientException("ordinary error").toIOException("entry", null) instanceof InterruptedIOException);
        } finally {
            Thread.interrupted();
        }
    }
}
