package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.takx.aprs.core.AprsBroadcast;
import org.takx.aprs.core.AprsBroadcast.Bulletin;
import org.takx.aprs.core.AprsMessage.Envelope;

final class BroadcastStore {
    private static final int MAX_RECEIVED = 1000;
    private static final int MAX_HISTORY = 5000;
    private static final int MAX_DEFINITIONS = 100;
    private static final Duration DUPLICATES = Duration.ofSeconds(60);

    record Key(String sender, String addressee) {}
    record Received(Key key, Bulletin bulletin, Instant first, Instant recent, Set<String> transports, boolean unread) {
        Received read() { return new Received(key, bulletin, first, recent, transports, false); }
    }
    record GroupMessage(String group, String sender, String text, String number, Instant time, boolean outgoing, boolean unread) {
        GroupMessage(String group, String sender, String text, String number, Instant time, boolean outgoing) {
            this(group, sender, text, number, time, outgoing, !outgoing);
        }
        GroupMessage read() { return new GroupMessage(group, sender, text, number, time, outgoing, false); }
    }
    record Outgoing(Bulletin bulletin, int minutes, Instant last, String status) {
        Outgoing {
            if (minutes < bulletin.kind().minimumMinutes() || minutes > 1440 || bulletin.text().isBlank()) {
                throw new IllegalArgumentException("Enter text and a repeat interval of "
                        + bulletin.kind().minimumMinutes() + "–1440 minutes");
            }
        }
    }
    record Snapshot(int retention, Map<String, Boolean> groups, Set<String> bulletinGroups,
                    List<Received> received, List<GroupMessage> history, Map<String, Outgoing> outgoing) {
        Snapshot {
            groups = java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(groups));
            bulletinGroups = Set.copyOf(bulletinGroups);
            received = List.copyOf(received);
            history = List.copyOf(history);
            outgoing = java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(outgoing));
        }
    }

    private final Path file;
    private final Clock clock;
    private volatile Snapshot snapshot = new Snapshot(30, Map.of(), Set.of(), List.of(), List.of(), Map.of());
    private boolean writable = true;
    private final java.util.function.Consumer<AprsNotifications.Alert> incoming;

    void markGroupsRead(List<GroupMessage> viewed) throws IOException {
        var state = snapshot;
        var seen = Set.copyOf(viewed);
        var entries = state.history().stream().map(row -> row.unread() && seen.contains(row) ? row.read() : row).toList();
        if (!entries.equals(state.history())) save(new Snapshot(state.retention(), state.groups(), state.bulletinGroups(),
                state.received(), entries, state.outgoing()));
    }

    void markBulletinsRead(List<Received> viewed) throws IOException {
        var state = snapshot;
        var seen = Set.copyOf(viewed);
        var entries = state.received().stream().map(row -> row.unread() && seen.contains(row)
                ? row.read() : row).toList();
        if (!entries.equals(state.received())) save(new Snapshot(state.retention(), state.groups(), state.bulletinGroups(),
                entries, state.history(), state.outgoing()));
    }

    private void initializeGroups() throws IOException {
        var state = snapshot;
        var groups = new LinkedHashMap<>(state.groups());
        List.of("ALL", "CQ", "QST").forEach(group -> groups.putIfAbsent(group, true));
        save(new Snapshot(state.retention(), groups, state.bulletinGroups(), state.received(), state.history(), state.outgoing()));
    }

    BroadcastStore(Path file, Clock clock) {
        this(file, clock, alert -> {});
    }

    BroadcastStore(Path file, Clock clock, java.util.function.Consumer<AprsNotifications.Alert> incoming) {
        this.incoming = incoming;
        this.file = file;
        this.clock = clock;
    }

    Snapshot snapshot() { return snapshot; }

    void restore() throws IOException {
        if (Files.notExists(file)) {
            initializeGroups();
            return;
        }
        var p = new Properties();
        try (var in = Files.newInputStream(file)) {
            p.load(in);
            if (!"1".equals(p.getProperty("format"))) throw new IOException("Unsupported APRS broadcast history");
            int days = retention(Integer.parseInt(p.getProperty("retention")));
            var groups = new LinkedHashMap<String, Boolean>();
            for (int i = 0; i < count(p, "groups", MAX_DEFINITIONS + 3); i++) {
                groups.putIfAbsent(AprsBroadcast.groupName(p.getProperty("groups." + i + ".name")),
                        Boolean.parseBoolean(p.getProperty("groups." + i + ".enabled")));
            }
            var received = new ArrayList<Received>();
            for (int i = 0; i < count(p, "received", MAX_RECEIVED); i++) {
                String prefix = "received." + i + ".";
                Bulletin bulletin = readBulletin(p, prefix);
                received.add(new Received(new Key(p.getProperty(prefix + "sender"), bulletin.addressee()), bulletin,
                        Instant.parse(p.getProperty(prefix + "first")), Instant.parse(p.getProperty(prefix + "recent")),
                        Set.of(p.getProperty(prefix + "transports").split(",")),
                        Boolean.parseBoolean(p.getProperty(prefix + "unread"))));
            }
            var history = new ArrayList<GroupMessage>();
            for (int i = 0; i < count(p, "history", MAX_HISTORY); i++) {
                String prefix = "history." + i + ".";
                history.add(new GroupMessage(p.getProperty(prefix + "group"), p.getProperty(prefix + "sender"),
                        p.getProperty(prefix + "text"), p.getProperty(prefix + "number"),
                        Instant.parse(p.getProperty(prefix + "time")), Boolean.parseBoolean(p.getProperty(prefix + "outgoing")),
                        Boolean.parseBoolean(p.getProperty(prefix + "unread"))));
            }
            var outgoing = new LinkedHashMap<String, Outgoing>();
            for (int i = 0; i < count(p, "outgoing", MAX_DEFINITIONS); i++) {
                String prefix = "outgoing." + i + ".";
                String last = p.getProperty(prefix + "last");
                outgoing.put(p.getProperty(prefix + "key"), new Outgoing(readBulletin(p, prefix),
                        Integer.parseInt(p.getProperty(prefix + "minutes")), last.isEmpty() ? null : Instant.parse(last),
                        p.getProperty(prefix + "status")));
            }
            snapshot = new Snapshot(days, groups, subscriptions(p.getProperty("bulletinGroups")),
                    retained(received, days), history, outgoing);
            if (!Boolean.parseBoolean(p.getProperty("defaultGroupsInitialized"))) initializeGroups();
        } catch (IOException | RuntimeException failure) {
            writable = false;
            throw new IOException("Could not restore APRS broadcast data", failure);
        }
    }

    void receive(Bulletin bulletin, String sender, Instant time, String transport) throws IOException {
        receive(bulletin, sender, time, transport, true);
    }

    void receive(Bulletin bulletin, String sender, Instant time, String transport, boolean remote) throws IOException {
        var state = snapshot;
        var key = new Key(sender, bulletin.addressee());
        var entries = new ArrayList<>(state.received());
        var prior = entries.stream().filter(row -> row.key().equals(key)).findFirst().orElse(null);
        var transports = new LinkedHashSet<String>();
        if (prior != null) {
            entries.remove(prior);
            transports.addAll(prior.transports());
        }
        transports.add(transport);
        boolean latest = prior == null || !time.isBefore(prior.recent());
        boolean changed = latest && (prior == null || !bulletin.equals(prior.bulletin()));
        boolean eligible = remote && (bulletin.group().isEmpty() || state.bulletinGroups().contains(bulletin.group()));
        entries.add(new Received(key, latest ? bulletin : prior.bulletin(), prior == null ? time : prior.first(),
                latest ? time : prior.recent(), Set.copyOf(transports),
                changed ? eligible : prior.unread()));
        save(new Snapshot(state.retention(), state.groups(), state.bulletinGroups(),
                retained(entries, state.retention()), state.history(), state.outgoing()));
        if (changed && eligible && snapshot.received().stream().anyMatch(row -> row.key().equals(key))) {
            incoming.accept(new AprsNotifications.Alert(AprsNotifications.Category.BULLETIN,
                    sender, bulletin.addressee(), bulletin.text(), time));
        }
    }

    void delete(Set<Key> keys) throws IOException {
        var state = snapshot;
        var entries = state.received().stream().filter(row -> keys != null && !keys.contains(row.key())).toList();
        save(new Snapshot(state.retention(), state.groups(), state.bulletinGroups(), entries, state.history(), state.outgoing()));
    }

    void configureBulletins(int days, String names) throws IOException {
        var state = snapshot;
        save(new Snapshot(retention(days), state.groups(), subscriptions(names),
                retained(state.received(), days), state.history(), state.outgoing()));
    }

    void expire() throws IOException {
        var state = snapshot;
        var entries = retained(state.received(), state.retention());
        if (entries.size() != state.received().size()) {
            save(new Snapshot(state.retention(), state.groups(), state.bulletinGroups(), entries, state.history(), state.outgoing()));
        }
    }

    private List<Received> retained(List<Received> entries, int days) {
        Instant cutoff = clock.instant().minus(Duration.ofDays(days));
        return entries.stream().filter(row -> !row.recent().isBefore(cutoff))
                .sorted(Comparator.comparing(Received::recent).reversed()).limit(MAX_RECEIVED).toList();
    }

    static String group(String value) {
        String name = AprsBroadcast.groupName(value);
        if (ServiceCatalog.reserved(name)) throw new IllegalArgumentException("This address is reserved for an APRS service");
        return name;
    }

    void configureGroup(String previous, String name, boolean enabled) throws IOException {
        var state = snapshot;
        var groups = new LinkedHashMap<>(state.groups());
        if (previous != null) groups.remove(previous);
        if (name != null && groups.putIfAbsent(name.equals(previous) ? name : group(name), enabled) != null) {
            throw new IllegalArgumentException("Group already exists");
        }
        if (groups.size() > Math.max(MAX_DEFINITIONS, state.groups().size())) throw new IllegalArgumentException("Group limit reached");
        save(new Snapshot(state.retention(), groups, state.bulletinGroups(), state.received(), state.history(), state.outgoing()));
    }

    void receiveGroup(Envelope envelope, Instant time) throws IOException {
        String to = envelope.addressee().toUpperCase(Locale.ROOT);
        if (!Boolean.TRUE.equals(snapshot.groups().get(to))) return;
        var text = AprsBroadcast.groupText(envelope);
        if (text == null) return;
        groupMessage(new GroupMessage(to, envelope.sender().toString(), text.text(), text.number(), time, false));
    }

    void groupMessage(GroupMessage entry) throws IOException {
        var state = snapshot;
        if (!entry.outgoing() && state.history().stream().anyMatch(row -> !row.outgoing()
                && row.group().equals(entry.group()) && row.sender().equals(entry.sender())
                && row.text().equals(entry.text()) && row.number().equals(entry.number())
                && Duration.between(row.time(), entry.time()).abs().compareTo(DUPLICATES) < 0)) return;
        var entries = new ArrayList<>(state.history());
        if (entries.size() >= MAX_HISTORY) entries.remove(0);
        entries.add(entry);
        save(new Snapshot(state.retention(), state.groups(), state.bulletinGroups(), state.received(), entries, state.outgoing()));
        if (!entry.outgoing()) incoming.accept(new AprsNotifications.Alert(AprsNotifications.Category.GROUP,
                entry.sender(), entry.group(), entry.text(), entry.time(), entry.number()));
    }

    void outgoing(String key, Outgoing entry) throws IOException {
        var state = snapshot;
        var entries = new LinkedHashMap<>(state.outgoing());
        if (entry == null) entries.remove(key);
        else {
            if (entries.entrySet().stream().anyMatch(row -> !row.getKey().equals(key)
                    && row.getValue().bulletin().addressee().equals(entry.bulletin().addressee()))) {
                throw new IllegalArgumentException("An outgoing bulletin already uses this address");
            }
            entries.put(key, entry);
        }
        if (entries.size() > MAX_DEFINITIONS) throw new IllegalArgumentException("Outgoing bulletin limit reached");
        save(new Snapshot(state.retention(), state.groups(), state.bulletinGroups(), state.received(), state.history(), entries));
    }

    private void save(Snapshot state) throws IOException {
        if (!writable) throw new IOException("APRS broadcast storage is unavailable");
        var p = new Properties();
        p.setProperty("format", "1");
        p.setProperty("defaultGroupsInitialized", "true");
        p.setProperty("retention", Integer.toString(state.retention()));
        p.setProperty("bulletinGroups", String.join(",", state.bulletinGroups()));
        p.setProperty("groups", Integer.toString(state.groups().size()));
        int i = 0;
        for (var group : state.groups().entrySet()) {
            String prefix = "groups." + i++ + ".";
            p.setProperty(prefix + "name", group.getKey());
            p.setProperty(prefix + "enabled", group.getValue().toString());
        }
        p.setProperty("received", Integer.toString(state.received().size()));
        i = 0;
        for (var row : state.received()) {
            String prefix = "received." + i++ + ".";
            writeBulletin(p, prefix, row.bulletin());
            p.setProperty(prefix + "sender", row.key().sender());
            p.setProperty(prefix + "first", row.first().toString());
            p.setProperty(prefix + "recent", row.recent().toString());
            p.setProperty(prefix + "unread", Boolean.toString(row.unread()));
            p.setProperty(prefix + "transports", String.join(",", row.transports()));
        }
        p.setProperty("history", Integer.toString(state.history().size()));
        i = 0;
        for (var row : state.history()) {
            String prefix = "history." + i++ + ".";
            p.setProperty(prefix + "group", row.group());
            p.setProperty(prefix + "sender", row.sender());
            p.setProperty(prefix + "text", row.text());
            p.setProperty(prefix + "number", row.number());
            p.setProperty(prefix + "time", row.time().toString());
            p.setProperty(prefix + "unread", Boolean.toString(row.unread()));
            p.setProperty(prefix + "outgoing", Boolean.toString(row.outgoing()));
        }
        p.setProperty("outgoing", Integer.toString(state.outgoing().size()));
        i = 0;
        for (var row : state.outgoing().entrySet()) {
            String prefix = "outgoing." + i++ + ".";
            var entry = row.getValue();
            writeBulletin(p, prefix, entry.bulletin());
            p.setProperty(prefix + "key", row.getKey());
            p.setProperty(prefix + "minutes", Integer.toString(entry.minutes()));
            p.setProperty(prefix + "last", entry.last() == null ? "" : entry.last().toString());
            p.setProperty(prefix + "status", entry.status());
        }
        AtomicFile.write(file, output -> p.store(output, "APRS broadcasts"));
        snapshot = state;
    }

    private static int retention(int days) {
        if (days < 1 || days > 365) throw new IllegalArgumentException("Retention must be 1–365 days");
        return days;
    }

    private static Set<String> subscriptions(String names) {
        var result = new LinkedHashSet<String>();
        for (String value : names.strip().split("[,\\s]+")) {
            if (value.isEmpty()) continue;
            String name = value.toUpperCase(Locale.ROOT);
            if (!name.matches("[A-Z0-9]{1,5}")) throw new IllegalArgumentException("Use bulletin group names of 1–5 letters or digits");
            result.add(name);
        }
        if (result.size() > MAX_DEFINITIONS) throw new IllegalArgumentException("Bulletin group limit reached");
        return result;
    }

    private static int count(Properties p, String key, int limit) throws IOException {
        int count = Integer.parseInt(p.getProperty(key));
        if (count < 0 || count > limit) throw new IOException("Invalid APRS broadcast count");
        return count;
    }

    private static Bulletin readBulletin(Properties p, String prefix) {
        return new Bulletin(AprsBroadcast.Kind.valueOf(p.getProperty(prefix + "kind")),
                p.getProperty(prefix + "id"), p.getProperty(prefix + "group"), p.getProperty(prefix + "text"));
    }

    private static void writeBulletin(Properties p, String prefix, Bulletin bulletin) {
        p.setProperty(prefix + "kind", bulletin.kind().name());
        p.setProperty(prefix + "id", bulletin.id());
        p.setProperty(prefix + "group", bulletin.group());
        p.setProperty(prefix + "text", bulletin.text());
    }
}
