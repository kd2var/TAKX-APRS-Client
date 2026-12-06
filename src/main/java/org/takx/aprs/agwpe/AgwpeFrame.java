package org.takx.aprs.agwpe;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/** AGWPE TCP envelope. Reserved bytes are ignored on read and zeroed on write. */
public record AgwpeFrame(int port, int kind, int pid, String from, String to, int user, byte[] data, byte[] receivedHeader) {
    public static final int HEADER_LENGTH = 36;
    public static final int MAX_DATA_LENGTH = 4096;
    public static final int RAW_SUBSCRIBE = 'k';
    public static final int RAW_RECEIVED = 'K';

    public AgwpeFrame(int port, int kind, int pid, String from, String to, int user, byte[] data) {
        this(port, kind, pid, from, to, user, data, null);
    }

    public AgwpeFrame {
        for (int field : new int[]{port, kind, pid}) {
            if (field < 0 || field > 255) {
                throw new IllegalArgumentException("AGWPE header octet out of range");
            }
        }
        validateCall(from);
        validateCall(to);
        if (data.length > MAX_DATA_LENGTH) {
            throw new IllegalArgumentException("AGWPE payload exceeds limit");
        }
        if (receivedHeader != null && receivedHeader.length != HEADER_LENGTH) {
            throw new IllegalArgumentException("Invalid received AGWPE header length");
        }
        data = data.clone();
        receivedHeader = receivedHeader == null ? null : receivedHeader.clone();
    }

    @Override
    public byte[] data() {
        return data.clone();
    }

    @Override
    public byte[] receivedHeader() {
        return receivedHeader == null ? null : receivedHeader.clone();
    }

    /** Original TCP bytes when read from AGWPE, including reserved header octets. */
    public byte[] wireBytes() {
        if (receivedHeader == null) {
            return encode();
        }
        byte[] wire = Arrays.copyOf(receivedHeader, HEADER_LENGTH + data.length);
        System.arraycopy(data, 0, wire, HEADER_LENGTH, data.length);
        return wire;
    }

    public static AgwpeFrame rawSubscription() {
        return new AgwpeFrame(0, RAW_SUBSCRIBE, 0, "", "", 0, new byte[0]);
    }

    static AgwpeFrame transmitBeacon(org.takx.aprs.core.PositionBeacon beacon) {
        return transmitRaw(beacon.frame());
    }

    static AgwpeFrame transmitRaw(byte[] ax25) {
        byte[] payload = new byte[ax25.length + 1];
        // Direwolf radio port 0. The first payload octet is the TNC prefix.
        System.arraycopy(ax25, 0, payload, 1, ax25.length);
        return new AgwpeFrame(0, 'K', 0, "", "", 0, payload);
    }

    public byte[] encode() {
        ByteBuffer buffer = ByteBuffer.allocate(HEADER_LENGTH + data.length).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(0, (byte) port).put(4, (byte) kind).put(6, (byte) pid);
        buffer.position(8).put(from.getBytes(StandardCharsets.US_ASCII));
        buffer.position(18).put(to.getBytes(StandardCharsets.US_ASCII));
        buffer.position(28).putInt(data.length).putInt(user).put(data);
        return buffer.array();
    }

    /** Returns null for EOF between frames and throws for a truncated or invalid envelope. */
    public static AgwpeFrame read(InputStream input) throws IOException {
        byte[] header = input.readNBytes(HEADER_LENGTH);
        if (header.length == 0) {
            return null;
        }
        if (header.length != HEADER_LENGTH) {
            throw new EOFException("Truncated AGWPE header");
        }
        ByteBuffer buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        long length = Integer.toUnsignedLong(buffer.getInt(28));
        if (length > MAX_DATA_LENGTH) {
            throw new IOException("Invalid AGWPE payload length: " + length);
        }
        byte[] payload = input.readNBytes((int) length);
        if (payload.length != length) {
            throw new EOFException("Truncated AGWPE payload");
        }
        try {
            return new AgwpeFrame(header[0] & 255, header[4] & 255, header[6] & 255,
                    call(header, 8), call(header, 18), buffer.getInt(32), payload, header);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid AGWPE header", exception);
        }
    }

    /** Strip the AGWPE TNC prefix, preserving every AX.25 octet. */
    public byte[] ax25Bytes() {
        if (kind != RAW_RECEIVED) {
            throw new IllegalStateException("AGWPE frame is not a raw receive frame");
        }
        return data.length == 0 ? new byte[0] : Arrays.copyOfRange(data, 1, data.length);
    }

    private static String call(byte[] header, int offset) {
        int end = offset;
        while (end < offset + 10 && header[end] != 0) {
            end++;
        }
        return new String(header, offset, end - offset, StandardCharsets.US_ASCII).stripTrailing();
    }

    private static void validateCall(String value) {
        Objects.requireNonNull(value, "AGWPE callsign field");
        if (value.length() > 10 || !value.chars().allMatch(c -> c >= 32 && c <= 126)) {
            throw new IllegalArgumentException("Invalid AGWPE callsign field");
        }
    }
}
