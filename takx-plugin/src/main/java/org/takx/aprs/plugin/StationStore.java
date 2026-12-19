package org.takx.aprs.plugin;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.receive.PacketEvent.WeatherField;
import org.takx.aprs.station.StationRepository;
import org.takx.aprs.station.StationRepository.Motion;
import org.takx.aprs.station.StationRepository.Station;
import org.takx.aprs.station.StationRepository.Reception;
import org.takx.aprs.station.StationRepository.WeatherTiming;
import org.takx.aprs.station.StationRepository.TrackPoint;

/** Versioned snapshot of station state, independent of host project persistence. */
final class StationStore {
    private static final int MAGIC = 0x41505253;
    private static final int VERSION = 2;
    private static final int MAX_STATIONS = 100_000;
    private static final int MAX_TRACK = 10_000;
    private final Path file;

    StationStore(Path file) {
        this.file = file;
    }

    int restore(StationRepository repository) throws IOException {
        if (Files.notExists(file)) {
            return 0;
        }
        var stations = new ArrayList<Station>();
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("Unsupported APRS station snapshot");
            }
            int version = in.readInt();
            if (version < 1 || version > VERSION) {
                throw new IOException("Unsupported APRS station snapshot version " + version);
            }
            int count = count(in, MAX_STATIONS);
            for (int index = 0; index < count; index++) {
                stations.add(readStation(in, version));
            }
            if (in.read() != -1) {
                throw new IOException("Trailing bytes in station snapshot");
            }
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            throw new IOException("Invalid APRS station snapshot", invalid);
        }
        repository.restore(stations);
        return repository.snapshots(true).size();
    }

    void save(StationRepository repository) throws IOException {
        save(repository.snapshots(true));
    }

    void save(List<Station> stations) throws IOException {
        if (stations.size() > MAX_STATIONS) {
            throw new IOException("Station snapshot exceeds capacity");
        }
        AtomicFile.write(file, output -> {
            var out = new DataOutputStream(new BufferedOutputStream(output));
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(stations.size());
            for (Station station : stations) {
                writeStation(out, station);
            }
            out.flush();
        });
    }

    private static void writeStation(DataOutputStream out, Station station) throws IOException {
        address(out, station.address());
        instant(out, station.firstHeard());
        instant(out, station.lastHeard());
        instant(out, station.lastPositionAt());
        position(out, station.position());
        motion(out, station.motion().courseDegrees(), station.motion().speedKnots(), station.motion().altitudeMetres());
        text(out, station.comment());
        out.writeInt(station.path().size());
        for (var hop : station.path()) {
            address(out, hop.address());
            out.writeBoolean(hop.repeated());
        }
        out.writeInt(station.weather().size());
        for (var field : station.weather().entrySet()) {
            out.writeUTF(field.getKey().name());
            out.writeUTF(field.getValue());
        }
        var micE = station.micE();
        out.writeBoolean(micE != null);
        if (micE != null) {
            out.writeUTF(micE.variant().name());
            out.writeUTF(micE.message().name());
            character(out, micE.deviceMarker());
            text(out, micE.maidenhead());
            channels(out, micE.telemetry());
        }
        channels(out, station.micETelemetry());
        text(out, station.rawTelemetryReport());
        if (station.track().size() > MAX_TRACK) {
            throw new IOException("Station track exceeds snapshot capacity");
        }
        out.writeInt(station.track().size());
        for (TrackPoint track : station.track()) {
            instant(out, track.receivedAt());
            position(out, track.position());
        }

        Reception reception = station.reception();
        out.writeBoolean(reception != null);
        if (reception != null) {
            address(out, reception.destination());
            out.writeUTF(reception.type().name());
            instant(out, reception.receivedAt());
        }
        WeatherTiming timing = station.weatherTiming();
        instant(out, timing.lastReceivedAt());
        text(out, timing.transmittedTimestamp());
        out.writeInt(timing.fieldTimes().size());
        for (var field : timing.fieldTimes().entrySet()) {
            out.writeUTF(field.getKey().name());
            instant(out, field.getValue());
        }
    }

    private static Station readStation(DataInputStream in, int version) throws IOException {
        var address = address(in);
        Instant first = instant(in);
        Instant last = instant(in);
        Instant lastPosition = instant(in);
        var position = position(in);
        if (first == null || last == null || first.isAfter(last)
                || (position == null) != (lastPosition == null)
                || (lastPosition != null && (lastPosition.isBefore(first) || lastPosition.isAfter(last)))) {
            throw new IOException("Invalid station timestamps");
        }
        Motion motion = motion(in);
        String comment = text(in);
        var path = new ArrayList<Ax25Decoder.Repeater>();
        int hops = count(in, 8);
        for (int index = 0; index < hops; index++) {
            path.add(new Ax25Decoder.Repeater(address(in), in.readBoolean()));
        }
        var weather = new EnumMap<WeatherField, String>(WeatherField.class);
        int fields = count(in, WeatherField.values().length);
        for (int index = 0; index < fields; index++) {
            weather.put(WeatherField.valueOf(in.readUTF()), in.readUTF());
        }
        AprsDecoder.MicE micE = null;
        if (in.readBoolean()) {
            micE = new AprsDecoder.MicE(AprsDecoder.MicEVariant.valueOf(in.readUTF()),
                    AprsDecoder.MicEMessage.valueOf(in.readUTF()), character(in), text(in), channels(in));
        }
        var telemetry = channels(in);
        String rawTelemetry = text(in);
        var track = new ArrayList<TrackPoint>();
        int points = count(in, MAX_TRACK);
        for (int index = 0; index < points; index++) {
            var time = instant(in);
            var point = position(in);
            if (time == null || lastPosition == null || point == null || time.isAfter(lastPosition)
                    || (!track.isEmpty() && time.isBefore(track.get(track.size() - 1).receivedAt()))) {
                throw new IOException("Invalid station track point");
            }
            track.add(new TrackPoint(time, point));
        }
        Reception reception = null;
        Instant weatherReceived = null;
        String reported = null;
        var fieldTimes = new EnumMap<WeatherField, Instant>(WeatherField.class);
        if (version >= 2) {
            if (in.readBoolean()) {
                reception = new Reception(address(in), PacketEvent.Type.valueOf(in.readUTF()), instant(in));
            }
            weatherReceived = instant(in);
            reported = text(in);
            int timeCount = count(in, WeatherField.values().length);
            for (int index = 0; index < timeCount; index++) {
                WeatherField field = WeatherField.valueOf(in.readUTF());
                Instant time = instant(in);
                if (time == null || !weather.containsKey(field) || weatherReceived == null
                        || time.isAfter(weatherReceived)) {
                    throw new IOException("Invalid weather field timestamp");
                }
                fieldTimes.put(field, time);
            }
        }
        return new Station(address, first, last, lastPosition, position, motion, comment, List.copyOf(path),
                weather, micE, telemetry, rawTelemetry, false, List.of(), track, reception,
                new WeatherTiming(weatherReceived, reported, fieldTimes));
    }

    private static void address(DataOutputStream out, Ax25Decoder.Address address) throws IOException {
        out.writeUTF(address.callsign());
        out.writeByte(address.ssid());
    }

    private static Ax25Decoder.Address address(DataInputStream in) throws IOException {
        String callsign = in.readUTF();
        int ssid = in.readUnsignedByte();
        if (!callsign.matches("[A-Z0-9]{1,6}") || ssid > 15) {
            throw new IOException("Invalid snapshot callsign or SSID");
        }
        return new Ax25Decoder.Address(callsign, ssid);
    }

    private static void position(DataOutputStream out, AprsDecoder.Position position) throws IOException {
        out.writeBoolean(position != null);
        if (position != null) {
            out.writeDouble(position.latitude());
            out.writeDouble(position.longitude());
            out.writeByte(position.ambiguity());
            var symbol = position.symbol();
            out.writeChar(symbol.table());
            out.writeChar(symbol.code());
            character(out, symbol.overlay());
            out.writeChar(symbol.wireTable());
            motion(out, position.courseDegrees(), position.speedKnots(), position.altitudeMetres());
            number(out, position.radioRangeMiles());
        }
    }

    private static AprsDecoder.Position position(DataInputStream in) throws IOException {
        if (!in.readBoolean()) {
            return null;
        }
        double latitude = in.readDouble();
        double longitude = in.readDouble();
        int ambiguity = in.readUnsignedByte();
        if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180 && ambiguity <= 4)) {
            throw new IOException("Invalid snapshot coordinates");
        }
        var symbol = new AprsDecoder.Symbol(in.readChar(), in.readChar(), character(in), in.readChar());
        var motion = motion(in);
        return new AprsDecoder.Position(latitude, longitude, ambiguity, symbol, motion.courseDegrees(),
                motion.speedKnots(), motion.altitudeMetres(), number(in));
    }

    private static void motion(DataOutputStream out, Integer course, Double speed, Double altitude) throws IOException {
        out.writeShort(course == null ? -1 : course);
        number(out, speed);
        number(out, altitude);
    }

    private static Motion motion(DataInputStream in) throws IOException {
        int course = in.readShort();
        return new Motion(course < 0 ? null : course, number(in), number(in));
    }

    private static void number(DataOutputStream out, Double value) throws IOException {
        out.writeDouble(value == null ? Double.NaN : value);
    }

    private static Double number(DataInputStream in) throws IOException {
        double value = in.readDouble();
        return Double.isNaN(value) ? null : value;
    }

    private static void instant(DataOutputStream out, Instant time) throws IOException {
        out.writeBoolean(time != null);
        if (time != null) {
            out.writeLong(time.getEpochSecond());
            out.writeInt(time.getNano());
        }
    }

    private static Instant instant(DataInputStream in) throws IOException {
        return in.readBoolean() ? Instant.ofEpochSecond(in.readLong(), in.readInt()) : null;
    }

    private static void text(DataOutputStream out, String value) throws IOException {
        out.writeBoolean(value != null);
        if (value != null) {
            out.writeUTF(value);
        }
    }

    private static String text(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }

    private static void character(DataOutputStream out, Character character) throws IOException {
        out.writeChar(character == null ? 0 : character);
    }

    private static Character character(DataInputStream in) throws IOException {
        char character = in.readChar();
        return character == 0 ? null : character;
    }

    private static void channels(DataOutputStream out, List<Integer> values) throws IOException {
        out.writeInt(values.size());
        for (int value : values) {
            out.writeByte(value);
        }
    }

    private static List<Integer> channels(DataInputStream in) throws IOException {
        var values = new ArrayList<Integer>();
        int count = count(in, 5);
        for (int index = 0; index < count; index++) {
            values.add(in.readUnsignedByte());
        }
        return List.copyOf(values);
    }

    private static int count(DataInputStream in, int max) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > max) {
            throw new IOException("Invalid snapshot count");
        }
        return count;
    }
}
