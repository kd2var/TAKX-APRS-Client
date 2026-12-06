package org.takx.aprs.plugin;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executor;

import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.core.PositionBeacon.Coordinates;

/** One pending attempt across both entry points. Socket writes run outside the desktop thread. */
final class BeaconScheduler {
    interface Link {
        boolean ready();
        void submit(PositionBeacon beacon) throws IOException;
        default String unavailable() { return "RF transport disconnected"; }
        default String result() { return "Written to the TNC connection, with queue acceptance and RF unconfirmed"; }
    }

    enum Stage { IDLE, WAITING, GENERATED, SUBMITTED_UNCONFIRMED, FAILED }

    record State(Instant next, Instant lastSubmitted, Instant lastAttempt, Stage stage, String message) {}

    private static final Duration COOLDOWN = Duration.ofSeconds(5);
    private final Clock clock;
    private final Executor worker;
    private BeaconSettings settings = BeaconSettings.defaults();
    private Instant next;
    private Instant lastSubmitted;
    private Instant lastAttempt;
    private Instant lastFinished;
    private Stage stage = Stage.IDLE;
    private String message = "No beacon sent";
    private boolean pending;
    private long revision;
    private boolean closed;

    BeaconScheduler(Clock clock, Executor worker) {
        this.clock = clock;
        this.worker = worker;
    }

    synchronized void configure(BeaconSettings value) {
        if (!value.equals(settings)) {
            settings = value;
            revision++;
            next = value.automatic() ? clock.instant().plus(value.interval()) : null;
        }
    }

    synchronized State state() {
        return new State(next, lastSubmitted, lastAttempt, stage, message);
    }

    synchronized void tick(Coordinates position, Link link) {
        if (next != null && !clock.instant().isBefore(next)) {
            request(false, position, link);
        }
    }

    synchronized void sendNow(Coordinates position, Link link) {
        request(true, position, link);
    }

    synchronized void close() {
        closed = true;
        revision++;
        next = null;
    }

    private void request(boolean manual, Coordinates position, Link link) {
        Instant now = clock.instant();
        if (closed || pending || lastFinished != null && Duration.between(lastFinished, now).compareTo(COOLDOWN) < 0) {
            return;
        }
        if (position == null || link == null || !link.ready()) {
            String problem = position == null ? "TAK-X position unavailable" : link == null ? "RF transport disconnected" : link.unavailable();
            if (manual) {
                lastAttempt = now;
                update(Stage.FAILED, problem);
            } else {
                update(Stage.WAITING, problem + "; waiting for a current position and connection");
            }
            return;
        }
        lastAttempt = now;
        PositionBeacon frame;
        try {
            frame = PositionBeacon.encode(settings.content(), position);
        } catch (IllegalArgumentException failure) {
            update(Stage.FAILED, failure.getMessage());
            if (!manual) {
                next = now.plus(settings.interval());
            }
            return;
        }
        pending = true;
        long generation = revision;
        update(Stage.GENERATED, "Submitting beacon");
        try {
            worker.execute(() -> submit(link, frame, generation));
        } catch (java.util.concurrent.RejectedExecutionException failure) {
            pending = false;
            update(Stage.FAILED, "Beacon sender is unavailable");
        }
    }

    private void submit(Link link, PositionBeacon frame, long generation) {
        synchronized (this) {
            if (closed || generation != revision) {
                pending = false;
                update(Stage.IDLE, "Beacon canceled before submission");
                return;
            }
        }
        boolean success = false;
        String result;
        try {
            link.submit(frame);
            success = true;
            result = link.result();
        } catch (IOException | RuntimeException failure) {
            result = "Beacon submission failed: " + failure.getMessage();
        }
        synchronized (this) {
            pending = false;
            lastFinished = clock.instant();
            if (success) {
                lastSubmitted = lastFinished;
            }
            if (!closed && settings.automatic() && generation == revision) {
                // A manual send also defers the next automatic beacon to avoid a near-duplicate.
                next = lastFinished.plus(settings.interval());
            }
            update(success ? Stage.SUBMITTED_UNCONFIRMED : Stage.FAILED, result);
        }
    }

    private void update(Stage nextStage, String detail) {
        stage = nextStage;
        message = detail;
    }
}
