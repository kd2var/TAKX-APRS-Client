package org.takx.aprs.core;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.takx.aprs.core.AprsDecoder.*;
import static org.takx.aprs.core.PacketDecodeException.require;

/** APRS101 chapter 10, including the two printable Mic-E data type identifiers. */
final class MicEDecoder {
    private static final int OFFSET = 28;
    private static final Pattern DESTINATION = Pattern.compile("[0-9A-LP-Z]{3}[0-9LP-Z]{3}");
    private static final Pattern TELEMETRY = Pattern.compile("^(?:`[0-9A-Fa-f]{4}|'[0-9A-Fa-f]{10})");
    private static final Pattern LOCATOR = Pattern.compile("^([A-Ra-r]{2}[0-9]{2}[A-Xa-x]{2})/G(?= |$)");
    private static final Pattern ALTITUDE = Pattern.compile("^[!-{]{3}\\}");
    private static final MicEMessage[] STANDARD = {
        MicEMessage.EMERGENCY, MicEMessage.PRIORITY, MicEMessage.SPECIAL, MicEMessage.COMMITTED,
        MicEMessage.RETURNING, MicEMessage.IN_SERVICE, MicEMessage.EN_ROUTE, MicEMessage.OFF_DUTY
    };
    private static final MicEMessage[] CUSTOM = {
        MicEMessage.EMERGENCY, MicEMessage.CUSTOM_6, MicEMessage.CUSTOM_5, MicEMessage.CUSTOM_4,
        MicEMessage.CUSTOM_3, MicEMessage.CUSTOM_2, MicEMessage.CUSTOM_1, MicEMessage.CUSTOM_0
    };

    private MicEDecoder() {}

    static Report decode(String destination, String information) {
        require(destination != null && DESTINATION.matcher(destination).matches(),
                "Invalid or missing Mic-E AX.25 destination");
        require(information.length() >= 9, "Truncated Mic-E information field");
        String digits = latitudeDigits(destination);
        require(digit(digits.charAt(0)) && digit(digits.charAt(1)), "Mic-E latitude degrees are missing");
        String latMinutes = digits.substring(2);
        int ambiguity = ambiguity(latMinutes);
        double latitude = coordinate(Integer.parseInt(digits.substring(0, 2)), minutes(latMinutes),
                ambiguity, 90, destination.charAt(3) < 'P');

        int lonDegrees = offsetByte(information, 1, 38, 127);
        if (destination.charAt(4) >= 'P') {
            lonDegrees += 100;
        }
        if (lonDegrees >= 190) {
            lonDegrees -= 190;
        } else if (lonDegrees >= 180) {
            lonDegrees -= 80;
        }
        int lonMinutes = offsetByte(information, 2, 38, 97) % 60;
        int lonFraction = offsetByte(information, 3, 28, 127);
        double longitude = coordinate(lonDegrees, lonMinutes * 100 + lonFraction,
                ambiguity, 180, destination.charAt(5) >= 'P');

        int speedTens = offsetByte(information, 4, 28, 127);
        int shared = offsetByte(information, 5, 28, 125);
        int courseTail = offsetByte(information, 6, 28, 127);
        int speed = (10 * speedTens + shared / 10) % 800;
        int course = (100 * (shared % 10) + courseTail) % 400;
        require(course <= 360 && shared % 10 < 8, "Mic-E course out of range");
        Symbol symbol = symbol(information.charAt(8), information.charAt(7), false);
        MicEMessage message = message(destination);
        return tail(information, latitude, longitude, ambiguity, speed, course, symbol, message);
    }

    private static String latitudeDigits(String destination) {
        StringBuilder result = new StringBuilder(6);
        for (int index = 0; index < destination.length(); index++) {
            char character = destination.charAt(index);
            if (character == 'K' || character == 'L' || character == 'Z') {
                result.append(' ');
            } else if (character >= 'P') {
                result.append((char) ('0' + character - 'P'));
            } else if (character >= 'A') {
                result.append((char) ('0' + character - 'A'));
            } else {
                result.append(character);
            }
        }
        return result.toString();
    }

    private static int offsetByte(String data, int index, int min, int max) {
        int value = data.charAt(index);
        require(value >= min && value <= max, "Invalid Mic-E information byte at offset " + index);
        return value - OFFSET;
    }

    private static MicEMessage message(String destination) {
        int standard = 0;
        int custom = 0;
        for (int index = 0; index < 3; index++) {
            char digit = destination.charAt(index);
            int bit = 1 << (2 - index);
            if (digit >= 'P') {
                standard |= bit;
            } else if (digit >= 'A' && digit <= 'K') {
                custom |= bit;
            }
        }
        require(standard == 0 || custom == 0, "Mixed standard and custom Mic-E message bits");
        return custom == 0 ? STANDARD[standard] : CUSTOM[custom];
    }

    private static Report tail(String information, double lat, double lon, int ambiguity,
                               int speed, int course, Symbol symbol, MicEMessage message) {
        String comment = information.substring(9);
        List<Integer> telemetry = new ArrayList<>();
        if (comment.startsWith("\u001d")) {
            throw PacketDecodeException.unsupported("Mic-E Rev 0 beta binary telemetry");
        }
        Matcher telemetryField = TELEMETRY.matcher(comment);
        Character marker = null;
        if (telemetryField.find()) {
            for (int start = 1; start < telemetryField.end(); start += 2) {
                telemetry.add(Integer.parseInt(comment.substring(start, start + 2), 16));
            }
            comment = comment.substring(telemetryField.end());
        } else if (!comment.isEmpty() && " >]`'".indexOf(comment.charAt(0)) >= 0) {
            marker = comment.charAt(0);
            comment = comment.substring(1);
        }

        String maidenhead = null;
        Matcher locator = LOCATOR.matcher(comment);
        if (locator.find()) {
            maidenhead = locator.group(1);
            comment = comment.substring(locator.end()).stripLeading();
        }
        Double altitude = null;
        Matcher altitudeField = ALTITUDE.matcher(comment);
        if (altitudeField.find()) {
            altitude = (double) (base91(comment, 0, 3) - 10000);
            comment = comment.substring(altitudeField.end());
        }
        MicEVariant variant = MicEVariant.CURRENT;
        if (information.charAt(0) == '\'') {
            variant = marker != null && marker == ']' ? MicEVariant.KENWOOD_D700_CURRENT
                    : MicEVariant.OLD_OR_DEVICE_CURRENT;
        }
        Position position = new Position(lat, lon, ambiguity, symbol, course == 0 ? null : course,
                (double) speed, altitude, null);
        return new Report(Kind.STATION, Format.MIC_E, position, null, null, comment.strip(),
                new MicE(variant, message, marker, maidenhead, telemetry), information);
    }
}
