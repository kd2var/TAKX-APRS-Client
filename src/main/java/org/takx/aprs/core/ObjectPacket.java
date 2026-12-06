package org.takx.aprs.core;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

import org.takx.aprs.core.PositionBeacon.Content;
import org.takx.aprs.core.PositionBeacon.Coordinates;

/** Standard APRS live and killed object reports. */
public record ObjectPacket(String name, Content route, Coordinates position) {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("ddHHmm'z'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    public ObjectPacket {
        Objects.requireNonNull(route);
        Objects.requireNonNull(position);
        name = Objects.requireNonNull(name).stripTrailing();
        if (name.isBlank() || name.length() > 9 || !name.chars().allMatch(c -> c >= 32 && c <= 126)) {
            throw new IllegalArgumentException("Object name must contain 1–9 printable ASCII characters");
        }
    }

    public String information(Instant sentAt, boolean live) {
        return String.format(Locale.ROOT, ";%-9s%s%s%s", name, live ? "*" : "_", TIMESTAMP.format(sentAt),
                PositionBeacon.positionInformation(route, position));
    }

    public byte[] encode(Instant sentAt, boolean live) {
        return PositionBeacon.encodeUi(route, information(sentAt, live));
    }
}
