package com.hierynomus.smbj.connection;

/** Read-only hint for speculative writes. Connection.send performs the actual locked allocation. */
public final class ConnectionAccessor {
    private ConnectionAccessor() {}

    public static int availableCredits(Connection connection) {
        return connection.sequenceWindow.available();
    }
}
