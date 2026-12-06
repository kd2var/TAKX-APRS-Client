package org.takx.aprs.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.takx.aprs.core.PacketDecodeException.require;

/** Decodes byte-aligned AX.25 APRS UI frames after HDLC deframing. */
public final class Ax25Decoder {
    private static final int ADDRESS_BYTES = 7;
    private static final int MAX_REPEATERS = 8;
    private static final int MAX_INFORMATION = 256;
    private static final int UI = 0x03;
    private static final int POLL_FINAL = 0x10;
    private static final int NO_LAYER_3 = 0xf0;

    private Ax25Decoder() {}

    public record Address(String callsign, int ssid) {
        @Override
        public String toString() {
            return ssid == 0 ? callsign : callsign + "-" + ssid;
        }
    }

    public record Repeater(Address address, boolean repeated) {}

    public static final class UiFrame {
        private final Address source;
        private final Address destination;
        private final List<Repeater> repeaters;
        private final int control;
        private final int pid;
        private final byte[] information;
        private final byte[] raw;

        private UiFrame(Address source, Address destination, List<Repeater> repeaters,
                        int control, int pid, byte[] information, byte[] raw) {
            this.source = source;
            this.destination = destination;
            this.repeaters = List.copyOf(repeaters);
            this.control = control;
            this.pid = pid;
            this.information = information;
            this.raw = raw;
        }

        public Address source() { return source; }
        public Address destination() { return destination; }
        public List<Repeater> repeaters() { return repeaters; }
        public int control() { return control; }
        public int pid() { return pid; }
        public byte[] information() { return information.clone(); }
        public byte[] raw() { return raw.clone(); }

        /** One Java character per original information octet, including Mic-E control octets. */
        public String informationText() {
            return new String(information, StandardCharsets.ISO_8859_1);
        }
    }

    /** Adapt an Internet monitor line to the existing APRS payload decoders. */
    public static UiFrame fromTnc2(String line) {
        int colon = line.indexOf(':');
        int arrow = line.indexOf('>');
        require(arrow > 0 && colon > arrow + 1, "Invalid TNC2 header");
        String[] path = line.substring(arrow + 1, colon).split(",", -1);
        try {
            Address source = PositionBeacon.parseAddress(line.substring(0, arrow));
            Address destination = PositionBeacon.parseAddress(path[0]);
            List<Repeater> repeaters = new ArrayList<>();
            for (int i = 1; i < path.length && !path[i].matches("qA[A-Za-z]"); i++) {
                boolean used = path[i].endsWith("*");
                String hop = used ? path[i].substring(0, path[i].length() - 1) : path[i];
                repeaters.add(new Repeater(PositionBeacon.parseAddress(hop), used));
            }
            byte[] information = line.substring(colon + 1).getBytes(StandardCharsets.ISO_8859_1);
            return new UiFrame(source, destination, repeaters, UI, NO_LAYER_3, information, new byte[0]);
        } catch (IllegalArgumentException unsupported) {
            throw PacketDecodeException.unsupported("TNC2 address outside the supported AX.25 address format");
        }
    }

    /** Input starts at the destination address and ends at the last information octet. */
    public static UiFrame decode(byte[] bytes) {
        return decode(bytes, false);
    }

    /** As above, with a trailing little-endian HDLC FCS to validate and preserve. */
    public static UiFrame decodeWithFcs(byte[] bytes) {
        return decode(bytes, true);
    }

    private static UiFrame decode(byte[] bytes, boolean hasFcs) {
        int trailer = hasFcs ? 2 : 0;
        int header = 2 * ADDRESS_BYTES + 2;
        require(bytes != null && bytes.length >= header + trailer, "Truncated AX.25 header");
        require(bytes.length <= header + MAX_REPEATERS * ADDRESS_BYTES + MAX_INFORMATION + trailer,
                "AX.25 frame too long");
        byte[] raw = bytes.clone();
        int end = raw.length - trailer;
        if (hasFcs) {
            int supplied = (raw[end] & 0xff) | ((raw[end + 1] & 0xff) << 8);
            require(fcs(raw, end) == supplied, "Invalid AX.25 FCS");
        }

        Address destination = address(raw, 0);
        require((raw[6] & 1) == 0, "Destination terminates AX.25 address chain");
        Address source = address(raw, ADDRESS_BYTES);
        int offset = 2 * ADDRESS_BYTES;
        List<Repeater> repeaters = new ArrayList<>();
        while ((raw[offset - 1] & 1) == 0) {
            require(repeaters.size() < MAX_REPEATERS, "Too many AX.25 repeaters");
            require(end - offset >= ADDRESS_BYTES + 2, "Truncated AX.25 repeater chain");
            Address repeater = address(raw, offset);
            offset += ADDRESS_BYTES;
            repeaters.add(new Repeater(repeater, (raw[offset - 1] & 0x80) != 0));
        }

        int control = raw[offset++] & 0xff;
        if ((control & ~POLL_FINAL) != UI) {
            throw PacketDecodeException.unsupported("AX.25 control is not UI");
        }
        int pid = raw[offset++] & 0xff;
        if (pid != NO_LAYER_3) {
            throw PacketDecodeException.unsupported("AX.25 PID is not APRS (0xF0)");
        }
        require(end - offset <= MAX_INFORMATION, "AX.25 information field too long");
        return new UiFrame(source, destination, repeaters, control, pid,
                Arrays.copyOfRange(raw, offset, end), raw);
    }

    private static Address address(byte[] bytes, int offset) {
        StringBuilder callsign = new StringBuilder(6);
        boolean padding = false;
        for (int index = offset; index < offset + 6; index++) {
            int octet = bytes[index] & 0xff;
            int character = octet >>> 1;
            require((octet & 1) == 0, "Extension bit set inside AX.25 callsign");
            if (character == ' ') {
                padding = true;
            } else {
                require(!padding && (character >= 'A' && character <= 'Z'
                        || character >= '0' && character <= '9'), "Invalid AX.25 callsign");
                callsign.append((char) character);
            }
        }
        require(!callsign.isEmpty(), "Empty AX.25 callsign");
        // Ignore reserved bits and the endpoint C bit. Only repeater addresses use bit 7 as H.
        return new Address(callsign.toString(), (bytes[offset + 6] >>> 1) & 0x0f);
    }

    private static int fcs(byte[] bytes, int end) {
        int crc = 0xffff;
        for (int index = 0; index < end; index++) {
            crc ^= bytes[index] & 0xff;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc >>> 1) ^ ((crc & 1) == 0 ? 0 : 0x8408);
            }
        }
        return crc ^ 0xffff;
    }
}
