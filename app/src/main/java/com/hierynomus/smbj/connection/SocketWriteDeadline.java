package com.hierynomus.smbj.connection;

import com.hierynomus.protocol.transport.TransportException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import javax.net.SocketFactory;

/** Holds the actual socket independently of the upstream transport's write lock. */
final class SocketWriteDeadline extends SocketFactory {
    interface Timer {
        Runnable watch(Runnable tick, long intervalMillis);
    }

    private static final long MAX_MILLIS = 60_000;
    private static final long INTERRUPT_POLL_MILLIS = 250;
    private static final ScheduledThreadPoolExecutor WATCHDOG = new ScheduledThreadPoolExecutor(1, work -> {
        Thread thread = new Thread(work, "SMB socket write deadline");
        thread.setDaemon(true);
        return thread;
    });
    static {
        WATCHDOG.setRemoveOnCancelPolicy(true);
    }
    static final Timer TIMER = (tick, interval) -> {
        ScheduledFuture<?> task = WATCHDOG.scheduleWithFixedDelay(
                tick, interval, interval, TimeUnit.MILLISECONDS);
        return () -> task.cancel(false);
    };

    private final SocketFactory delegate;
    private final long budgetNanos;
    private final long intervalMillis;
    private final Timer timer;
    private final LongSupplier clock;
    private volatile Throwable failure;
    private Socket socket;
    private Write active;

    SocketWriteDeadline(SocketFactory delegate, long timeoutMillis, Timer timer, LongSupplier clock) {
        this.delegate = delegate;
        long budgetMillis = timeoutMillis > 0 ? Math.min(timeoutMillis, MAX_MILLIS) : MAX_MILLIS;
        this.budgetNanos = TimeUnit.MILLISECONDS.toNanos(budgetMillis);
        this.intervalMillis = Math.min(INTERRUPT_POLL_MILLIS, budgetMillis);
        this.timer = timer;
        this.clock = clock;
    }

    Throwable failure() {
        return failure;
    }

    private final class Write {
        final Thread owner = Thread.currentThread();
        final long started = clock.getAsLong();
        Runnable cancel;
    }

    synchronized void begin() throws TransportException {
        if (failure != null) throw new TransportException("SMB connection retired", failure);
        Write write = new Write();
        write.cancel = timer.watch(() -> check(write, true), intervalMillis);
        active = write;
    }

    void end() {
        Write write;
        synchronized (this) {
            write = active;
        }
        check(write, false);
    }

    private void check(Write write, boolean fromTimer) {
        Socket closing;
        Throwable cause;
        synchronized (this) {
            if (write == null || active != write) return;
            if (clock.getAsLong() - write.started >= budgetNanos) {
                cause = new SocketTimeoutException("SMB frame write timed out");
            } else if (fromTimer && write.owner.isInterrupted()) {
                cause = new InterruptedIOException("SMB frame write interrupted");
            } else {
                if (!fromTimer) stopWatching();
                return;
            }
            closing = markRetired(cause);
        }
        // The watchdog's only external action is closing the no-linger socket. The woken
        // reader/writer drains SMBJ requests; no SMBJ monitor or network handshake here.
        closeSocket(closing, cause);
    }

    void retire(Throwable cause) {
        Socket closing;
        synchronized (this) {
            if (failure != null) return;
            closing = markRetired(cause);
        }
        closeSocket(closing, cause);
    }

    private Socket markRetired(Throwable cause) {
        failure = cause;
        stopWatching();
        Socket closing = socket;
        socket = null;
        return closing;
    }

    private void stopWatching() {
        if (active != null) {
            active.cancel.run();
            active = null;
        }
    }

    private static void closeSocket(Socket closing, Throwable cause) {
        if (closing == null) return;
        try {
            closing.close();
        } catch (IOException | RuntimeException cleanup) {
            if (cleanup != cause) cause.addSuppressed(cleanup);
        }
    }

    private Socket capture(Socket opened) throws IOException {
        try {
            // No graceful linger or flushing on the independent abort path.
            opened.setSoLinger(false, 0);
            synchronized (this) {
                if (failure != null) throw new TransportException("SMB connection retired", failure);
                socket = opened;
            }
            return opened;
        } catch (IOException | RuntimeException setupFailure) {
            closeSocket(opened, setupFailure);
            throw setupFailure;
        }
    }

    @Override public Socket createSocket() throws IOException {
        return capture(delegate.createSocket());
    }
    @Override public Socket createSocket(String host, int port) throws IOException {
        return capture(delegate.createSocket(host, port));
    }
    @Override public Socket createSocket(InetAddress host, int port) throws IOException {
        return capture(delegate.createSocket(host, port));
    }
    @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
        return capture(delegate.createSocket(host, port, local, localPort));
    }
    @Override public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
        return capture(delegate.createSocket(host, port, local, localPort));
    }
}
