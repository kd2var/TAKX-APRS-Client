package org.takx.aprs.plugin;

import java.util.concurrent.Executor;

/** One queued drain and one replaceable filter. Publications use the writer directly. */
final class FilterUpdates {
    private final Executor writer;
    private Runnable latest;
    private boolean pending;

    FilterUpdates(Executor writer) { this.writer = writer; }

    synchronized void clear() { latest = null; }

    synchronized void offer(Runnable update) {
        latest = update;
        if (!pending) {
            pending = true;
            writer.execute(this::drain);
        }
    }

    private void drain() {
        Runnable task;
        synchronized (this) {
            task = latest;
            latest = null;
            pending = false;
        }
        if (task != null) task.run();
    }
}
