package org.takx.aprs.plugin;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Schedules exist only for the current session and are anchored to the current RF connection. */
final class BulletinSchedule {
    private static final Duration SPACING = Duration.ofMinutes(1);
    private final Map<String, Instant> due = new LinkedHashMap<>();
    private volatile java.util.Set<String> active = java.util.Set.of();
    private Instant nextSlot = Instant.MIN;
    private Object connection;
    private long generation;

    java.util.Set<String> active() { return active; }

    void start(String key, int minutes, Instant now) {
        due.put(key, after(minutes, now));
        active = java.util.Set.copyOf(due.keySet());
    }

    void stop(String key) {
        due.remove(key);
        active = java.util.Set.copyOf(due.keySet());
    }

    void stopAll() {
        due.clear();
        active = java.util.Set.of();
    }

    void connection(Object current, long session, Map<String, BroadcastStore.Outgoing> outgoing, Instant now) {
        if (current != connection || session != generation) {
            connection = current;
            generation = session;
            due.replaceAll((key, ignored) -> after(outgoing.get(key).minutes(), now));
        }
    }

    String next(Object current, long session, Map<String, BroadcastStore.Outgoing> outgoing, Instant now) {
        connection(current, session, outgoing, now);
        if (current == null || now.isBefore(nextSlot)) return null;
        // Wall clock jumps and reconnections cannot create a backlog of missed intervals.
        var key = due.entrySet().stream().filter(entry -> !now.isBefore(entry.getValue()))
                .min(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
        if (key != null) {
            sent(key, outgoing.get(key).minutes(), now);
        }
        return key;
    }

    void sent(String key, int minutes, Instant now) {
        nextSlot = now.plus(SPACING);
        due.computeIfPresent(key, (ignored, previous) -> after(minutes, now));
    }

    private static Instant after(int minutes, Instant now) {
        return now.plus(Duration.ofMinutes(minutes));
    }
}
