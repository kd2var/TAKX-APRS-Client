package org.takx.aprs.agwpe;

import java.io.IOException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.takx.aprs.transport.RfFrame;
import org.takx.aprs.transport.RfTransport;

/** Exposes the released AGWPE client through the common RF connection interface. */
public final class AgwpeTransport implements RfTransport {
    public static final String PROTOCOL = "AGWPE";
    private final AgwpeClient client;

    public AgwpeTransport(AgwpeClient.Config config, Consumer<RfFrame> receiver) {
        client = new AgwpeClient(config, frame -> receiver.accept(new RfFrame(PROTOCOL, frame.port(),
                frame.ax25Bytes(), frame.wireBytes())));
    }

    @Override public String protocol() { return PROTOCOL; }
    @Override public Status status() { return Status.valueOf(client.status().name()); }
    @Override public long connectedSession() { return client.connectedSession(); }
    @Override public String lastError() { return client.lastError(); }
    @Override public int transmitPort() { return 0; }
    @Override public void connect() { client.connect(); }
    @Override public Thread readerThread() { return client.readerThread(); }
    @Override public void close() { client.close(); }

    @Override public boolean sendRawFrame(byte[] ax25, BooleanSupplier maySubmit) throws IOException {
        return client.sendRawFrame(ax25, maySubmit);
    }
}
