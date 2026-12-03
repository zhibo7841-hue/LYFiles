package com.hierynomus.smbj.connection;

import com.hierynomus.mssmb2.SMB3EncryptedPacketData;
import com.hierynomus.protocol.transport.PacketHandlers;
import com.hierynomus.protocol.transport.PacketReceiver;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.protocol.transport.TransportLayer;
import com.hierynomus.smb.SMBPacket;
import com.hierynomus.smb.SMBPacketData;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.common.SMBRuntimeException;
import com.hierynomus.smbj.transport.tcp.direct.DirectTcpTransport;
import com.hierynomus.smbj.transport.tcp.direct.DirectTcpTransportFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.function.LongSupplier;

/** Retain SMBJ's direct TCP framing and serializer, with per-connection failure isolation. */
public final class AuthenticatedTransportFactory extends DirectTcpTransportFactory<SMBPacketData<?>, SMBPacket<?, ?>> {
    private final SocketWriteDeadline.Timer timer;
    private final LongSupplier clock;

    public AuthenticatedTransportFactory() {
        this(SocketWriteDeadline.TIMER, System::nanoTime);
    }

    AuthenticatedTransportFactory(SocketWriteDeadline.Timer timer, LongSupplier clock) {
        this.timer = timer;
        this.clock = clock;
    }

    /** An unconfirmed operation belongs to this connection only. Never replay it. */
    public static void retire(Connection connection, Throwable failure) {
        if (connection.transport instanceof GuardedTransport) {
            ((GuardedTransport) connection.transport).retire(failure);
        }
    }

    /** Checked inside SMBJ's send lock, before old queued requests can wait for credits. */
    public static void checkBeforeSend(Connection connection) throws TransportException {
        if (connection.transport instanceof GuardedTransport) {
            Throwable failure = ((GuardedTransport) connection.transport).deadline.failure();
            if (failure != null) throw new TransportException("SMB connection retired", failure);
        }
    }

    @Override
    public TransportLayer<SMBPacket<?, ?>> createTransportLayer(
            PacketHandlers<SMBPacketData<?>, SMBPacket<?, ?>> handlers, SmbConfig config) {
        Connection connection = (Connection) handlers.getReceiver();
        SocketWriteDeadline deadline = new SocketWriteDeadline(config.getSocketFactory(),
                config.getWriteTimeout(), timer, clock);
        PacketReceiver<SMBPacketData<?>> receiver = new PacketReceiver<SMBPacketData<?>>() {
            @Override public void handle(SMBPacketData<?> packet) throws TransportException {
                if (deadline.failure() != null) return;
                try {
                    connection.handle(packet);
                } catch (RuntimeException failure) {
                    if (!(packet instanceof SMB3EncryptedPacketData)) throw failure;
                    TransportException error = new TransportException(failure);
                    retire(connection, error);
                    throw error;
                }
            }

            @Override public void handleError(Throwable failure) {
                retire(connection, failure);
            }
        };
        PacketHandlers<SMBPacketData<?>, SMBPacket<?, ?>> guardedHandlers = new PacketHandlers<>(
                handlers.getSerializer(), receiver, handlers.getPacketFactory());
        return new GuardedTransport(guardedHandlers, config, connection, deadline);
    }

    private static final class GuardedTransport extends DirectTcpTransport<SMBPacketData<?>, SMBPacket<?, ?>> {
        private final Connection connection;
        private final SocketWriteDeadline deadline;
        private final Object sendLock = new Object();

        GuardedTransport(PacketHandlers<SMBPacketData<?>, SMBPacket<?, ?>> handlers, SmbConfig config,
                         Connection connection, SocketWriteDeadline deadline) {
            super(deadline, config.getSoTimeout(), handlers);
            this.connection = connection;
            this.deadline = deadline;
        }

        @Override public void connect(InetSocketAddress address) throws IOException {
            try {
                super.connect(address);
            } catch (IOException | RuntimeException failure) {
                retire(failure);
                throw failure;
            }
        }

        @Override public boolean isConnected() {
            return deadline.failure() == null && super.isConnected();
        }

        @Override public void write(SMBPacket<?, ?> packet) throws TransportException {
            // Cover the whole synchronous frame, including its final flush. One owner at a time;
            // expiration, explicit close and receive errors never take this lock or SMBJ's lock.
            synchronized (sendLock) {
                try {
                    deadline.begin();
                    try {
                        super.write(packet);
                    } finally {
                        deadline.end();
                    }
                    Throwable failure = deadline.failure();
                    if (failure != null) throw new TransportException("Unconfirmed SMB send", failure);
                } catch (TransportException | RuntimeException failure) {
                    // Connection.send registered before entering write. An already retired
                    // transport can therefore have newly registered promises to drain.
                    retire(failure);
                    Throwable first = deadline.failure();
                    if (first != failure && first != failure.getCause()) {
                        TransportException unconfirmed = new TransportException("Unconfirmed SMB send", first);
                        unconfirmed.addSuppressed(failure);
                        throw unconfirmed;
                    }
                    throw failure;
                }
            }
        }

        @Override public void disconnect() {
            retire(new TransportException("SMB transport closed"));
        }

        void retire(Throwable failure) {
            deadline.retire(failure);
            try {
                // Request always uses SMBRuntimeException.Wrapper. Supply its final form so
                // delivery under the table lock never calls the original Throwable.toString().
                Throwable original = deadline.failure();
                connection.outstandingRequests.handleError(original instanceof SMBRuntimeException
                        ? original : new SMBRuntimeException("SMB connection retired", original));
            } catch (RuntimeException cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            // No host/port-only ConnectionClosed event: SMBClient.connect and Client.getSession
            // check isConnected before reuse. A late reader cannot evict a newer connection.
        }
    }
}
