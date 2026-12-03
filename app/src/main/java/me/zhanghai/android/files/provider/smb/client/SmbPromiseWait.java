package me.zhanghai.android.files.provider.smb.client;

import com.hierynomus.protocol.commons.concurrent.Promise;
import java.lang.ref.WeakReference;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;

/** SMBJ 0.11.5 wraps an interrupted Condition wait in an ExecutionException. */
public final class SmbPromiseWait {
    private SmbPromiseWait() {}

    public static void await(Condition condition) throws InterruptedException {
        try {
            condition.await();
        } catch (InterruptedException failure) {
            throw new LocalInterruption(failure);
        }
    }

    public static boolean await(Condition condition, long time, TimeUnit unit,
                                Promise<?, ?> promise) throws InterruptedException {
        long remaining = unit.toNanos(time);
        try {
            while (!promise.isFulfilled()) {
                if (remaining <= 0) return false;
                remaining = condition.awaitNanos(remaining);
            }
            return true;
        } catch (InterruptedException failure) {
            throw new LocalInterruption(failure);
        }
    }

    static final class LocalInterruption extends InterruptedException {
        private final WeakReference<Thread> waiter;

        private LocalInterruption(InterruptedException cause) {
            Thread thread = Thread.currentThread();
            thread.interrupt();
            waiter = new WeakReference<>(thread);
            initCause(cause);
        }

        boolean appliesHere() {
            Thread thread = Thread.currentThread();
            return waiter.get() == thread && thread.isInterrupted();
        }
    }
}
