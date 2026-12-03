package com.hierynomus.smbj.connection;

import com.hierynomus.mssmb2.SMB2Dialect;
import com.hierynomus.mssmb2.SMB2Packet;
import com.hierynomus.mssmb2.messages.SMB2Echo;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.event.SMBEventBus;
import com.hierynomus.smbj.server.ServerList;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.SocketFactory;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** All I/O stays in memory; only the candidate transport is created. */
public class SocketWriteDeadlineTest {
    private static final long JOIN_MS = 2000;

    private static Thread start(Runnable work) {
        Thread thread = new Thread(work);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue("fixture deadline", latch.await(JOIN_MS, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void join(Thread thread) throws InterruptedException {
        thread.join(JOIN_MS);
        assertFalse("original thread is still alive", thread.isAlive());
    }

    // Fixture I/O has no independent timer that could make a missing production close look good.
    private static void untilReleased(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static final class Timer implements SocketWriteDeadline.Timer {
        final Set<Runnable> registrations = ConcurrentHashMap.newKeySet();
        final AtomicLong nanos = new AtomicLong();

        @Override public Runnable watch(Runnable tick, long intervalMillis) {
            assertTrue(intervalMillis > 0 && intervalMillis <= 250);
            assertTrue(registrations.add(tick));
            return () -> registrations.remove(tick);
        }

        Runnable onlyTick() {
            assertEquals(1, registrations.size());
            return registrations.iterator().next();
        }

        void advance(long millis) {
            nanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
        }
    }

    private static final class MemorySocket extends Socket {
        final CountDownLatch closed = new CountDownLatch(1);
        final CountDownLatch writing = new CountDownLatch(1);
        final CountDownLatch returned = new CountDownLatch(1);
        final CountDownLatch reading = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger closeCalls = new AtomicInteger();
        final AtomicInteger writes = new AtomicInteger();
        final Object writeGate = new Object();
        volatile Thread writer, reader, gatekeeper;
        Runnable onWrite = () -> {};
        boolean failClose;

        void holdNextWrite() {
            CountDownLatch held = new CountDownLatch(1);
            gatekeeper = start(() -> {
                synchronized (writeGate) {
                    held.countDown();
                    untilReleased(release);
                }
            });
            await(held);
        }

        @Override public boolean isConnected() { return true; }
        @Override public boolean isClosed() { return closed.getCount() == 0; }
        @Override public void setSoLinger(boolean enabled, int seconds) { assertFalse(enabled); }
        @Override public void setSoTimeout(int timeout) {}

        @Override public InputStream getInputStream() {
            return new InputStream() {
                @Override public int read() {
                    reader = Thread.currentThread();
                    reading.countDown();
                    untilReleased(closed);
                    return -1;
                }
            };
        }

        @Override public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override public void write(int value) { throw new AssertionError("unbuffered frame"); }
                @Override public void write(byte[] bytes, int start, int count) throws IOException {
                    assertTrue(count > 4);
                    // Check upstream direct TCP length prefix before handing the frame to the fixture.
                    assertEquals(count - 4, ((bytes[start + 1] & 255) << 16)
                            | ((bytes[start + 2] & 255) << 8) | (bytes[start + 3] & 255));
                    writes.incrementAndGet();
                    onWrite.run();
                    if (gatekeeper == null) return;
                    writer = Thread.currentThread();
                    writing.countDown();
                    try {
                        // Java monitor entry preserves interrupt status, as a synchronous native
                        // stream may. Only a fixture release or the candidate socket.close opens it.
                        synchronized (writeGate) {
                            if (isClosed()) throw new SocketException("local test socket closed");
                        }
                    } finally {
                        returned.countDown();
                    }
                }
            };
        }

        @Override public void close() throws IOException {
            closeCalls.incrementAndGet();
            closed.countDown();
            release.countDown();
            if (failClose) throw new IOException("secondary test close error");
        }
    }

    private static final class Endpoint implements AutoCloseable {
        final MemorySocket socket = new MemorySocket();
        final Connection connection;
        Endpoint(AuthenticatedTransportFactory transport, long timeout, SMBEventBus bus) throws Exception {
            SocketFactory sockets = mock(SocketFactory.class);
            when(sockets.createSocket("fixture.invalid", 1)).thenReturn(socket);
            SmbConfig config = SmbConfig.builder().withSocketFactory(sockets)
                    .withTransportLayerFactory(transport).withWriteTimeout(timeout, TimeUnit.MILLISECONDS).build();
            connection = new Connection(config, new SMBClient(config, bus), bus, new ServerList());
            connection.transport.connect(InetSocketAddress.createUnresolved("fixture.invalid", 1));
            await(socket.reading);
        }
        Endpoint(Timer timer) throws Exception {
            this(new AuthenticatedTransportFactory(timer, timer.nanos::get), 60_000, mock(SMBEventBus.class));
        }
        Future<SMB2Packet> send() throws TransportException {
            return connection.send(new SMB2Echo(SMB2Dialect.SMB_3_0));
        }
        @Override public void close() throws Exception {
            connection.transport.disconnect();
            join(socket.reader);
            if (socket.gatekeeper != null) join(socket.gatekeeper);
        }
    }

    private static final class Writer {
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread;
        final Request request;
        Writer(Endpoint endpoint, long id) {
            endpoint.socket.holdNextWrite();
            thread = start(() -> {
                try { endpoint.send(); } catch (Throwable error) { failure.set(error); }
            });
            await(endpoint.socket.writing);
            assertSame(thread, endpoint.socket.writer);
            request = endpoint.connection.outstandingRequests.getRequestByMessageId(id);
            assertNotNull(request);
        }

        void assertTerminated(Endpoint endpoint) throws Exception {
            join(thread);
            assertEquals(0, endpoint.socket.returned.getCount());
            assertTrue(String.valueOf(failure.get()), failure.get() instanceof TransportException);
            assertReclaimed(endpoint, request);
            join(endpoint.socket.reader);
            assertFalse(endpoint.connection.isConnected());
            assertEquals(1, endpoint.socket.closeCalls.get());
        }
    }

    private static void assertReclaimed(Endpoint endpoint, Request request) {
        assertFalse(endpoint.connection.outstandingRequests.isOutstanding(request.getMessageId()));
        assertNull(endpoint.connection.outstandingRequests.getRequestByCancelId(request.getCancelId()));
    }

    @Test public void retirementNotifiesEveryRegisteredRequestWithoutFormattingItsCause() throws Exception {
        try (Endpoint endpoint = new Endpoint(new Timer())) {
            endpoint.connection.sequenceWindow.creditsGranted(1);
            Future<SMB2Packet> first = endpoint.send();
            Future<SMB2Packet> second = endpoint.send();
            IOException original = new IOException("fixture") {
                @Override public String toString() { throw new IllegalStateException("formatting failed"); }
            };
            AuthenticatedTransportFactory.retire(endpoint.connection, original);
            for (Future<SMB2Packet> future : java.util.Arrays.asList(first, second)) {
                assertTrue(future.isDone());
                assertSame(original, assertThrows(java.util.concurrent.ExecutionException.class,
                        future::get).getCause().getCause());
            }
            assertFalse(endpoint.connection.outstandingRequests.isOutstanding(0L));
            assertFalse(endpoint.connection.outstandingRequests.isOutstanding(1L));
        }
    }

    @Test public void scheduledDeadlineEndsOriginalWriteAndFailsSiblingWithoutReplay() throws Exception {
        try (Endpoint endpoint = new Endpoint(new AuthenticatedTransportFactory(), 150, mock(SMBEventBus.class))) {
            endpoint.connection.sequenceWindow.creditsGranted(1);
            Future<SMB2Packet> sibling = endpoint.send();
            Request first = endpoint.connection.outstandingRequests.getRequestByMessageId(0L);
            Writer writer = new Writer(endpoint, 1);
            long start = System.nanoTime();
            writer.assertTerminated(endpoint);
            assertTrue(writer.failure.get().getCause() instanceof SocketTimeoutException);
            assertThrows(ExecutionException.class, () -> sibling.get(JOIN_MS, TimeUnit.MILLISECONDS));
            assertReclaimed(endpoint, first);
            assertEquals(2, endpoint.socket.writes.get());
            System.out.println("deadline_writer_and_reader_exit_us=" + (System.nanoTime() - start) / 1000);
        }
    }

    @Test public void interruptWhileInsideStreamEndsOriginalThreadBeforeOrdinaryTimeout() throws Exception {
        try (Endpoint endpoint = new Endpoint(new AuthenticatedTransportFactory(), 60_000, mock(SMBEventBus.class))) {
            Writer writer = new Writer(endpoint, 0);
            long start = System.nanoTime();
            writer.thread.interrupt();
            writer.assertTerminated(endpoint);
            assertTrue(writer.failure.get().getCause() instanceof InterruptedIOException);
            assertFalse(writer.failure.get().getCause() instanceof SocketTimeoutException);
            System.out.println("cancel_original_writer_and_reader_exit_us=" + (System.nanoTime() - start) / 1000);
        }
    }

    @Test public void explicitCloseAndWatchdogRace32TimesWithNoResidualRegistration() throws Exception {
        Timer timer = new Timer();
        long maxMicros = 0;
        for (int round = 0; round < 32; round++) {
            try (Endpoint endpoint = new Endpoint(timer)) {
                Writer writer = new Writer(endpoint, 0);
                Runnable tick = timer.onlyTick();
                timer.advance(60_000);
                CountDownLatch start = new CountDownLatch(1);
                Thread watchdog = start(() -> { await(start); tick.run(); });
                long began = System.nanoTime();
                start.countDown();
                endpoint.connection.transport.disconnect();
                join(watchdog);
                writer.assertTerminated(endpoint);
                maxMicros = Math.max(maxMicros, (System.nanoTime() - began) / 1000);
                assertTrue(timer.registrations.isEmpty());
                tick.run();
                assertEquals(1, endpoint.socket.closeCalls.get());
            }
        }
        System.out.println("close_deadline_races=32 max_writer_reader_exit_us=" + maxMicros
                + " residual_watches=0 residual_message_and_cancel_entries=0");
    }

    @Test public void healthyFramesOutliveAggregateBudgetAndIgnoreOldTimer() throws Exception {
        Timer timer = new Timer();
        try (Endpoint endpoint = new Endpoint(timer)) {
            endpoint.connection.sequenceWindow.creditsGranted(4);
            AtomicReference<Runnable> oldTimer = new AtomicReference<>();
            endpoint.socket.onWrite = () -> {
                Runnable previous = oldTimer.getAndSet(timer.onlyTick());
                timer.advance(55_000);
                if (previous != null) previous.run();
            };
            for (int i = 0; i < 4; i++) {
                endpoint.send();
                Request ack = endpoint.connection.outstandingRequests.receivedResponseFor((long) i);
                assertReclaimed(endpoint, ack);
                assertTrue(timer.registrations.isEmpty());
            }
            timer.advance(120_000);
            oldTimer.get().run();
            assertTrue(endpoint.connection.isConnected());
            assertEquals(4, endpoint.socket.writes.get());
            assertEquals(0, endpoint.socket.closeCalls.get());
        }
    }

    @Test public void outputReturningAfterDeadlineCannotReportSuccess() throws Exception {
        Timer timer = new Timer();
        try (Endpoint endpoint = new Endpoint(timer)) {
            endpoint.socket.onWrite = () -> timer.advance(60_001);
            TransportException result = assertThrows(TransportException.class, endpoint::send);
            assertTrue(result.getCause() instanceof SocketTimeoutException);
            assertFalse(endpoint.connection.isConnected());
            assertEquals(1, endpoint.socket.writes.get());
            assertTrue(timer.registrations.isEmpty());
        }
    }

    @Test public void retiredGenerationCannotDrainReplacementOrLeaveLateRegistration() throws Exception {
        Timer timer = new Timer();
        SMBEventBus bus = mock(SMBEventBus.class);
        AuthenticatedTransportFactory transport = new AuthenticatedTransportFactory(timer, timer.nanos::get);
        try (Endpoint old = new Endpoint(transport, 60_000, bus);
             Endpoint current = new Endpoint(transport, 60_000, bus)) {
            old.send();
            current.send();
            Request oldRequest = old.connection.outstandingRequests.getRequestByMessageId(0L);
            Request liveRequest = current.connection.outstandingRequests.getRequestByMessageId(0L);
            IOException original = new IOException("old connection result uncertain");
            old.socket.failClose = true;
            AuthenticatedTransportFactory.retire(old.connection, original);
            assertEquals(1, original.getSuppressed().length);
            assertReclaimed(old, oldRequest);
            Request late = new Request(null, 23, UUID.randomUUID());
            old.connection.outstandingRequests.registerOutstanding(late);
            assertThrows(TransportException.class,
                    () -> old.connection.transport.write(new SMB2Echo(SMB2Dialect.SMB_3_0)));
            assertReclaimed(old, late);
            assertTrue(current.connection.isConnected());
            assertSame(liveRequest, current.connection.outstandingRequests.getRequestByMessageId(0L));
            assertSame(liveRequest, current.connection.outstandingRequests.getRequestByCancelId(liveRequest.getCancelId()));
            verify(bus, never()).publish(any());
            assertEquals(1, old.socket.writes.get());
        }
    }

    @Test public void interruptedCreditAcquisitionDoesNotAllocateRegisterOrWrite() throws Exception {
        try (Endpoint endpoint = new Endpoint(new Timer())) {
            Thread.currentThread().interrupt();
            try {
                assertThrows(ConnectionAccessor.CreditsNotAcquired.class, endpoint::send);
            } finally {
                Thread.interrupted();
            }
            assertEquals(1, endpoint.connection.sequenceWindow.available());
            assertFalse(endpoint.connection.outstandingRequests.isOutstanding(0L));
            assertEquals(0, endpoint.socket.writes.get());
            assertTrue(endpoint.connection.isConnected());
            endpoint.send();
            assertTrue(endpoint.connection.outstandingRequests.isOutstanding(0L));
        }
    }

    @Test public void retiredSendersWithNoCreditsLeaveSendLockAndNeverRegister() throws Exception {
        Timer timer = new Timer();
        try (Endpoint endpoint = new Endpoint(timer)) {
            endpoint.send();
            assertEquals(0, endpoint.connection.sequenceWindow.available());
            AuthenticatedTransportFactory.retire(endpoint.connection, new IOException("retired"));
            long start = System.nanoTime();
            for (int i = 0; i < 3; i++) {
                AtomicReference<Throwable> error = new AtomicReference<>();
                Thread sender = start(() -> {
                    try { endpoint.send(); } catch (Throwable failure) { error.set(failure); }
                });
                join(sender);
                assertTrue(error.get() instanceof TransportException);
            }
            assertTrue(System.nanoTime() - start < TimeUnit.MILLISECONDS.toNanos(JOIN_MS));
            assertFalse(endpoint.connection.outstandingRequests.isOutstanding(1L));
            assertEquals(1, endpoint.socket.writes.get());
        }
    }
}
