package org.takx.aprs.plugin;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Runs optional desktop notification helpers independently of packet and Swing threads. */
final class LinuxDesktopNotifications implements AutoCloseable {
    record Notice(String title, String body, String action) {}

    @FunctionalInterface
    interface Launcher { Process start(List<String> arguments) throws IOException; }

    private record Request(Notice notice, BooleanSupplier enabled, Runnable activate, Consumer<String> feedback) {}
    private record Pending(Request request, Process process, boolean actions, long deadline) {}

    private static final int MAX_PROCESSES = 8;
    private final ArrayBlockingQueue<Request> queue = new ArrayBlockingQueue<>(16);
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
        var thread = new Thread(task, "aprs-desktop-notifications");
        thread.setDaemon(true);
        return thread;
    });
    private final List<Pending> active = new ArrayList<>();
    private final Launcher launcher;
    private final String unavailable;
    private boolean started;
    private volatile boolean closed;
    private Boolean actionsSupported;
    private long retryAfter;
    private String failure;

    LinuxDesktopNotifications() {
        this(System.getProperty("os.name", ""), GraphicsEnvironment.isHeadless(),
                LinuxDesktopNotifications::startHelper);
    }

    private static Process startHelper(List<String> arguments) throws IOException {
        var builder = new ProcessBuilder(arguments);
        builder.environment().put("LC_ALL", "C.UTF-8");
        builder.environment().remove("G_MESSAGES_DEBUG");
        var process = builder.start();
        try {
            process.getOutputStream().close();
            return process;
        } catch (IOException failure) {
            release(process);
            throw failure;
        }
    }

    LinuxDesktopNotifications(String os, boolean headless, Launcher launcher) {
        this.launcher = launcher;
        unavailable = !os.toLowerCase(Locale.ROOT).startsWith("linux") ? "Desktop notifications require Linux."
                : headless ? "Desktop notifications require a graphical session." : null;
    }

    synchronized void submit(Notice notice, BooleanSupplier enabled, Runnable activate, Consumer<String> feedback) {
        if (closed) return;
        if (unavailable != null) {
            feedback.accept(unavailable);
            return;
        }
        if (!queue.offer(new Request(notice, enabled, activate, feedback))) {
            feedback.accept("Desktop notification queue is busy. Try again shortly.");
            return;
        }
        if (!started) {
            started = true;
            worker.scheduleWithFixedDelay(this::tick, 0, 100, TimeUnit.MILLISECONDS);
        }
    }

    private void tick() {
        if (closed) return;
        long now = System.nanoTime();
        var iterator = active.iterator();
        while (iterator.hasNext()) {
            var pending = iterator.next();
            if (!pending.process().isAlive() || now - pending.deadline() >= 0) {
                iterator.remove();
                finish(pending);
            }
        }
        for (int i = 0; i < 16 && !closed && active.size() < MAX_PROCESSES; i++) {
            var request = queue.poll();
            if (request == null) break;
            if (request.enabled().getAsBoolean()) launch(request);
        }
    }

    private void launch(Request request) {
        if (failure != null && System.nanoTime() - retryAfter < 0) {
            request.feedback().accept(failure);
            return;
        }
        try {
            if (actionsSupported == null) actionsSupported = detectActions();
            boolean hasActionSlot = active.size() < MAX_PROCESSES - 2;
            boolean actions = actionsSupported && hasActionSlot && request.activate() != null;
            var process = launcher.start(command(request.notice(), actions));
            active.add(new Pending(request, process, actions,
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(actions ? 60 : 5)));
        } catch (IOException | SecurityException missing) {
            failed(request, "Desktop notifications unavailable. Check that notify-send is installed and executable.");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private boolean detectActions() throws IOException, InterruptedException {
        var help = launcher.start(List.of("notify-send", "--help"));
        try (var output = help.getInputStream(); var errors = help.getErrorStream()) {
            return help.waitFor(2, TimeUnit.SECONDS) && help.exitValue() == 0
                    && new String(output.readNBytes(8192), StandardCharsets.UTF_8).contains("--action");
        } finally {
            release(help);
        }
    }

    private void finish(Pending pending) {
        var process = pending.process();
        var request = pending.request();
        try (var output = process.getInputStream(); var errors = process.getErrorStream()) {
            if (process.isAlive()) {
                boolean reportedError = errors.available() > 0;
                release(process);
                if (pending.actions() && !reportedError) request.feedback().accept("Desktop notification action window expired.");
                else failed(request, "Desktop notification service did not respond.");
            } else if (process.exitValue() != 0) {
                String error = new String(errors.readNBytes(4096), StandardCharsets.UTF_8).strip();
                // libnotify reports failure even after successfully displaying this noninteractive fallback.
                if (pending.actions() && error.equals("Actions are not supported by this notifications server. Displaying non-interactively.")) {
                    failure = null;
                    actionsSupported = false;
                    request.feedback().accept("Desktop notification submitted. This desktop does not support actions.");
                } else {
                    failed(request, "Desktop notifications unavailable. Check the desktop session and notification service.");
                }
            } else {
                failure = null;
                String action = new String(output.readNBytes(32), StandardCharsets.UTF_8).strip();
                if (!closed && pending.actions() && request.enabled().getAsBoolean()
                        && (action.equals("default") || action.equals("open"))) request.activate().run();
                request.feedback().accept(pending.actions() ? "Desktop notification submitted."
                        : "Desktop notification submitted without an action.");
            }
        } catch (IOException unavailableOutput) {
            failed(request, "Could not read the desktop notification result.");
        }
    }

    private void failed(Request request, String message) {
        if (!message.equals(failure)) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.INFO, message);
        }
        failure = message;
        retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        request.feedback().accept(message);
    }

    static List<String> command(Notice notice, boolean actions) {
        var command = new ArrayList<>(List.of("notify-send", "-a", "TAK-X APRS Client",
                "-i", "mail-unread", "-u", "normal"));
        if (actions) {
            command.add("--action=default=" + notice.action());
            command.add("--action=open=" + notice.action());
        }
        command.add("--");
        command.add(notice.title());
        command.add(notice.body().replace("\\", "\\\\").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"));
        return command;
    }

    private static void release(Process process) {
        if (process.isAlive()) process.destroyForcibly();
        try (var out = process.getOutputStream(); var in = process.getInputStream();
             var error = process.getErrorStream()) {
            if (!process.waitFor(250, TimeUnit.MILLISECONDS))
                System.getLogger(LinuxDesktopNotifications.class.getName()).log(
                        System.Logger.Level.WARNING, "Desktop helper did not terminate");
        } catch (IOException ignored) {
            // Child may already have closed its pipes.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    boolean awaitStop(long deadline) throws InterruptedException {
        return PluginSession.await("desktop notifications", worker, deadline);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        queue.clear();
        if (started) worker.execute(() -> {
            for (var pending : active) release(pending.process());
            active.clear();
        });
        worker.shutdown();
    }
}
