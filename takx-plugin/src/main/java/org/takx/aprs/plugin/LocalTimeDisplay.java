package org.takx.aprs.plugin;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

final class LocalTimeDisplay {
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss z");

    private static final DateTimeFormatter READABLE =
            DateTimeFormatter.ofPattern("MMM d, uuuu h:mm:ss a z", java.util.Locale.ENGLISH);

    static String readable(Instant instant) {
        return instant == null ? "—" : READABLE.withZone(capturedLocalZone == null
                ? ZoneId.systemDefault() : capturedLocalZone).format(instant);
    }

    private static volatile ZoneId capturedLocalZone;

    static void useHostLocalZone(java.util.TimeZone zone) {
        capturedLocalZone = zone == null ? null : zone.toZoneId();
    }

    private LocalTimeDisplay() {}

    static String format(Instant instant) {
        return instant == null ? "—" : FORMAT.withZone(capturedLocalZone == null ? ZoneId.systemDefault() : capturedLocalZone).format(instant);
    }
}
