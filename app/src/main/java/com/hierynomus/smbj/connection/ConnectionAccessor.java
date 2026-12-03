package com.hierynomus.smbj.connection;

import com.hierynomus.smbj.common.SMBRuntimeException;
import java.lang.ref.WeakReference;

/** Access to the pinned SMBJ credit allocation boundary. */
public final class ConnectionAccessor {
    private ConnectionAccessor() {}

    public static long[] acquireCredits(SequenceWindow window, int credits) {
        try {
            return window.get(credits);
        } catch (SMBRuntimeException failure) {
            // Both throws in 0.11.5 precede MessageId allocation, request registration and send.
            throw new CreditsNotAcquired(failure);
        }
    }

    public static final class CreditsNotAcquired extends SMBRuntimeException {
        private final WeakReference<Thread> interruptedOwner;

        private CreditsNotAcquired(SMBRuntimeException failure) {
            super(failure.getMessage(), failure);
            // SequenceWindow restores the flag but drops the InterruptedException.
            interruptedOwner = new WeakReference<>(Thread.currentThread().isInterrupted() ? Thread.currentThread() : null);
        }

        public boolean interruptedHere() {
            Thread thread = Thread.currentThread();
            return interruptedOwner.get() == thread && thread.isInterrupted();
        }
    }

    public static int availableCredits(Connection connection) {
        return connection.sequenceWindow.available();
    }
}
