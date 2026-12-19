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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.PositionBeacon.Content;
import org.takx.aprs.receive.PacketEvent;

final class MessageService {
    private static final int LEGACY_FORMAT = 0x41504d01;
    private static final int DELETION_FORMAT = 0x41504d02;
    private static final int CONVERSATION_FORMAT = 0x41504d03;
    private static final int FORMAT = 0x41504d04;
    private static final int MAX_DELETED = 20_000;
    private static final int LIMIT = 5_000;
    private static final Duration EXPIRY = Duration.ofHours(1);
    private static final Duration DUPLICATE_WINDOW = Duration.ofHours(2);
    private static final Duration ACK_SPACING = Duration.ofSeconds(30);

    interface Link {
        boolean ready();
        boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit) throws IOException;
    }

    enum Status { QUEUED, WAITING_FOR_ACK, ACKNOWLEDGED, REJECTED, EXPIRED, RECEIVED, ACK_QUEUED, ACK_SUBMITTED, CANCELED }

    record Retry(int limit, int seconds) {
        Retry {
            if (limit < 0 || limit > 10 || seconds < 30 || seconds > 600) {
                throw new IllegalArgumentException("Retries must be 0–10 and the interval 30–600 seconds");
            }
        }
    }

    record Entry(boolean outgoing, Address sender, Address recipient, String text, String number, Instant time,
                 Status status, int attempts, Instant next, boolean unread) {
        Entry(boolean outgoing, Address sender, Address recipient, String text, String number, Instant time,
              Status status, int attempts, Instant next) {
            this(outgoing, sender, recipient, text, number, time, status, attempts, next, false);
        }

        Entry read() {
            return new Entry(outgoing, sender, recipient, text, number, time, status, attempts, next, false);
        }
        Address peer() { return outgoing ? recipient : sender; }

        private MessageKey key() { return new MessageKey(sender, recipient, text, number, time); }

        boolean sameMessage(Entry other) {
            return other != null && outgoing == other.outgoing && sender.equals(other.sender)
                    && recipient.equals(other.recipient) && Objects.equals(number, other.number)
                    && time.equals(other.time) && text.equals(other.text);
        }

        boolean canCancel() { return outgoing && pending(this); }

        boolean canRetry() {
            return outgoing && (status == Status.EXPIRED || status == Status.REJECTED || status == Status.CANCELED);
        }

        Entry with(Status status, int attempts, Instant next) {
            return new Entry(outgoing, sender, recipient, text, number, time, status, attempts, next, unread);
        }
    }

    private record MessageKey(Address sender, Address recipient, String text, String number, Instant time) {}

    private record Submission(Entry reserved, byte[] wire) {}

    private final Path file;
    private final Clock clock;
    private volatile List<Address> conversations = List.of();
    private volatile List<Entry> history = List.of();
    private Map<String, Instant> deleted = Map.of();
    private Retry retry = new Retry(3, 60);
    private int sequence;
    private boolean writable = true;
    private Entry writing;
    private final java.util.function.Consumer<Entry> incoming;

    synchronized void markRead(List<Entry> viewed) throws IOException {
        var keys = new java.util.HashSet<MessageKey>();
        viewed.stream().filter(Entry::unread).map(Entry::key).forEach(keys::add);
        var entries = history.stream().map(entry -> entry.unread() && keys.contains(entry.key())
                ? entry.read() : entry).toList();
        if (!entries.equals(history)) save(entries, sequence, retry);
    }

    MessageService(Path file, Clock clock) {
        this(file, clock, entry -> {});
    }

    MessageService(Path file, Clock clock, java.util.function.Consumer<Entry> incoming) {
        this.incoming = incoming;
        this.file = file;
        this.clock = clock;
    }

    synchronized void restore() throws IOException {
        if (Files.notExists(file)) {
            return;
        }
        var restored = new ArrayList<Entry>();
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int format = in.readInt();
            if (format != FORMAT && format != CONVERSATION_FORMAT && format != DELETION_FORMAT && format != LEGACY_FORMAT) {
                throw new IOException("Unsupported APRS message history");
            }
            var policy = new Retry(in.readInt(), in.readInt());
            int lastId = in.readInt();
            int count = in.readInt();
            if (lastId < 0 || lastId > 99_999 || count < 0 || count > LIMIT) {
                throw new IOException("Invalid APRS message history size or sequence");
            }
            for (int i = 0; i < count; i++) {
                restored.add(new Entry(in.readBoolean(), AprsMessage.stationAddress(in.readUTF()),
                        AprsMessage.stationAddress(in.readUTF()), in.readUTF(), nullable(in.readUTF()),
                        Instant.ofEpochMilli(in.readLong()), Status.valueOf(in.readUTF()), in.readInt(),
                        Instant.ofEpochMilli(in.readLong()), format == FORMAT && in.readBoolean()));
            }
            var restoredDeleted = new LinkedHashMap<String, Instant>();
            if (format != LEGACY_FORMAT) {
                int countDeleted = in.readInt();
                if (countDeleted < 0 || countDeleted > MAX_DELETED) {
                    throw new IOException("Invalid APRS deletion history size");
                }
                for (int i = 0; i < countDeleted; i++) {
                    String key = in.readUTF();
                    Instant expiry = Instant.ofEpochMilli(in.readLong());
                    if (clock.instant().isBefore(expiry)) {
                        restoredDeleted.put(key, expiry);
                    }
                }
            }
            var peers = new java.util.LinkedHashSet<Address>();
            restored.forEach(entry -> peers.add(entry.peer()));
            if (format >= CONVERSATION_FORMAT) {
                int countPeers = in.readInt();
                if (countPeers < 0 || countPeers > LIMIT) {
                    throw new IOException("Invalid APRS conversation count");
                }
                for (int i = 0; i < countPeers; i++) {
                    peers.add(AprsMessage.stationAddress(in.readUTF()));
                }
            }
            conversations = List.copyOf(peers);
            if (in.read() != -1) {
                throw new IOException("Trailing bytes in APRS message history");
            }
            retry = policy;
            sequence = lastId;
            history = List.copyOf(restored);
            deleted = restoredDeleted;
        } catch (IOException | RuntimeException failure) {
            writable = false;
            throw new IOException("Could not restore APRS message history", failure);
        }
    }

    private static String nullable(String value) { return value.isEmpty() ? null : value; }

    synchronized Retry retry() { return retry; }

    synchronized void configure(Retry next) throws IOException {
        save(history, sequence, next);
    }

    List<Address> conversations() { return conversations; }

    synchronized void openConversation(Address peer) throws IOException {
        if (!conversations.contains(peer)) {
            var peers = new ArrayList<>(conversations);
            peers.add(peer);
            save(history, sequence, retry, deleted, peers);
        }
    }

    List<Entry> history() { return history; }

    synchronized void queue(Content route, Address to, String text) throws IOException {
        if (route.source().equals(to)) {
            throw new IllegalArgumentException("Enter a different APRS destination");
        }
        int nextId = (sequence % 99_999) + 1;
        String number = Integer.toString(nextId);
        AprsMessage.encodeText(route, to, text, number);
        var now = clock.instant();
        append(new Entry(true, route.source(), to, text, number, now, Status.QUEUED, 0, now), nextId);
    }

    synchronized void cancel(Entry selected) throws IOException {
        int index = indexOf(selected);
        if (index >= 0 && history.get(index).canCancel()) {
            var current = history.get(index);
            replace(index, current.with(Status.CANCELED, current.attempts(), current.next()));
        }
    }

    synchronized void retry(Content route, Entry selected) throws IOException {
        int index = indexOf(selected);
        if (index < 0 || !history.get(index).canRetry()) {
            throw new IllegalArgumentException("Select a failed, rejected or canceled APRS message");
        }
        var current = history.get(index);
        if (!current.sender().equals(route.source())) {
            throw new IllegalArgumentException("The configured APRS sender has changed");
        }
        int nextId = (sequence % 99_999) + 1;
        String number = Integer.toString(nextId);
        AprsMessage.encodeText(route, current.recipient(), current.text(), number);
        Instant now = clock.instant();
        append(new Entry(true, current.sender(), current.recipient(), current.text(), number,
                now, Status.QUEUED, 0, now), nextId, index);
    }

    synchronized void delete(Entry selected) throws IOException {
        remove(entry -> entry.sameMessage(selected), conversations);
    }

    synchronized void deleteConversation(Address peer) throws IOException {
        remove(entry -> entry.peer().equals(peer), conversations.stream().filter(address -> !address.equals(peer)).toList());
    }

    synchronized void clear() throws IOException {
        remove(entry -> true, List.of());
    }

    private int indexOf(Entry selected) {
        for (int i = 0; i < history.size(); i++) {
            if (history.get(i).sameMessage(selected)) {
                return i;
            }
        }
        return -1;
    }

    private void remove(java.util.function.Predicate<Entry> matches, List<Address> peers) throws IOException {
        var kept = new ArrayList<Entry>();
        var tombstones = new LinkedHashMap<>(deleted);
        Instant now = clock.instant();
        tombstones.values().removeIf(expiry -> !now.isBefore(expiry));
        for (var entry : history) {
            if (!matches.test(entry)) {
                kept.add(entry);
            } else if (!entry.outgoing()) {
                Instant expiry = entry.time().plus(duplicateWindow(entry.number()));
                if (now.isBefore(expiry)) {
                    tombstones.merge(fingerprint(entry.sender(), entry.recipient(), entry.number(), entry.text()),
                            expiry, (first, second) -> first.isAfter(second) ? first : second);
                }
            }
        }
        save(kept, sequence, retry, tombstones, peers);
    }

    private static Duration duplicateWindow(String number) {
        return number == null ? Duration.ofMinutes(2) : DUPLICATE_WINDOW;
    }

    private static String fingerprint(Address sender, Address recipient, String number, String text) {
        // Keep protocol duplicate detection independent of the user's deleted conversation text.
        String input = sender + "\0" + recipient + "\0" + Objects.toString(number, "") + "\0" + text;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    synchronized String receive(PacketEvent packet, Content route) throws IOException {
        return receive(packet, route, true);
    }

    // A received Internet text can later acquire an RF ACK obligation from a real RF copy.
    private static final int INTERNET_ONLY = -1;

    synchronized String receiveInternet(PacketEvent packet, Content route) throws IOException {
        return receive(packet, route, false);
    }

    private String receive(PacketEvent packet, Content route, boolean radio) throws IOException {
        var reception = packet.messageReception();
        if (reception == null) {
            return packet.error() == null ? "No decoded message" : packet.error().message();
        }
        var message = reception.message();
        Address sender = reception.sender();
        if (route == null) {
            return "Ignored: no local APRS identity configured";
        }
        if (route.source().equals(sender)) {
            return "Ignored: local echo";
        }
        try {
            AprsMessage.stationAddress(sender.toString());
        } catch (IllegalArgumentException invalid) {
            return "Ignored: invalid or reserved station sender";
        }
        boolean exactRecipient = route.source().equals(message.recipient());
        if (!exactRecipient && (message.type() != AprsMessage.Type.TEXT
                || !route.source().callsign().equals(message.recipient().callsign()))) {
            return "Ignored: addressee differs from " + route.source();
        }
        if (message.type() != AprsMessage.Type.TEXT) {
            if (!radio) {
                return "APRS-IS response monitored independently of RF retries";
            }
            return resolve(sender, message.recipient(), message.number(), message.type() == AprsMessage.Type.ACK
                    ? Status.ACKNOWLEDGED : Status.REJECTED);
        }
        String replyDecision = !radio || message.replyAck() == null ? "" : "; reply-ACK: " + (exactRecipient
                ? resolve(sender, message.recipient(), message.replyAck(), Status.ACKNOWLEDGED)
                : "ignored for different local SSID");
        var now = clock.instant();
        String number = message.number();
        if (!deleted.isEmpty()) {
            Instant until = deleted.get(fingerprint(sender, message.recipient(), number, message.body()));
            if (until != null && now.isBefore(until)) {
                return "Ignored: duplicate of deleted message" + replyDecision;
            }
        }
        Duration duplicateWindow = duplicateWindow(number);
        for (int i = history.size() - 1; i >= 0; i--) {
            Entry entry = history.get(i);
            if (!entry.outgoing() && sender.equals(entry.sender()) && message.recipient().equals(entry.recipient())
                    && Objects.equals(number, entry.number()) && message.body().equals(entry.text())
                    && !entry.time().isBefore(now.minus(duplicateWindow))) {
                if (radio && exactRecipient && (entry.status() == Status.ACK_SUBMITTED
                        || entry.status() == Status.RECEIVED && number != null && entry.attempts() == INTERNET_ONLY)) {
                    replace(i, entry.with(Status.ACK_QUEUED, Math.max(0, entry.attempts()), entry.next()));
                }
                return "Ignored: duplicate in conversation " + sender + replyDecision;
            }
        }
        var accepted = new Entry(false, sender, message.recipient(), message.body(), number, packet.receivedAt(),
                radio && exactRecipient && number != null ? Status.ACK_QUEUED : Status.RECEIVED, radio ? 0 : INTERNET_ONLY, now, true);
        append(accepted, sequence);
        incoming.accept(accepted);
        return "Accepted and saved in conversation " + sender
                + (exactRecipient ? "" : " (different local SSID, ACK suppressed)") + replyDecision;
    }

    private String resolve(Address from, Address to, String number, Status status) throws IOException {
        boolean knownPeer = false;
        for (int i = history.size() - 1; i >= 0; i--) {
            Entry entry = history.get(i);
            if (!entry.outgoing() || !entry.sender().equals(to) || !entry.recipient().equals(from)) {
                continue;
            }
            knownPeer = true;
            if (!Objects.equals(entry.number(), number)) {
                continue;
            }
            if (!entry.canCancel() || entry.time().isBefore(clock.instant().minus(EXPIRY))) {
                return "Ignored: matching outbound message is no longer pending";
            }
            if (entry.status() != Status.WAITING_FOR_ACK && entry != writing) {
                return "Ignored: matching outbound message has not been submitted";
            }
            replace(i, entry.with(status, entry.attempts(), entry.next()));
            return "Matched and saved as " + status;
        }
        return knownPeer ? "Ignored: no outbound message with that number"
                : "Ignored: no outbound message for that sender and recipient";
    }

    /** Caller schedules serialized ticks. An in-flight socket write cannot be recalled. */
    void tick(Content route, Link link) throws IOException {
        Submission submission = prepare(route, link.ready());
        if (submission == null) {
            return;
        }
        try {
            if (link.submit(submission.wire(), () -> maySubmit(submission.reserved()))) {
                markSubmitted(submission.reserved());
            }
        } finally {
            synchronized (this) {
                writing = null;
            }
        }
    }

    private synchronized boolean maySubmit(Entry attempt) {
        if (!history.contains(attempt)) {
            return false;
        }
        writing = attempt;
        return true;
    }

    private synchronized void markSubmitted(Entry attempt) throws IOException {
        int index = history.indexOf(attempt);
        if (index >= 0) {
            replace(index, attempt.with(attempt.outgoing() ? Status.WAITING_FOR_ACK : Status.ACK_SUBMITTED,
                    attempt.attempts(), attempt.next()));
        }
    }

    private synchronized Submission prepare(Content route, boolean connected) throws IOException {
        Instant now = clock.instant();
        ArrayList<Entry> expired = null;
        for (int i = 0; i < history.size(); i++) {
            Entry entry = history.get(i);
            if (!pending(entry) || now.isBefore(entry.next())) {
                continue;
            }
            if (entry.time().isBefore(now.minus(EXPIRY)) || entry.outgoing() && entry.attempts() > retry.limit()) {
                if (expired == null) expired = new ArrayList<>(history);
                expired.set(i, entry.with(entry.outgoing() ? Status.EXPIRED : Status.RECEIVED, entry.attempts(), now));
                continue;
            }
            Address sender = entry.outgoing() ? entry.sender() : entry.recipient();
            if (!connected || route == null || !route.source().equals(sender)) {
                continue;
            }
            byte[] wire = entry.outgoing()
                    ? AprsMessage.encodeText(route, entry.recipient(), entry.text(), entry.number())
                    : AprsMessage.encodeAck(route, entry.sender(), entry.number());
            var next = entry.outgoing() ? now.plusSeconds(retry.seconds()) : now.plus(ACK_SPACING);
            var attempted = entry.with(entry.status(), entry.attempts() + 1, next);
            if (expired == null) replace(i, attempted);
            else {
                expired.set(i, attempted);
                save(expired, sequence, retry);
            }
            return new Submission(attempted, wire);
        }
        if (expired != null) save(expired, sequence, retry);
        return null;
    }

    private static boolean pending(Entry entry) {
        return entry.status() == Status.QUEUED || entry.status() == Status.WAITING_FOR_ACK
                || entry.status() == Status.ACK_QUEUED;
    }

    private void append(Entry entry, int lastId) throws IOException {
        append(entry, lastId, -1);
    }

    private void append(Entry entry, int lastId, int retainedIndex) throws IOException {
        var entries = new ArrayList<>(history);
        if (entries.size() >= LIMIT) {
            int index = 0;
            while (index < entries.size() && (pending(entries.get(index)) || index == retainedIndex)) {
                index++;
            }
            if (index == entries.size()) {
                throw new IOException("APRS message history is full of pending entries");
            }
            entries.remove(index);
        }
        entries.add(entry);
        save(entries, lastId, retry);
    }

    private void replace(int index, Entry next) throws IOException {
        var entries = new ArrayList<>(history);
        entries.set(index, next);
        save(entries, sequence, retry);
    }

    private void save(List<Entry> entries, int lastId, Retry policy) throws IOException {
        save(entries, lastId, policy, deleted, conversations);
    }

    private void save(List<Entry> entries, int lastId, Retry policy, Map<String, Instant> tombstones, List<Address> peers) throws IOException {
        if (!writable) {
            throw new IOException("APRS message history is unavailable");
        }
        var nextPeers = new java.util.LinkedHashSet<>(peers);
        entries.forEach(entry -> nextPeers.add(entry.peer()));
        if (nextPeers.size() > LIMIT) {
            throw new IOException("APRS conversation limit reached");
        }
        var recent = new LinkedHashMap<>(tombstones);
        Instant now = clock.instant();
        recent.values().removeIf(expiry -> !now.isBefore(expiry));
        if (recent.size() > MAX_DELETED) {
            // Bound the cache while keeping the tombstones that expire latest.
            recent.entrySet().stream().sorted(Map.Entry.comparingByValue())
                    .limit(recent.size() - MAX_DELETED).map(Map.Entry::getKey).toList().forEach(recent::remove);
        }
        AtomicFile.write(file, output -> {
            var out = new DataOutputStream(new BufferedOutputStream(output));
            out.writeInt(FORMAT);
            out.writeInt(policy.limit());
            out.writeInt(policy.seconds());
            out.writeInt(lastId);
            out.writeInt(entries.size());
            for (Entry entry : entries) {
                out.writeBoolean(entry.outgoing());
                out.writeUTF(entry.sender().toString());
                out.writeUTF(entry.recipient().toString());
                out.writeUTF(entry.text());
                out.writeUTF(Objects.toString(entry.number(), ""));
                out.writeLong(entry.time().toEpochMilli());
                out.writeUTF(entry.status().name());
                out.writeInt(entry.attempts());
                out.writeLong(entry.next().toEpochMilli());
                out.writeBoolean(entry.unread());
            }
            out.writeInt(recent.size());
            for (var entry : recent.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeLong(entry.getValue().toEpochMilli());
            }
            out.writeInt(nextPeers.size());
            for (Address peer : nextPeers) {
                out.writeUTF(peer.toString());
            }
            out.flush();
        });
        history = List.copyOf(entries);
        conversations = List.copyOf(nextPeers);
        deleted = recent;
        sequence = lastId;
        retry = policy;
    }
}
