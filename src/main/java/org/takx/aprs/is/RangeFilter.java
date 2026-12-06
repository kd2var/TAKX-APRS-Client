package org.takx.aprs.is;

import java.util.Locale;
import org.takx.aprs.core.PositionBeacon.Coordinates;

public record RangeFilter(Coordinates center, double kilometers) {
    public RangeFilter {
        java.util.Objects.requireNonNull(center);
        if (!(kilometers >= 0.01 && kilometers <= 20000)) {
            throw new IllegalArgumentException("APRS-IS radius must be 0.01–20000 km");
        }
    }

    public String command() {
        return String.format(Locale.ROOT, "r/%.5f/%.5f/%.2f", center.latitude(), center.longitude(), kilometers);
    }

    public boolean movedFrom(RangeFilter previous) {
        double lat = Math.toRadians(center.latitude());
        double oldLat = Math.toRadians(previous.center.latitude());
        double a = Math.pow(Math.sin((lat - oldLat) / 2), 2) + Math.cos(lat) * Math.cos(oldLat)
                * Math.pow(Math.sin(Math.toRadians(center.longitude() - previous.center.longitude()) / 2), 2);
        return kilometers != previous.kilometers || 12742 * Math.asin(Math.sqrt(Math.min(1, a))) >= 5;
    }
}
