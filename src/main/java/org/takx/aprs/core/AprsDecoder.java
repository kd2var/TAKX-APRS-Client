package org.takx.aprs.core;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.takx.aprs.core.PacketDecodeException.require;

/** Decodes APRS position-bearing reports without changing the legacy metadata parser. */
public final class AprsDecoder {
    private static final double METRES_PER_FOOT = 0.3048;
    private static final Pattern COORDINATE = Pattern.compile("([0-9]{2,3})([0-9 ]{2})\\.([0-9 ]{2})([NSEW])");
    private static final Pattern COURSE_SPEED = Pattern.compile("^([0-9]{3}|\\.{3}| {3})/([0-9]{3}|\\.{3}| {3})");
    private static final Pattern ALTITUDE = Pattern.compile("/A=(-[0-9]{5}|[0-9]{6})(?![0-9])");
    private static final Pattern TIMESTAMP = Pattern.compile("[0-9]{6}[zh/]");
    private static final Pattern AMBIGUOUS_DIGITS = Pattern.compile("[0-9]* *");

    private AprsDecoder() {}

    public enum Kind { STATION, OBJECT, ITEM }
    public enum Format { UNCOMPRESSED, COMPRESSED, MIC_E }

    public record Symbol(char table, char code, Character overlay, char wireTable) {}

    /** Signed decimal degrees, with the centre of the cell returned for an ambiguous position. */
    public record Position(double latitude, double longitude, int ambiguity, Symbol symbol,
                           Integer courseDegrees, Double speedKnots, Double altitudeMetres,
                           Double radioRangeMiles) {}

    public record Entity(String name, boolean alive) {}

    public enum MicEMessage {
        EMERGENCY, PRIORITY, SPECIAL, COMMITTED, RETURNING, IN_SERVICE, EN_ROUTE, OFF_DUTY,
        CUSTOM_6, CUSTOM_5, CUSTOM_4, CUSTOM_3, CUSTOM_2, CUSTOM_1, CUSTOM_0
    }

    public enum MicEVariant { CURRENT, OLD_OR_DEVICE_CURRENT, KENWOOD_D700_CURRENT }

    public record MicE(MicEVariant variant, MicEMessage message, Character deviceMarker,
                       String maidenhead, List<Integer> telemetry) {
        public MicE {
            telemetry = List.copyOf(telemetry);
        }
    }

    /** Timestamp retains the transmitted precision and timezone marker. */
    public record Report(Kind kind, Format format, Position position, String timestamp,
                         Entity entity, String comment, MicE micE, String rawInformation) {}

    public static Report decode(Ax25Decoder.UiFrame frame) {
        require(frame != null, "Missing AX.25 frame");
        return decode(frame.destination().callsign(), frame.informationText());
    }

    /** Destination is the AX.25 callsign without its SSID. It is required for Mic-E only. */
    public static Report decode(String destination, String information) {
        require(information != null && !information.isEmpty(), "Missing APRS information");
        return switch (information.charAt(0)) {
            case '!', '=' -> positionReport(information, Kind.STATION, null, null, 1);
            case '@', '/' -> positionReport(information, Kind.STATION, timestamp(information, 1), null, 8);
            case '`', '\'' -> MicEDecoder.decode(destination, information);
            case 0x1c, 0x1d -> throw PacketDecodeException.unsupported("Mic-E Rev 0 beta identifier");
            case ';' -> object(information);
            case ')' -> item(information);
            default -> throw PacketDecodeException.unsupported("Unsupported APRS data type 0x"
                    + Integer.toHexString(information.charAt(0)));
        };
    }

    private static Report object(String information) {
        require(information.length() >= 18, "Truncated APRS object");
        String name = name(information.substring(1, 10)).stripTrailing();
        char state = information.charAt(10);
        require(state == '*' || state == '_', "Invalid APRS object state");
        return positionReport(information, Kind.OBJECT, timestamp(information, 11),
                new Entity(name, state == '*'), 18);
    }

    private static Report item(String information) {
        for (int index = 1; index <= 10 && index < information.length(); index++) {
            char state = information.charAt(index);
            if (state == '!' || state == '_') {
                require(index >= 4, "APRS item name too short");
                return positionReport(information, Kind.ITEM, null,
                        new Entity(name(information.substring(1, index)), state == '!'), index + 1);
            }
        }
        throw new PacketDecodeException(PacketDecodeException.Reason.MALFORMED, "Missing APRS item state");
    }

    private static String name(String value) {
        require(!value.isBlank() && value.chars().allMatch(character -> character >= ' ' && character <= '~'),
                "Invalid APRS entity name");
        return value;
    }

    private static String timestamp(String information, int start) {
        require(information.length() >= start + 7, "Truncated APRS timestamp");
        String timestamp = information.substring(start, start + 7);
        require(TIMESTAMP.matcher(timestamp).matches(), "Invalid APRS timestamp syntax");
        int first = Integer.parseInt(timestamp.substring(0, 2));
        int second = Integer.parseInt(timestamp.substring(2, 4));
        int third = Integer.parseInt(timestamp.substring(4, 6));
        boolean valid = timestamp.charAt(6) == 'h' ? first < 24 && second < 60 && third < 60
                : first >= 1 && first <= 31 && second < 24 && third < 60;
        require(valid, "APRS timestamp out of range");
        return timestamp;
    }

    private static Report positionReport(String information, Kind kind, String timestamp, Entity entity, int start) {
        require(start < information.length(), "Missing APRS position");
        String body = information.substring(start);
        if (digit(body.charAt(0))) {
            return uncompressed(body, information, kind, timestamp, entity);
        }
        return compressed(body, information, kind, timestamp, entity);
    }

    private static Report uncompressed(String body, String raw, Kind kind, String timestamp, Entity entity) {
        require(body.length() >= 19, "Truncated uncompressed APRS position");
        Matcher latitude = COORDINATE.matcher(body.substring(0, 8));
        Matcher longitude = COORDINATE.matcher(body.substring(9, 18));
        require(latitude.matches() && longitude.matches(), "Invalid uncompressed APRS coordinate");
        char northSouth = latitude.group(4).charAt(0);
        char eastWest = longitude.group(4).charAt(0);
        require((northSouth == 'N' || northSouth == 'S') && (eastWest == 'E' || eastWest == 'W'),
                "Invalid APRS coordinate hemisphere");
        String latMinutes = latitude.group(2) + latitude.group(3);
        String lonMinutes = longitude.group(2) + longitude.group(3);
        int ambiguity = ambiguity(latMinutes);
        require(ambiguity(lonMinutes) <= ambiguity, "Longitude is more ambiguous than latitude");
        double lat = coordinate(Integer.parseInt(latitude.group(1)), minutes(latMinutes), ambiguity, 90, northSouth == 'S');
        double lon = coordinate(Integer.parseInt(longitude.group(1)), minutes(lonMinutes), ambiguity, 180, eastWest == 'W');
        Symbol symbol = symbol(body.charAt(8), body.charAt(18), false);
        String comment = body.substring(19);
        Integer course = null;
        Double speed = null;
        Matcher motion = COURSE_SPEED.matcher(comment);
        boolean areaObject = symbol.table() == '\\' && symbol.code() == 'l';
        if (symbol.code() != '_' && !areaObject && motion.find()) {
            if (digit(motion.group(1).charAt(0))) {
                int value = Integer.parseInt(motion.group(1));
                require(value <= 360, "APRS course out of range");
                course = value == 0 ? null : value;
            }
            if (digit(motion.group(2).charAt(0))) {
                speed = Double.valueOf(motion.group(2));
            }
            comment = comment.substring(motion.end());
        }
        return report(kind, Format.UNCOMPRESSED, lat, lon, ambiguity, symbol, course, speed,
                null, null, timestamp, entity, comment, raw);
    }

    private static Report compressed(String body, String raw, Kind kind, String timestamp, Entity entity) {
        require(body.length() >= 13, "Truncated compressed APRS position");
        Symbol symbol = symbol(body.charAt(0), body.charAt(9), true);
        double lat = 90 - base91(body, 1, 5) / 380926.0;
        double lon = -180 + base91(body, 5, 9) / 190463.0;
        require(Math.abs(lat) <= 90 && Math.abs(lon) <= 180, "Compressed APRS coordinate out of range");
        Integer course = null;
        Double speed = null;
        Double altitude = null;
        Double range = null;
        if (body.charAt(10) != ' ') {
            int c = base91(body.charAt(10));
            int s = base91(body.charAt(11));
            int type = base91(body.charAt(12));
            require(type <= 63, "Invalid APRS compression type");
            if ((type & 0x18) == 0x10) {
                altitude = Math.pow(1.002, c * 91 + s) * METRES_PER_FOOT;
            } else if (c == 90) {
                range = 2 * Math.pow(1.08, s);
            } else if (symbol.code() != '_') {
                course = c * 4;
                speed = Math.pow(1.08, s) - 1;
            }
        }
        return report(kind, Format.COMPRESSED, lat, lon, 0, symbol, course, speed, altitude, range,
                timestamp, entity, body.substring(13), raw);
    }

    /** The compressed course/speed slots carry wind for reports with the weather symbol. */
    public record CompressedWind(Integer directionDegrees, Double speedKnots) {}

    public static CompressedWind compressedWeatherWind(Report report) {
        if (report.kind() != Kind.STATION || report.format() != Format.COMPRESSED
                || report.position().symbol().code() != '_') {
            return null;
        }
        String raw = report.rawInformation();
        int extension = (report.timestamp() == null ? 1 : 8) + 10;
        if (raw.charAt(extension) == ' ') {
            return null;
        }
        int c = base91(raw.charAt(extension));
        int s = base91(raw.charAt(extension + 1));
        int type = base91(raw.charAt(extension + 2));
        if (c == 90 || (type & 0x18) == 0x10) {
            return null;
        }
        return new CompressedWind(c * 4, Math.pow(1.08, s) - 1);
    }

    private static Report report(Kind kind, Format format, double lat, double lon, int ambiguity,
                                 Symbol symbol, Integer course, Double speed, Double altitude, Double range,
                                 String timestamp, Entity entity, String comment, String raw) {
        Matcher extension = ALTITUDE.matcher(comment);
        if (extension.find()) {
            altitude = Integer.parseInt(extension.group(1)) * METRES_PER_FOOT;
            comment = extension.replaceFirst("");
        }
        Position position = new Position(lat, lon, ambiguity, symbol, course, speed, altitude, range);
        return new Report(kind, format, position, timestamp, entity, comment.strip(), null, raw);
    }

    static boolean digit(char character) {
        return character >= '0' && character <= '9';
    }

    static int ambiguity(String digits) {
        require(AMBIGUOUS_DIGITS.matcher(digits).matches(), "Non-trailing APRS ambiguity spaces");
        return digits.length() - digits.stripTrailing().length();
    }

    static int minutes(String digits) {
        return Integer.parseInt(digits.replace(' ', '0'));
    }

    static double coordinate(int degrees, int hundredths, int ambiguity, int limit, boolean negative) {
        require(hundredths < 6000, "APRS coordinate minutes out of range");
        int cell = switch (ambiguity) {
            case 0 -> 1;
            case 1 -> 10;
            case 2 -> 100;
            case 3 -> 1000;
            default -> 6000;
        };
        int centre = hundredths / cell * cell + cell / 2;
        require(degrees < limit || (degrees == limit && centre == 0), "APRS coordinate degrees out of range");
        double value = degrees + centre / 6000.0;
        return negative ? -value : value;
    }

    static int base91(String text, int start, int end) {
        int value = 0;
        for (int index = start; index < end; index++) {
            value = value * 91 + base91(text.charAt(index));
        }
        return value;
    }

    private static int base91(char character) {
        require(character >= '!' && character <= '{', "Invalid APRS base-91 character");
        return character - '!';
    }

    static Symbol symbol(char table, char code, boolean compressed) {
        require(code >= '!' && code <= '~', "Invalid APRS symbol code");
        if (table == '/' || table == '\\') {
            return new Symbol(table, code, null, table);
        }
        if (table >= 'A' && table <= 'Z' || !compressed && digit(table)) {
            return new Symbol('\\', code, table, table);
        }
        require(compressed && table >= 'a' && table <= 'j', "Invalid APRS symbol table");
        return new Symbol('\\', code, (char) ('0' + table - 'a'), table);
    }
}
