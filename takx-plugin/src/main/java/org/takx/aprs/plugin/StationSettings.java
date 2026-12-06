package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Properties;

import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.station.StationRepository.Station;

record StationSettings(int staleMinutes, int retentionMinutes, boolean hideStaleMap, boolean showStaleList,
                       Sort sort, Units units) {
    enum Sort {
        LAST_HEARD("Last heard"), DISTANCE("Distance"), CALLSIGN("Callsign"), LAST_POSITION("Last position");

        private final String label;
        Sort(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    enum Units {
        MILES("mi", 1609.344, "mph", 1.150779),
        KILOMETERS("km", 1000, "km/h", 1.852);

        private final String label;
        private final double metres;
        private final String speedLabel;
        private final double speedPerKnot;

        Units(String label, double metres, String speedLabel, double speedPerKnot) {
            this.label = label;
            this.metres = metres;
            this.speedLabel = speedLabel;
            this.speedPerKnot = speedPerKnot;
        }

        String formatSpeed(Double knots) {
            return knots == null ? null : String.format(Locale.ROOT, "%.1f %s", knots * speedPerKnot, speedLabel);
        }

        double convert(double value) { return value / metres; }
        @Override public String toString() { return label; }
    }

    record Row(Station station, Double distance) {}

    StationSettings {
        if (staleMinutes < 1 || retentionMinutes < staleMinutes) {
            throw new IllegalArgumentException("Retention must be at least the positive stale threshold");
        }
        Objects.requireNonNull(sort);
        Objects.requireNonNull(units);
    }

    static StationSettings defaults() {
        return new StationSettings(30, 1440, false, true, Sort.LAST_HEARD, Units.MILES);
    }

    Duration staleAfter() { return Duration.ofMinutes(staleMinutes); }
    Duration expireAfter() { return Duration.ofMinutes(retentionMinutes); }

    List<Station> onMap(List<Station> stations) {
        return hideStaleMap ? stations.stream().filter(station -> !station.stale()).toList() : stations;
    }

    List<Row> rows(List<Station> stations, Coordinates ownPosition) {
        Comparator<Row> byCall = Comparator.comparing(row -> row.station().address().callsign());
        byCall = byCall.thenComparingInt(row -> row.station().address().ssid());
        Comparator<Row> order = switch (sort == Sort.DISTANCE && ownPosition == null ? Sort.LAST_HEARD : sort) {
            case LAST_HEARD -> Comparator.comparing((Row row) -> row.station().lastHeard()).reversed();
            case CALLSIGN -> byCall;
            case DISTANCE -> Comparator.comparing(Row::distance, Comparator.nullsLast(Comparator.naturalOrder()));
            case LAST_POSITION -> Comparator.comparing(row -> row.station().lastPositionAt(),
                    Comparator.nullsLast(Comparator.reverseOrder()));
        };
        return stations.stream().filter(station -> showStaleList || !station.stale())
                .map(station -> new Row(station, distance(ownPosition, station)))
                .sorted(order.thenComparing(byCall)).toList();
    }

    private Double distance(Coordinates own, Station station) {
        if (own == null || station.position() == null) {
            return null;
        }
        double lat1 = Math.toRadians(own.latitude());
        double lat2 = Math.toRadians(station.position().latitude());
        double longitudeDelta = Math.toRadians(station.position().longitude() - own.longitude());
        double latSin = Math.sin((lat2 - lat1) / 2);
        double lonSin = Math.sin(longitudeDelta / 2);
        double a = latSin * latSin + Math.cos(lat1) * Math.cos(lat2) * lonSin * lonSin;
        return units.convert(12_742_008.8 * Math.asin(Math.sqrt(Math.min(1, a))));
    }

    static StationSettings load(Path file) throws IOException {
        if (Files.notExists(file)) {
            return defaults();
        }
        var props = new Properties();
        try (var input = Files.newInputStream(file)) {
            props.load(input);
            return new StationSettings(Integer.parseInt(props.getProperty("staleMinutes", "30")),
                    Integer.parseInt(props.getProperty("retentionMinutes", "1440")),
                    ConnectionSettings.flag(props, "hideStaleMap", "false"),
                    ConnectionSettings.flag(props, "showStaleList", "true"),
                    Sort.valueOf(props.getProperty("sort", Sort.LAST_HEARD.name())),
                    Units.valueOf(props.getProperty("units", Units.MILES.name())));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid saved station settings", invalid);
        }
    }

    void save(Path file) throws IOException {
        var props = new Properties();
        props.setProperty("staleMinutes", Integer.toString(staleMinutes));
        props.setProperty("retentionMinutes", Integer.toString(retentionMinutes));
        props.setProperty("hideStaleMap", Boolean.toString(hideStaleMap));
        props.setProperty("showStaleList", Boolean.toString(showStaleList));
        props.setProperty("sort", sort.name());
        props.setProperty("units", units.name());
        AtomicFile.write(file, output -> props.store(output, "TAK-X APRS stations"));
    }
}
