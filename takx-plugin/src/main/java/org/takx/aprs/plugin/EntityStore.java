package org.takx.aprs.plugin;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;

import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;

/** Latest report per received entity, including tombstones that suppress older arrivals. */
final class EntityStore {
    private static final int LEGACY_FORMAT = 0x41504501;
    private static final int FORMAT = 0x41504502;
    private static final int LIMIT = 20_000;
    private Duration retention = StationSettings.defaults().expireAfter();

    record Key(AprsDecoder.Kind kind, String name, Address localOwner) {
        String uid() {
            return "takx.aprs." + kind.name().toLowerCase(java.util.Locale.ROOT) + "."
                    + java.util.HexFormat.of().formatHex(name.getBytes(java.nio.charset.StandardCharsets.US_ASCII))
                    + (localOwner == null ? "" : ".local." + localOwner);
        }
    }

    record Entity(Key key, PacketEvent packet) {
        Address source() { return packet.source(); }
        AprsDecoder.Report report() { return packet.report(); }
        boolean alive() { return report().entity().alive(); }
    }

    private final Clock clock;
    private final Path file;
    private final java.util.function.Predicate<PacketEvent> isLocalPublication;
    private long revision;
    long revision() { expire(); return revision; }

    private final LinkedHashMap<Key, Entity> entries = new LinkedHashMap<>();
    private boolean dirty;
    private boolean writable = true;

    EntityStore(Path file, Clock clock) {
        this(file, clock, ignored -> false);
    }

    EntityStore(Path file, Clock clock, java.util.function.Predicate<PacketEvent> isLocalPublication) {
        this.file = file;
        this.clock = clock;
        this.isLocalPublication = isLocalPublication;
    }

    void setRetention(Duration retention) {
        this.retention = retention;
        expire();
    }

    void forgetObject(Address source, String name) {
        revision++;
        dirty |= entries.remove(new Key(AprsDecoder.Kind.OBJECT, name, source)) != null;
        var shared = new Key(AprsDecoder.Kind.OBJECT, name, null);
        var entry = entries.get(shared);
        if (entry != null && source.equals(entry.source())) {
            revision++;
            entries.remove(shared);
            dirty = true;
        }
    }

    private Key key(PacketEvent packet) {
        var report = packet.report();
        if (packet.source() == null || packet.error() != null || report == null || report.entity() == null) {
            return null;
        }
        return new Key(report.kind(), report.entity().name(),
                isLocalPublication.test(packet) ? packet.source() : null);
    }

    void accept(PacketEvent packet) {
        Key key = key(packet);
        if (key == null || packet.receivedAt().isBefore(cutoff())) {
            return;
        }
        if (key.localOwner() != null) {
            var shared = new Key(key.kind(), key.name(), null);
            var existing = entries.get(shared);
            if (existing != null && existing.source().equals(key.localOwner())) {
                revision++;
                entries.remove(shared);
                dirty = true;
            }
        }
        Entity previous = entries.get(key);
        if (previous != null && (packet.receivedAt().isBefore(previous.packet().receivedAt())
                || !previous.alive() && packet.report().entity().alive()
                    && packet.receivedAt().equals(previous.packet().receivedAt()))) {
            return;
        }
        if (previous == null && entries.size() >= LIMIT) {
            expire();
            if (entries.size() >= LIMIT) {
                return;
            }
        }
        revision++;
        entries.put(key, new Entity(key, packet));
        dirty = true;
    }

    List<Entity> active() {
        expire();
        return entries.values().stream().filter(Entity::alive).toList();
    }

    List<Entity> forDisplay() {
        expire();
        return entries.values().stream()
                .sorted(java.util.Comparator.comparing((Entity entity) -> entity.packet().receivedAt()).reversed())
                .toList();
    }

    private Instant cutoff() { return clock.instant().minus(retention); }

    private void expire() {
        Instant cutoff = cutoff();
        if (entries.values().removeIf(entity -> entity.packet().receivedAt().isBefore(cutoff))) {
            revision++;
            dirty = true;
        }
    }

    void restore() throws IOException {
        if (Files.notExists(file)) {
            return;
        }
        var restored = new LinkedHashMap<Key, Entity>();
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int format = in.readInt();
            int count = in.readInt();
            if ((format != FORMAT && format != LEGACY_FORMAT) || count < 0 || count > LIMIT) {
                throw new IOException("Unsupported or invalid APRS entity snapshot");
            }
            for (int i = 0; i < count; i++) {
                Instant received = Instant.ofEpochSecond(in.readLong(), in.readInt());
                boolean internet = format == FORMAT && in.readBoolean();
                int port = in.readUnsignedByte();
                int size = in.readUnsignedShort();
                if (size < (internet ? 1 : 16) || size > (internet ? 510 : 330)) {
                    throw new IOException("Invalid APRS entity frame length");
                }
                byte[] frame = new byte[size];
                in.readFully(frame);
                var packet = internet
                        ? AprsReceiver.decodeTnc2(received, new String(frame, java.nio.charset.StandardCharsets.ISO_8859_1))
                        : AprsReceiver.decode(received, port, frame);
                Key key = key(packet);
                if (key == null || restored.put(key, new Entity(key, packet)) != null) {
                    throw new IOException("Invalid APRS entity record");
                }
            }
            if (in.read() != -1) {
                throw new IOException("Trailing bytes in APRS entity snapshot");
            }
        } catch (IOException | IllegalArgumentException | java.time.DateTimeException invalid) {
            writable = false;
            throw new IOException("Invalid APRS entity snapshot", invalid);
        }
        revision++;
        entries.putAll(restored);
        expire();
    }

    record PendingSave(long revision, List<Entity> rows) {}

    PendingSave pendingSave() {
        expire();
        return dirty && writable ? new PendingSave(revision, List.copyOf(entries.values())) : null;
    }

    void saved(PendingSave save) {
        if (revision == save.revision()) dirty = false;
    }

    void persist() throws IOException {
        var pending = pendingSave();
        if (pending != null) {
            write(pending);
            saved(pending);
        }
    }

    void write(PendingSave pending) throws IOException {
        var rows = pending.rows();
        AtomicFile.write(file, output -> {
            var out = new DataOutputStream(new BufferedOutputStream(output));
            boolean hasInternet = rows.stream().anyMatch(entity -> entity.packet().radioPort() == -1);
            out.writeInt(hasInternet ? FORMAT : LEGACY_FORMAT);
            out.writeInt(rows.size());
            for (Entity entity : rows) {
                var packet = entity.packet();
                var frame = packet.rawAx25();
                out.writeLong(packet.receivedAt().getEpochSecond());
                out.writeInt(packet.receivedAt().getNano());
                if (hasInternet) {
                    out.writeBoolean(packet.radioPort() == -1);
                }
                out.writeByte(packet.radioPort());
                out.writeShort(frame.length);
                out.write(frame);
            }
            out.flush();
        });
    }
}
