package org.takx.aprs.transport;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/** One independent RF connection carrying AX.25 bytes without an HDLC FCS. */
public interface RfTransport extends AutoCloseable {
    enum Status { DISCONNECTED, CONNECTING, CONNECTED, RETRY_WAIT }

    String protocol();
    Status status();
    long connectedSession();
    int transmitPort();

    default String lastError() { return ""; }

    void connect();

    /** Snapshot for bounded termination checks outside transport and session locks. */
    default Thread readerThread() { return null; }

    boolean sendRawFrame(byte[] ax25, BooleanSupplier maySubmit) throws IOException;

    default void sendRawFrame(byte[] ax25) throws IOException {
        sendRawFrame(ax25, () -> true);
    }

    @Override void close();
}
