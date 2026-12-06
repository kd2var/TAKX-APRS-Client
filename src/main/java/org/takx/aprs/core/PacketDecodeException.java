package org.takx.aprs.core;

/** A rejected packet. Callers can retain their original input for diagnostics. */
public final class PacketDecodeException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public enum Reason { MALFORMED, UNSUPPORTED }

    private final Reason reason;

    PacketDecodeException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new PacketDecodeException(Reason.MALFORMED, message);
        }
    }

    static PacketDecodeException unsupported(String message) {
        return new PacketDecodeException(Reason.UNSUPPORTED, message);
    }
}
