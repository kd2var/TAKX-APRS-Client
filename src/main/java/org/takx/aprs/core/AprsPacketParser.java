package org.takx.aprs.core;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AprsPacketParser {
    private static final Pattern UNCOMPRESSED_POSITION = Pattern.compile(
            "^(?:[!=]|[@/][0-9]{6}[zh/])[0-9]{2}[0-9 ]{2}\\.[0-9 ]{2}[NS]"
                    + "([/\\\\A-Z0-9])[0-9]{3}[0-9 ]{2}\\.[0-9 ]{2}[EW]([!-~])");
    private static final Pattern WIND = Pattern.compile("^(\\d{3})/(\\d{3})(?:g(\\d{3}))?");
    private static final Pattern COURSE_SPEED = Pattern.compile("^(\\d{3})/(\\d{3})");
    private static final Pattern POSITIONLESS_WIND = Pattern.compile(
            "^\\d{8}c(\\d{3})s(\\d{3})g(\\d{3})");
    private static final Pattern WEATHER_FIELD = Pattern.compile(
            "[trpPL]\\d{3}|h\\d{2,3}|b\\d{5}");
    private static final Pattern ALTITUDE = Pattern.compile("(?:/A=|(?<!\\S)A=)(-?\\d{3,6})(?!\\d)");

    public enum PacketType {
        POSITION,
        WEATHER,
        OBJECT,
        ITEM,
        MESSAGE,
        STATUS,
        UNKNOWN
    }

    public static class ParsedData {

        public PacketType type = PacketType.UNKNOWN;

        public String comment = "";
        public String symbol;
        public Character overlay;
        public String course;
        public String speed;

        public String windDirection;
        public String windSpeed;
        public String windGust;

        public String temperature;
        public String humidity;
        public String barometer;
        public String altitude;
        public String rain1Hour;
        public String rain24Hour;
        public String rainSinceMidnight;

    }

    /** Parse using the comment carried in the packet. */
    public static ParsedData parse(String packet) {
        return parse(packet, null, null);
    }

    /** A supplied comment, including an empty string, takes precedence over the packet tail. */
    public static ParsedData parse(String packet, String comment, String symbolHint) {
        ParsedData data = new ParsedData();
        data.comment = extractComment(packet, comment);
        data.type = getPacketType(packet);

        String symbol = getAprsSymbol(packet);
        if (symbol == null && symbolHint != null && symbolHint.length() >= 2) {
            symbol = symbolHint;
        }
        if (symbol != null) {
            data.symbol = normalizeAprsSymbol(symbol);
            if (symbol.length() == 2 && isOverlay(symbol.charAt(0))
                    && isSymbolCode(symbol.charAt(1))) {
                data.overlay = symbol.charAt(0);
            }
        }

        boolean position = data.type == PacketType.POSITION;
        boolean suppliedWithoutType = data.type == PacketType.UNKNOWN && comment != null;
        Matcher wind = WIND.matcher(data.comment);
        boolean hasWind = wind.find();
        if ((position && "/_".equals(data.symbol))
                || ((position || suppliedWithoutType) && hasWind && wind.group(3) != null)) {
            data.type = PacketType.WEATHER;
        }

        if (data.type == PacketType.WEATHER) {
            if (!hasWind) {
                wind = POSITIONLESS_WIND.matcher(data.comment);
                hasWind = wind.find();
            }
            if (hasWind) {
                data.windDirection = wind.group(1);
                data.windSpeed = wind.group(2);
                data.windGust = wind.group(3);
                data.comment = data.comment.substring(wind.end()).trim();
            }
            extractWeatherFields(data);
        } else if (position || suppliedWithoutType || data.type == PacketType.OBJECT
                || data.type == PacketType.ITEM) {
            Matcher courseSpeed = COURSE_SPEED.matcher(data.comment);
            if (courseSpeed.find()) {
                data.course = courseSpeed.group(1);
                data.speed = courseSpeed.group(2);
                data.comment = data.comment.substring(courseSpeed.end()).trim();
            }
        }

        if (position || suppliedWithoutType || data.type == PacketType.WEATHER
                || data.type == PacketType.OBJECT || data.type == PacketType.ITEM) {
            Matcher altitude = ALTITUDE.matcher(data.comment);
            if (altitude.find()) {
                data.altitude = altitude.group(1);
                data.comment = altitude.replaceFirst("").trim();
            }
            data.comment = data.comment.replaceFirst("^PHG\\d{4,5}/?(?!\\d)", "");
            data.comment = data.comment.replaceFirst("^RNG\\d{4}/?(?!\\d)", "");
            data.comment = data.comment.replaceFirst("^DFS\\d{4}/?(?!\\d)", "");
        }
        data.comment = data.comment.replaceAll("\\s+", " ").trim();
        return data;
    }

    private static void extractWeatherFields(ParsedData data) {
        Matcher field = WEATHER_FIELD.matcher(data.comment);
        int end = 0;
        while (field.find() && field.start() == end) {
            String value = field.group().substring(1);
            switch (field.group().charAt(0)) {
                case 't' -> data.temperature = value;
                case 'r' -> data.rain1Hour = value;
                case 'p' -> data.rain24Hour = value;
                case 'P' -> data.rainSinceMidnight = value;
                case 'h' -> data.humidity = value;
                case 'b' -> data.barometer = value;
                // Luminosity is removed from the weather prefix, as in the original.
                case 'L' -> { }
            }
            end = field.end();
        }
        data.comment = data.comment.substring(end).trim();
    }

    public static PacketType getPacketType(String packet) {
        String body = packetBody(packet);
        if (body.isEmpty()) {
            return PacketType.UNKNOWN;
        }
        return switch (body.charAt(0)) {
            case '_' -> PacketType.WEATHER;
            case '!', '=', '@', '/' -> PacketType.POSITION;
            case ';' -> PacketType.OBJECT;
            case ')' -> PacketType.ITEM;
            case ':' -> PacketType.MESSAGE;
            case '>' -> PacketType.STATUS;
            default -> PacketType.UNKNOWN;
        };
    }

    public static String getAprsSymbol(String packet) {
        Matcher position = uncompressedPosition(packetBody(packet));
        return position != null ? position.group(1) + position.group(2) : null;
    }

    /** Return the base table and symbol code. ParsedData also retains the overlay ID. */
    public static String normalizeAprsSymbol(String symbol) {
        if (symbol == null || symbol.length() != 2 || !isSymbolCode(symbol.charAt(1))) {
            return "/>";
        }
        char table = symbol.charAt(0);
        if (table == '/' || table == '\\') {
            return symbol;
        }
        return isOverlay(table) ? "\\" + symbol.charAt(1) : "/>";
    }

    public static String extractComment(String packet) {
        return extractComment(packet, null);
    }

    public static String extractComment(String packet, String suppliedComment) {
        if (suppliedComment != null) {
            return suppliedComment;
        }
        String body = packetBody(packet);
        Matcher position = uncompressedPosition(body);
        if (position != null) {
            return body.substring(position.end()).trim();
        }
        return body.startsWith("_") ? body.substring(1).trim() : "";
    }

    /** Extract the source callsign and retain its SSID if present. */
    public static String getSourceCallsign(String packet) {
        int separator = sourceSeparator(packet);
        return separator < 0 ? null : normalizeCallsign(packet.substring(0, separator));
    }

    public static String normalizeCallsign(String callsign) {
        if (callsign == null || callsign.trim().isEmpty()) {
            return null;
        }
        return callsign.trim().toUpperCase(Locale.ROOT);
    }

    private static Matcher uncompressedPosition(String body) {
        Matcher position = UNCOMPRESSED_POSITION.matcher(body);
        return position.find() ? position : null;
    }

    private static String packetBody(String packet) {
        int separator = sourceSeparator(packet);
        return separator < 0 ? "" : packet.substring(packet.indexOf(':') + 1);
    }

    private static int sourceSeparator(String packet) {
        if (packet == null) {
            return -1;
        }
        int sourceEnd = packet.indexOf('>');
        int headerEnd = packet.indexOf(':');
        return sourceEnd > 0 && headerEnd > sourceEnd + 1
                && !packet.substring(0, sourceEnd).isBlank() ? sourceEnd : -1;
    }

    private static boolean isOverlay(char table) {
        return (table >= 'A' && table <= 'Z') || (table >= '0' && table <= '9');
    }

    private static boolean isSymbolCode(char code) {
        return code >= '!' && code <= '~';
    }
}
