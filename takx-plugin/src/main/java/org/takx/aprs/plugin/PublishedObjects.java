package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HexFormat;
import java.util.Map;
import java.util.Properties;

import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.PositionBeacon.Content;
import org.takx.aprs.core.PositionBeacon.Coordinates;

final class PublishedObjects {
    private final Path file;
    enum State { ACTIVE, UPDATED, KILLED }

    record Publication(ObjectPacket packet, State state, Instant submittedAt, boolean automatic,
                       Instant createdAt, Integer intervalMinutes) {
        boolean active() { return state != State.KILLED; }
        @Override public String toString() { return packet.name() + " · " + packet.route().source() + " · " + state; }
    }

    private Map<String, Publication> records = new LinkedHashMap<>();
    private boolean writable = true;
    private boolean dirty;

    PublishedObjects(Path file) {
        this.file = file;
    }

    private static String key(Address address, String name) { return address + "/" + name; }

    Publication find(Address source, String name) { return records.get(key(source, name)); }

    boolean active(Address source, String name) {
        var record = find(source, name);
        return record != null && record.active();
    }

    private List<Publication> snapshot;
    private Address cachedSource;
    private List<Publication> bySource;

    List<Publication> all() {
        if (snapshot == null) {
            snapshot = List.copyOf(records.values());
            bySource = null;
        }
        return snapshot;
    }

    List<Publication> forSource(Address source) {
        if (snapshot == null || bySource == null || !source.equals(cachedSource)) {
            bySource = all().stream().filter(record -> record.packet().route().source().equals(source)).toList();
            cachedSource = source;
        }
        return bySource;
    }

    void restore() throws IOException {
        if (Files.notExists(file)) {
            return;
        }
        var props = new Properties();
        var restored = new LinkedHashMap<String, Publication>();
        try (var in = Files.newInputStream(file)) {
            props.load(in);
            for (String property : props.stringPropertyNames()) {
                String[] fields = props.getProperty(property).split(";", -1);
                if (fields.length != 1 && fields.length != 3 && fields.length != 4 && fields.length != 6) {
                    throw new IOException("Invalid APRS publication record");
                }
                State state = fields.length == 1 ? State.ACTIVE : State.valueOf(fields[0]);
                Instant submittedAt = fields.length == 1 || fields[1].isEmpty() ? null : Instant.parse(fields[1]);
                var frame = Ax25Decoder.decode(HexFormat.of().parseHex(fields[fields.length - 1]));
                String information = frame.informationText();
                // Locally published objects always use an 18-character header and 19-character position.
                // Decode the fixed fields separately so the original comment keeps its exact content.
                if (information.length() < 37) {
                    throw new IOException("Truncated APRS publication record");
                }
                var report = AprsDecoder.decode(frame.destination().callsign(), information.substring(0, 37));
                if (report.kind() != AprsDecoder.Kind.OBJECT || report.entity().alive() != (state != State.KILLED)) {
                    throw new IOException("Invalid locally published APRS object");
                }
                var point = report.position();
                var route = new Content(frame.source(), frame.destination(), frame.repeaters().stream()
                        .map(Ax25Decoder.Repeater::address).toList(), point.symbol(), information.substring(37));
                var packet = new ObjectPacket(report.entity().name(), route,
                        new Coordinates(point.latitude(), point.longitude()));
                String key = key(frame.source(), packet.name());
                if (restored.put(key, new Publication(packet, state, submittedAt,
                        fields.length >= 4 && autoFlag(fields[2]),
                        fields.length == 6 && !fields[3].isEmpty() ? Instant.parse(fields[3]) : null,
                        fields.length == 6 && !fields[4].isEmpty() ? interval(fields[4]) : null)) != null) {
                    throw new IOException("Duplicate APRS publication record");
                }
            }
        } catch (IOException | IllegalArgumentException | java.time.DateTimeException failure) {
            writable = false;
            throw new IOException("Invalid locally published APRS object", failure);
        }
        snapshot = null;
        records = restored;
    }

    private static boolean autoFlag(String value) {
        if (!value.equals("true") && !value.equals("false")) {
            throw new IllegalArgumentException("Invalid object retransmission flag");
        }
        return Boolean.parseBoolean(value);
    }

    private static Integer interval(String value) {
        int minutes = Integer.parseInt(value);
        return new ObjectSettings(false, minutes, false).intervalMinutes();
    }

    boolean writable() { return writable; }

    void setAutomatic(Publication publication, boolean enabled) throws IOException {
        var packet = publication.packet();
        var current = find(packet.route().source(), packet.name());
        if (current == null || !current.active()) {
            throw new IllegalStateException("Only active local objects can be scheduled");
        }
        replace(new Publication(current.packet(), current.state(), current.submittedAt(), enabled, current.createdAt(), current.intervalMinutes()));
    }

    void setInterval(Publication publication, Integer minutes) throws IOException {
        var packet = publication.packet();
        var current = find(packet.route().source(), packet.name());
        if (current == null || !current.active()) {
            throw new IllegalStateException("Only active local objects can be scheduled");
        }
        if (minutes != null) {
            new ObjectSettings(false, minutes, false);
        }
        replace(new Publication(current.packet(), current.state(), current.submittedAt(), current.automatic(),
                current.createdAt(), minutes));
    }

    void delete(Publication publication) throws IOException {
        var packet = publication.packet();
        String id = key(packet.route().source(), packet.name());
        var previous = records.get(id);
        if (previous == null || !writable) {
            throw new IllegalStateException("The local publication is unavailable");
        }
        records.remove(id);
        snapshot = null;
        dirty = true;
        try {
            persist();
        } catch (IOException failure) {
            records.put(id, previous);
            throw failure;
        }
    }

    void stop(ObjectPacket packet) throws IOException {
        var current = find(packet.route().source(), packet.name());
        replace(new Publication(packet, State.KILLED, current.submittedAt(), false, current.createdAt(), current.intervalMinutes()));
    }

    void record(ObjectPacket packet, boolean live, Instant sentAt) throws IOException {
        record(packet, live, sentAt, false);
    }

    void record(ObjectPacket packet, boolean live, Instant sentAt, boolean repeat) throws IOException {
        var previous = find(packet.route().source(), packet.name());
        boolean previouslyActive = previous != null && previous.active();
        State state = !live ? State.KILLED : !previouslyActive ? State.ACTIVE
                : repeat ? previous.state() : State.UPDATED;
        replace(new Publication(packet, state, sentAt, live && previouslyActive && previous.automatic(),
                live && !previouslyActive ? sentAt : previous == null ? null : previous.createdAt(),
                previous == null ? null : previous.intervalMinutes()));
    }

    private void replace(Publication next) throws IOException {
        var packet = next.packet();
        records.put(key(packet.route().source(), packet.name()), next);
        snapshot = null;
        dirty = true;
        persist();
    }

    void persist() throws IOException {
        if (!dirty || !writable) {
            return;
        }
        var props = new Properties();
        records.forEach((name, record) -> {
            Instant time = record.submittedAt();
            byte[] frame = record.packet().encode(time == null ? Instant.EPOCH : time, record.active());
            props.setProperty(name, record.state() + ";" + (time == null ? "" : time) + ";" + record.automatic()
                    + ";" + java.util.Objects.toString(record.createdAt(), "")
                    + ";" + java.util.Objects.toString(record.intervalMinutes(), "") + ";" + HexFormat.of().formatHex(frame));
        });
        AtomicFile.write(file, output -> props.store(output, "Locally submitted APRS objects"));
        dirty = false;
    }
}
