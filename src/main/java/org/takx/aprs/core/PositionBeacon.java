package org.takx.aprs.core;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.Ax25Decoder.Address;

/** Generates an APRS station position UI frame without HDLC framing or an FCS. */
public final class PositionBeacon {
    public record Coordinates(double latitude, double longitude) {
        public Coordinates {
            if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180)) {
                throw new IllegalArgumentException("Invalid TAK-X coordinates");
            }
        }
    }

    public record Content(Address source, Address destination, List<Address> path, Symbol symbol, String comment) {
        public Content {
            validateAddress(source);
            if (!source.callsign().matches("(?=.*[A-Z])(?=.*[0-9])[A-Z0-9]{3,6}")) {
                throw new IllegalArgumentException("Enter a valid APRS callsign without its SSID");
            }
            validateAddress(destination);
            path = List.copyOf(path);
            if (path.size() > 8) {
                throw new IllegalArgumentException("Digipeater path allows at most eight addresses");
            }
            path.forEach(PositionBeacon::validateAddress);
            if (symbol == null || (symbol.table() != '/' && symbol.table() != '\\')
                    || symbol.code() < '!' || symbol.code() > '~') {
                throw new IllegalArgumentException("Invalid APRS symbol");
            }
            if (symbol.overlay() != null && (symbol.table() != '\\'
                    || !symbol.overlay().toString().matches("[A-Z0-9]"))) {
                throw new IllegalArgumentException("Overlay must be A–Z or 0–9 on an alternate symbol");
            }
            if (comment == null || comment.length() > 43 || !comment.chars().allMatch(c -> c >= 32 && c <= 126)) {
                throw new IllegalArgumentException("Comment must contain at most 43 printable ASCII characters");
            }
        }
    }

    private final Content content;
    private final String information;
    private final byte[] frame;

    private PositionBeacon(Content content, String information, byte[] frame) {
        this.content = content;
        this.information = information;
        this.frame = frame;
    }

    public Content content() { return content; }
    public String information() { return information; }
    public byte[] frame() { return frame.clone(); }

    public static PositionBeacon encode(Content content, Coordinates coordinates) {
        Objects.requireNonNull(content);
        Objects.requireNonNull(coordinates);
        String information = "!" + positionInformation(content, coordinates);
        return new PositionBeacon(content, information, encodeUi(content, information));
    }

    static String positionInformation(Content content, Coordinates coordinates) {
        Symbol symbol = content.symbol();
        char table = symbol.overlay() == null ? symbol.table() : symbol.overlay();
        return coordinate(coordinates.latitude(), true) + table
                + coordinate(coordinates.longitude(), false) + symbol.code() + content.comment();
    }

    static byte[] encodeUi(Content content, String information) {
        byte[] bytes = information.getBytes(StandardCharsets.US_ASCII);
        var frame = ByteBuffer.allocate(7 * (2 + content.path().size()) + 2 + bytes.length);
        writeAddress(frame, content.destination(), 0x80);
        writeAddress(frame, content.source(), content.path().isEmpty() ? 1 : 0);
        for (int index = 0; index < content.path().size(); index++) {
            writeAddress(frame, content.path().get(index), index == content.path().size() - 1 ? 1 : 0);
        }
        frame.put((byte) 0x03).put((byte) 0xf0).put(bytes);
        return frame.array();
    }

    public static Address parseAddress(String value) {
        if (value == null || !value.strip().matches("(?i)[a-z0-9]{1,6}(?:-[0-9]{1,2})?")) {
            throw new IllegalArgumentException("Invalid AX.25 address: " + value);
        }
        var pieces = value.strip().toUpperCase(Locale.ROOT).split("-");
        var result = new Address(pieces[0], pieces.length == 1 ? 0 : Integer.parseInt(pieces[1]));
        validateAddress(result);
        return result;
    }

    public static List<Address> parsePath(String value) {
        return value.isBlank() ? List.of() : Arrays.stream(value.split(",", -1)).map(PositionBeacon::parseAddress).toList();
    }

    private static void validateAddress(Address address) {
        if (address == null || address.callsign() == null || !address.callsign().matches("[A-Z0-9]{1,6}")
                || address.ssid() < 0 || address.ssid() > 15) {
            throw new IllegalArgumentException("Invalid AX.25 callsign or SSID (must be 0–15)");
        }
    }

    private static String coordinate(double value, boolean latitude) {
        long hundredths = Math.round(Math.abs(value) * 6000);
        long minutes = hundredths % 6000;
        char hemisphere = latitude ? (value < 0 ? 'S' : 'N') : (value < 0 ? 'W' : 'E');
        String pattern = latitude ? "%02d%02d.%02d%c" : "%03d%02d.%02d%c";
        return String.format(Locale.ROOT, pattern, hundredths / 6000, minutes / 100, minutes % 100, hemisphere);
    }

    private static void writeAddress(ByteBuffer frame, Address address, int flags) {
        for (int index = 0; index < 6; index++) {
            int character = index < address.callsign().length() ? address.callsign().charAt(index) : ' ';
            frame.put((byte) (character << 1));
        }
        frame.put((byte) (0x60 | address.ssid() << 1 | flags));
    }
}
