package org.takx.aprs.receive;

import java.util.EnumMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.receive.PacketEvent.WeatherField;

/** APRS101 chapter 12 weather fields. Read only the contiguous weather prefix. */
final class AprsWeather {
    private static final String WIND_VALUE = "(?:[0-9]{3}|\\.{3}| {3})";
    private static final Pattern WIND = Pattern.compile("^(" + WIND_VALUE + ")/(" + WIND_VALUE + ")");
    private static final Pattern LEGACY_WIND = Pattern.compile("^[0-9]{3}/[0-9]{3}g[0-9]{3}");
    private static final Pattern POSITIONLESS_HEADER = Pattern.compile(
            "^((?:0[1-9]|1[0-2])(?:0[1-9]|[12][0-9]|3[01])(?:[01][0-9]|2[0-3])[0-5][0-9])");
    private static final Pattern FIELD = Pattern.compile(
            "([csgtrpPLl#])([0-9]{3}|\\.{3}| {3}|-[0-9]{2})(?![0-9])"
                    + "|(h)([0-9]{2,3}|\\.{2}| {2})(?![0-9])"
                    + "|(b)([0-9]{5}|\\.{5}| {5})(?![0-9])");

    record Data(String comment, String timestamp, Map<WeatherField, String> fields) {}

    private AprsWeather() {}

    static Data decode(String information, AprsDecoder.Report report) {
        var fields = new EnumMap<WeatherField, String>(WeatherField.class);
        String comment;
        String timestamp;
        if (report == null) {
            comment = information.substring(1);
            var time = POSITIONLESS_HEADER.matcher(comment);
            if (!time.find()) {
                return null;
            }
            timestamp = time.group(1);
            comment = comment.substring(time.end());
        } else {
            if (report.kind() != AprsDecoder.Kind.STATION || report.format() == AprsDecoder.Format.MIC_E) {
                return null;
            }
            int offset = report.timestamp() == null ? 1 : 8;
            timestamp = report.timestamp();
            boolean weatherSymbol = report.position().symbol().code() == '_';
            if (report.format() == AprsDecoder.Format.COMPRESSED) {
                if (!weatherSymbol) {
                    return null;
                }
                var wind = AprsDecoder.compressedWeatherWind(report);
                if (wind != null) {
                    if (wind.directionDegrees() != 0) {
                        fields.put(WeatherField.WIND_DIRECTION, wind.directionDegrees().toString());
                    }
                    fields.put(WeatherField.WIND_SPEED, wind.speedKnots().toString());
                    fields.put(WeatherField.WIND_SPEED_UNIT, "kn");
                }
                comment = information.substring(offset + 13);
            } else {
                comment = information.substring(offset + 19);
                if (!weatherSymbol && !LEGACY_WIND.matcher(comment).find()) {
                    return null;
                }
                var wind = WIND.matcher(comment);
                if (wind.find()) {
                    put(fields, WeatherField.WIND_DIRECTION, wind.group(1));
                    if (put(fields, WeatherField.WIND_SPEED, wind.group(2))) {
                        fields.put(WeatherField.WIND_SPEED_UNIT, "kn");
                    }
                    comment = comment.substring(wind.end());
                }
            }
        }

        var field = FIELD.matcher(comment);
        int end = 0;
        // In a positionless report the first s field (after c or before weather data) is wind.
        boolean windSlot = report == null;
        while (field.region(end, comment.length()).lookingAt()) {
            int group = field.group(1) != null ? 1 : field.group(3) != null ? 3 : 5;
            char code = field.group(group).charAt(0);
            String value = field.group(group + 1);
            if (value.startsWith("-") && code != 't') {
                break;
            }
            WeatherField key = switch (code) {
                case 'c' -> WeatherField.WIND_DIRECTION;
                case 's' -> windSlot ? WeatherField.WIND_SPEED : WeatherField.SNOW_24_HOURS;
                case 'g' -> WeatherField.WIND_GUST;
                case 't' -> WeatherField.TEMPERATURE;
                case 'h' -> WeatherField.HUMIDITY;
                case 'b' -> WeatherField.BAROMETER;
                case 'r' -> WeatherField.RAIN_1_HOUR;
                case 'p' -> WeatherField.RAIN_24_HOURS;
                case 'P' -> WeatherField.RAIN_SINCE_MIDNIGHT;
                case 'L', 'l' -> WeatherField.LUMINOSITY;
                case '#' -> WeatherField.RAW_RAIN_COUNTER;
                default -> throw new AssertionError(code);
            };
            if (code == 'l' && value.chars().allMatch(Character::isDigit)) {
                value = Integer.toString(1000 + Integer.parseInt(value));
            }
            if (put(fields, key, value) && key == WeatherField.WIND_SPEED) {
                fields.put(WeatherField.WIND_SPEED_UNIT, "mph");
            }
            if (code != 'c') {
                windSlot = false;
            }
            end = field.end();
        }
        return new Data(comment.substring(end).strip(), timestamp, Map.copyOf(fields));
    }

    private static boolean put(Map<WeatherField, String> fields, WeatherField key, String value) {
        if (value.charAt(0) == '.' || value.charAt(0) == ' ') {
            return false;
        }
        if (key == WeatherField.WIND_DIRECTION) {
            int direction = Integer.parseInt(value);
            if (direction == 0 || direction > 360) {
                return false;
            }
        }
        if (key == WeatherField.HUMIDITY && Integer.parseInt(value) > 100) {
            return false;
        }
        fields.putIfAbsent(key, value);
        return true;
    }
}
