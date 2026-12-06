package org.takx.aprs.transport;

/** AX.25 data delivered by an RF connection and its transport envelope for diagnostics. */
public record RfFrame(String protocol, int port, byte[] ax25, byte[] envelope) {
    public RfFrame {
        ax25 = ax25.clone();
        envelope = envelope.clone();
    }

    @Override public byte[] ax25() { return ax25.clone(); }
    @Override public byte[] envelope() { return envelope.clone(); }
}
