package org.takx.aprs.station;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.core.PacketDecodeException;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.receive.PacketEvent.WeatherField;

/** In-memory station state. Every public operation is atomic with respect to other callers. */
public final class StationRepository {
    private static final int RECENT_PACKET_LIMIT = 128;

    public record Config(Duration staleAfter, Duration expireAfter, Duration duplicateWindow,
                         int historyLimit, int trackLimit) {
        public Config {
            Objects.requireNonNull(staleAfter);
            Objects.requireNonNull(expireAfter);
            Objects.requireNonNull(duplicateWindow);
            if (staleAfter.isNegative() || staleAfter.isZero() || expireAfter.compareTo(staleAfter) < 0
                    || duplicateWindow.isNegative() || historyLimit < 0 || trackLimit < 0) {
                throw new IllegalArgumentException("Invalid station retention settings");
            }
        }

        public static Config defaults() {
            return new Config(Duration.ofHours(1), Duration.ofHours(24), Duration.ofSeconds(30), 32, 128);
        }
    }

    public enum Update { CREATED, UPDATED, DUPLICATE, IGNORED }

    public record TrackPoint(Instant receivedAt, AprsDecoder.Position position) {}

    /** Last reported measurements. Values can come from different packets. */
    public record Motion(Integer courseDegrees, Double speedKnots, Double altitudeMetres) {}

    public record Reception(Ax25Decoder.Address destination, PacketEvent.Type type, Instant receivedAt) {}

    public record WeatherTiming(Instant lastReceivedAt, String transmittedTimestamp,
                                Map<WeatherField, Instant> fieldTimes) {
        public WeatherTiming {
            fieldTimes = Map.copyOf(fieldTimes);
        }
    }

    public record Station(Ax25Decoder.Address address, Instant firstHeard, Instant lastHeard,
                          Instant lastPositionAt, AprsDecoder.Position position, Motion motion, String comment,
                          List<Ax25Decoder.Repeater> path, Map<WeatherField, String> weather,
                          AprsDecoder.MicE micE, List<Integer> micETelemetry, String rawTelemetryReport, boolean stale,
                          List<PacketEvent> history, List<TrackPoint> track, Reception reception, WeatherTiming weatherTiming) {}

    private record PacketKey(Ax25Decoder.Address destination, String information) {}

    private static final class Entry {
        final Instant firstHeard;
        Instant lastHeard;
        Instant lastPositionAt;
        AprsDecoder.Position position;
        Integer course;
        Double speed;
        Double altitude;
        String comment;
        List<Ax25Decoder.Repeater> path = List.of();
        final Map<WeatherField, String> weather = new EnumMap<>(WeatherField.class);
        AprsDecoder.MicE micE;
        List<Integer> micETelemetry = List.of();
        String rawTelemetryReport;
        Reception reception;
        Instant lastWeatherReceived;
        String weatherReportTime;
        final Map<WeatherField, Instant> weatherTimes = new EnumMap<>(WeatherField.class);
        final ArrayDeque<PacketEvent> history = new ArrayDeque<>();
        final ArrayDeque<TrackPoint> track = new ArrayDeque<>();
        final LinkedHashMap<PacketKey, Instant> recent = new LinkedHashMap<>();

        Entry(Instant receivedAt) {
            firstHeard = receivedAt;
            lastHeard = receivedAt;
        }
    }

    private final Clock clock;
    private final Config config;
    private final Map<Ax25Decoder.Address, Entry> entries = new HashMap<>();
    private List<Station> cached;
    private Instant cachedAt;
    private Instant nextTransition;
    private long revision;
    private Duration staleAfter;
    private Duration expireAfter;

    public StationRepository(Clock clock, Config config) {
        this.clock = Objects.requireNonNull(clock);
        this.config = Objects.requireNonNull(config);
        staleAfter = config.staleAfter();
        expireAfter = config.expireAfter();
    }

    public synchronized Update accept(PacketEvent event) {
        if (event.frame() == null || (event.error() != null
                && event.error().reason() == PacketDecodeException.Reason.MALFORMED)) {
            return Update.IGNORED;
        }
        Instant received = event.receivedAt();
        Instant now = clock.instant();
        expireAt(now);
        if (beyond(received, now, expireAfter)) {
            return Update.IGNORED;
        }
        var address = event.source();
        Entry entry = entries.get(address);
        boolean created = entry == null;
        if (created) {
            entry = new Entry(received);
            entries.put(address, entry);
        } else if (received.isBefore(entry.lastHeard)) {
            return Update.IGNORED;
        }

        revision++;
        cached = null;
        entry.lastHeard = received;
        entry.path = event.path();
        entry.reception = new Reception(event.destination(), event.type(), received);
        if (duplicate(entry, event)) {
            return Update.DUPLICATE;
        }

        AprsDecoder.Report report = event.report();
        if (report == null || report.kind() == AprsDecoder.Kind.STATION) {
            if (event.comment() != null) {
                entry.comment = event.comment();
            }
            if (event.type() == PacketEvent.Type.WEATHER) {
                entry.lastWeatherReceived = received;
                entry.weatherReportTime = event.weatherReportTime();
                entry.weather.putAll(event.weather());
                for (WeatherField field : event.weather().keySet()) {
                    entry.weatherTimes.put(field, received);
                }
            }
        }
        if (report != null && report.kind() == AprsDecoder.Kind.STATION) {
            AprsDecoder.Position position = report.position();
            if (changedCoordinates(entry.position, position)) {
                append(entry.track, new TrackPoint(received, position), config.trackLimit());
            }
            entry.position = position;
            entry.lastPositionAt = received;
            if (event.type() != PacketEvent.Type.WEATHER && position.courseDegrees() != null) {
                entry.course = position.courseDegrees();
            }
            if (event.type() != PacketEvent.Type.WEATHER && position.speedKnots() != null) {
                entry.speed = position.speedKnots();
            }
            if (position.altitudeMetres() != null) {
                entry.altitude = position.altitudeMetres();
            }
            if (report.micE() != null) {
                entry.micE = report.micE();
                if (!report.micE().telemetry().isEmpty()) {
                    entry.micETelemetry = report.micE().telemetry();
                }
            }
        }
        if (event.type() == PacketEvent.Type.TELEMETRY) {
            entry.rawTelemetryReport = event.information();
        }
        append(entry.history, event, config.historyLimit());
        return created ? Update.CREATED : Update.UPDATED;
    }

    /** Restore retained state without changing reception or position timestamps. */
    public synchronized void restore(List<Station> saved) {
        Instant now = clock.instant();
        expireAt(now);
        for (Station station : saved) {
            Entry current = entries.get(station.address());
            if (beyond(station.lastHeard(), now, expireAfter)
                    || (current != null && !station.lastHeard().isAfter(current.lastHeard))) {
                continue;
            }
            Entry entry = new Entry(station.firstHeard());
            entry.lastHeard = station.lastHeard();
            entry.lastPositionAt = station.lastPositionAt();
            entry.position = station.position();
            entry.course = station.motion().courseDegrees();
            entry.speed = station.motion().speedKnots();
            entry.altitude = station.motion().altitudeMetres();
            entry.comment = station.comment();
            entry.path = List.copyOf(station.path());
            entry.weather.putAll(station.weather());
            entry.micE = station.micE();
            entry.micETelemetry = List.copyOf(station.micETelemetry());
            entry.rawTelemetryReport = station.rawTelemetryReport();
            entry.reception = station.reception();
            entry.lastWeatherReceived = station.weatherTiming().lastReceivedAt();
            entry.weatherReportTime = station.weatherTiming().transmittedTimestamp();
            entry.weatherTimes.putAll(station.weatherTiming().fieldTimes());
            for (TrackPoint point : station.track()) {
                append(entry.track, point, config.trackLimit());
            }
            entries.put(station.address(), entry);
            revision++;
            cached = null;
        }
    }

    public synchronized void setStaleAfter(Duration window) {
        if (window.isZero() || window.isNegative() || window.compareTo(expireAfter) > 0) {
            throw new IllegalArgumentException("Invalid station stale window");
        }
        cached = null;
        staleAfter = window;
    }

    /** Applies both windows without rebuilding or replaying station state. */
    public synchronized void setRetention(Duration stale, Duration expire) {
        if (stale.isNegative() || stale.isZero() || expire.compareTo(stale) < 0) {
            throw new IllegalArgumentException("Retention must be at least the positive stale threshold");
        }
        cached = null;
        staleAfter = stale;
        expireAfter = expire;
    }

    public synchronized Optional<Station> find(Ax25Decoder.Address address) {
        Instant now = clock.instant();
        expireAt(now);
        Entry entry = entries.get(address);
        return entry == null ? Optional.empty() : Optional.of(snapshot(address, entry, now));
    }

    public synchronized List<Station> snapshots(boolean includeStale) {
        Instant now = clock.instant();
        if (cached == null || now.isBefore(cachedAt) || now.isAfter(nextTransition)) {
            expireAt(now);
            cachedAt = now;
            nextTransition = Instant.MAX;
            cached = entries.entrySet().stream().map(row -> snapshot(row.getKey(), row.getValue(), now))
                    .sorted(Comparator.comparing(Station::lastHeard).reversed()
                            .thenComparing(station -> station.address().toString()))
                    .toList();
            for (var station : cached) {
                var deadline = station.lastHeard().plus(station.stale() ? expireAfter : staleAfter);
                if (deadline.isBefore(nextTransition)) nextTransition = deadline;
            }
        }
        return includeStale ? cached : cached.stream().filter(station -> !station.stale()).toList();
    }

    public synchronized long revision() { return revision; }

    public synchronized int expire() {
        return expireAt(clock.instant());
    }

    private Station snapshot(Ax25Decoder.Address address, Entry entry, Instant now) {
        return new Station(address, entry.firstHeard, entry.lastHeard, entry.lastPositionAt,
                entry.position, new Motion(entry.course, entry.speed, entry.altitude), entry.comment, entry.path, Map.copyOf(entry.weather), entry.micE,
                entry.micETelemetry, entry.rawTelemetryReport, beyond(entry.lastHeard, now, staleAfter),
                List.copyOf(entry.history), List.copyOf(entry.track), entry.reception,
                new WeatherTiming(entry.lastWeatherReceived, entry.weatherReportTime, entry.weatherTimes));
    }

    private int expireAt(Instant now) {
        int previous = entries.size();
        entries.values().removeIf(entry -> beyond(entry.lastHeard, now, expireAfter));
        if (previous != entries.size()) {
            revision++;
            cached = null;
        }
        return previous - entries.size();
    }

    private boolean duplicate(Entry entry, PacketEvent event) {
        if (config.duplicateWindow().isZero()) {
            return false;
        }
        Instant received = event.receivedAt();
        entry.recent.values().removeIf(seen -> beyond(seen, received, config.duplicateWindow()));
        PacketKey key = new PacketKey(event.destination(), event.information());
        if (entry.recent.containsKey(key)) {
            return true;
        }
        if (entry.recent.size() == RECENT_PACKET_LIMIT) {
            entry.recent.remove(entry.recent.keySet().iterator().next());
        }
        entry.recent.put(key, received);
        return false;
    }

    private static boolean beyond(Instant time, Instant now, Duration window) {
        return Duration.between(time, now).compareTo(window) > 0;
    }

    private static boolean changedCoordinates(AprsDecoder.Position old, AprsDecoder.Position next) {
        return old == null || old.latitude() != next.latitude() || old.longitude() != next.longitude()
                || old.ambiguity() != next.ambiguity();
    }

    private static <T> void append(ArrayDeque<T> queue, T value, int limit) {
        if (limit > 0) {
            if (queue.size() == limit) {
                queue.removeFirst();
            }
            queue.addLast(value);
        }
    }
}
