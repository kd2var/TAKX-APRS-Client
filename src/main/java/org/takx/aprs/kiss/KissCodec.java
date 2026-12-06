package org.takx.aprs.kiss;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/** KISS envelope codec for byte streams. AX.25 validation is handled by the APRS receiver. */
public final class KissCodec {
    private static final int FEND = 0xc0;
    private static final int FESC = 0xdb;
    private static final int TFEND = 0xdc;
    private static final int TFESC = 0xdd;
    private static final int MAX_BODY = 4096;
    public static final int DATA = 0;

    private KissCodec() {}

    public record Frame(int port, int command, byte[] data) {
        public Frame {
            if (port < 0 || port > 15 || command < 0 || command > 15 || data.length >= MAX_BODY) {
                throw new IllegalArgumentException("Invalid KISS frame");
            }
            data = data.clone();
        }

        @Override public byte[] data() { return data.clone(); }

        public byte[] encode() {
            var wire = new ByteArrayOutputStream(data.length + 3);
            wire.write(FEND);
            escaped(wire, (port << 4) | command);
            for (byte value : data) {
                escaped(wire, value & 0xff);
            }
            wire.write(FEND);
            return wire.toByteArray();
        }
    }

    private static void escaped(ByteArrayOutputStream wire, int value) {
        if (value == FEND || value == FESC) {
            wire.write(FESC);
            wire.write(value == FEND ? TFEND : TFESC);
        } else {
            wire.write(value);
        }
    }

    /** One decoder per stream. A delimiter also starts the next frame. */
    public static final class Reader {
        private final InputStream input;
        private final byte[] body = new byte[MAX_BODY];
        private boolean synchronizedToStream;

        public Reader(InputStream input) { this.input = input; }

        /** Discard malformed or oversized envelopes through the next delimiter. */
        public Frame read() throws IOException {
            int size = 0;
            boolean escape = false;
            boolean discard = false;
            int value;
            while ((value = input.read()) >= 0) {
                if (value == FEND) {
                    if (synchronizedToStream && !discard && !escape && size > 0) {
                        return new Frame((body[0] & 0xff) >>> 4, body[0] & 0x0f, Arrays.copyOfRange(body, 1, size));
                    }
                    synchronizedToStream = true;
                    size = 0;
                    escape = false;
                    discard = false;
                } else if (synchronizedToStream && !discard) {
                    if (escape) {
                        if (value != TFEND && value != TFESC) {
                            discard = true;
                            continue;
                        }
                        value = value == TFEND ? FEND : FESC;
                        escape = false;
                    } else if (value == FESC) {
                        escape = true;
                        continue;
                    }
                    if (size == body.length) {
                        discard = true;
                    } else {
                        body[size++] = (byte) value;
                    }
                }
            }
            return null;
        }
    }
}
