package org.takx.aprs.plugin;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ObjectSchedule {
    private record Slot(Instant due, java.time.Duration interval) {}

    private final Map<String, Slot> due = new LinkedHashMap<>();
    private Instant nextSlot = Instant.MIN;
    private long connection;
    private long revision;

    void reset() {
        revision++;
        due.clear();
        nextSlot = Instant.MIN;
        connection = 0;
    }

    void refresh(long connectedSession, Instant now, ObjectSettings settings,
                 List<PublishedObjects.Publication> publications) {
        if (!settings.automatic() || connectedSession == 0 || connectedSession != connection) {
            reset();
        }
        if (connectedSession == 0 || !settings.automatic()) {
            return;
        }
        connection = connectedSession;
        for (var publication : publications) {
            if (publication.active() && publication.automatic() && !due.containsKey(publication.packet().name())) {
                var interval = publication.intervalMinutes() == null ? settings.interval()
                        : java.time.Duration.ofMinutes(publication.intervalMinutes());
                due.put(publication.packet().name(), new Slot(now.plus(interval), interval));
            }
        }
    }

    void remove(String name) {
        if (due.remove(name) != null) {
            revision++;
        }
    }

    long revision() { return revision; }

    Instant next(String name) {
        var slot = due.get(name);
        if (slot == null) {
            return null;
        }
        return slot.due().isBefore(nextSlot) ? nextSlot : slot.due();
    }

    void submitted(String name, Instant time) {
        due.computeIfPresent(name, (ignored, slot) -> new Slot(time.plus(slot.interval()), slot.interval()));
    }

    String reserve(Instant now) {
        if (now.isBefore(nextSlot)) {
            return null;
        }
        var candidate = due.entrySet().stream().filter(entry -> !now.isBefore(entry.getValue().due()))
                .min(Comparator.comparing(entry -> entry.getValue().due())).orElse(null);
        if (candidate == null) {
            return null;
        }
        String name = candidate.getKey();
        var interval = candidate.getValue().interval();
        due.put(name, new Slot(now.plus(interval), interval));
        nextSlot = now.plusSeconds(15);
        return name;
    }
}
