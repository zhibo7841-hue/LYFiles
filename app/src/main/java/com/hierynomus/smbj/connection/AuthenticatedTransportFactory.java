package com.hierynomus.smbj.connection;

import com.hierynomus.mssmb2.SMB3EncryptedPacketData;
import com.hierynomus.protocol.transport.PacketHandlers;
import com.hierynomus.protocol.transport.PacketReceiver;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.protocol.transport.TransportLayer;
import com.hierynomus.smb.SMBPacket;
import com.hierynomus.smb.SMBPacketData;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.transport.tcp.direct.DirectTcpTransport;
import com.hierynomus.smbj.transport.tcp.direct.DirectTcpTransportFactory;
import java.io.IOException;

/** Keep SMBJ's direct TCP transport and end the connection on a fatal encrypted receive error. */
public final class AuthenticatedTransportFactory extends DirectTcpTransportFactory<SMBPacketData<?>, SMBPacket<?, ?>> {
    @Override
    public TransportLayer<SMBPacket<?, ?>> createTransportLayer(
            PacketHandlers<SMBPacketData<?>, SMBPacket<?, ?>> handlers, SmbConfig config) {
        Connection connection = (Connection) handlers.getReceiver();
        PacketReceiver<SMBPacketData<?>> receiver = new PacketReceiver<SMBPacketData<?>>() {
            private boolean failed;

            private void abort(Throwable failure) {
                synchronized (connection) {
                    if (failed) return;
                    failed = true;
                    // Wake negotiation and I/O waiters before closing. The failed reader cannot
                    // receive responses to TREE_DISCONNECT or LOGOFF.
                    try {
                        connection.outstandingRequests.handleError(failure);
                    } finally {
                        try {
                            // SMBJ indexes its close event by host and port. Complete removal
                            // before a different identity can acquire the replacement socket.
                            synchronized (connection.getClient()) {
                                if (connection.isConnected()) connection.close(true);
                            }
                        } catch (IOException | RuntimeException closeError) {
                            failure.addSuppressed(closeError);
                        } finally {
                            connection.outstandingRequests.handleError(failure);
                        }
                    }
                }
            }

            @Override public void handle(SMBPacketData<?> packet) throws TransportException {
                try {
                    connection.handle(packet);
                } catch (RuntimeException failure) {
                    if (!(packet instanceof SMB3EncryptedPacketData)) throw failure;
                    TransportException error = new TransportException(failure);
                    abort(error);
                    throw error;
                }
            }

            @Override public void handleError(Throwable failure) {
                abort(failure);
            }
        };
        PacketHandlers<SMBPacketData<?>, SMBPacket<?, ?>> guardedHandlers = new PacketHandlers<>(
                handlers.getSerializer(), receiver, handlers.getPacketFactory());
        return new DirectTcpTransport<SMBPacketData<?>, SMBPacket<?, ?>>(config.getSocketFactory(),
                config.getSoTimeout(), guardedHandlers) {
            @Override public void write(SMBPacket<?, ?> packet) throws TransportException {
                try {
                    super.write(packet);
                } catch (TransportException failure) {
                    // SMBJ registers the request before write(). A late CLOSE can register
                    // after the reader has already retired this connection and its waiters.
                    if (!isConnected()) connection.outstandingRequests.handleError(failure);
                    throw failure;
                }
            }
        };
    }
}
