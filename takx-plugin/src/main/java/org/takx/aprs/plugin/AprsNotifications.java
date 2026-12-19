package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;

final class AprsNotifications implements AutoCloseable {
    enum Category {
        PERSONAL("Personal messages"), GROUP("Native group messages"), BULLETIN("Bulletins and announcements");

        final String label;

        Category(String label) { this.label = label; }
    }

    record Alert(Category category, String sender, String address, String text, java.time.Instant time, String number) {
        Alert(Category category, String sender, String address, String text, java.time.Instant time) {
            this(category, sender, address, text, time, null);
        }

        LinuxDesktopNotifications.Notice desktopNotice() {
            String title = switch (category) {
                case PERSONAL -> "New APRS message from " + sender;
                case GROUP -> "APRS group " + address + " message from " + sender;
                case BULLETIN -> "APRS " + (Character.isLetter(address.charAt(3)) ? "announcement"
                        : address.length() > 4 ? "bulletin for " + address.substring(4) : "bulletin") + " from " + sender;
            };
            String action = switch (category) {
                case PERSONAL -> "Open Message";
                case GROUP -> "Open Group Message";
                case BULLETIN -> "Open Bulletin";
            };
            return new LinuxDesktopNotifications.Notice(title, text, action);
        }

        String preview() {
            String type = switch (category) {
                case PERSONAL -> "APRS message";
                case GROUP -> "APRS group " + address;
                case BULLETIN -> "APRS " + (Character.isLetter(address.charAt(3)) ? "announcement "
                        : address.length() > 4 ? "bulletin group " + address.substring(4) + " " : "bulletin ") + address;
            };
            return type + " · " + sender + " · " + text;
        }
    }

    record Options(boolean sound, boolean popup, boolean desktop) {}

    static String label(String name, long count) {
        return count == 0 ? name : name + " (" + count + ")";
    }

    static boolean viewed(javax.swing.JComponent component) {
        var window = javax.swing.SwingUtilities.getWindowAncestor(component);
        return viewable(component.isShowing(), component.getVisibleRect(), window != null && window.isFocused(),
                window instanceof java.awt.Frame frame && (frame.getExtendedState() & java.awt.Frame.ICONIFIED) != 0);
    }

    static boolean viewable(boolean showing, java.awt.Rectangle bounds, boolean focused, boolean minimized) {
        return showing && focused && !minimized && !bounds.isEmpty();
    }

    private final Path file;
    private final LinuxDesktopNotifications desktop;
    private final ArrayBlockingQueue<Alert> desktopActions = new ArrayBlockingQueue<>(16);
    private final ArrayBlockingQueue<Alert> popups = new ArrayBlockingQueue<>(32);
    private final ThreadPoolExecutor audio = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), task -> {
                var thread = new Thread(task, "aprs-notification-audio");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.DiscardPolicy());
    private final Runnable sound;
    private volatile Map<Category, Options> options = defaults();
    private volatile boolean closed;

    AprsNotifications(Path file) {
        this(file, null, new LinuxDesktopNotifications());
    }

    AprsNotifications(Path file, Runnable sound, LinuxDesktopNotifications desktop) {
        this.desktop = desktop;
        this.file = file;
        this.sound = sound == null ? this::playTone : sound;
    }

    private static Map<Category, Options> defaults() {
        return Map.of(Category.PERSONAL, new Options(true, false, true),
                Category.GROUP, new Options(false, false, false), Category.BULLETIN, new Options(false, false, false));
    }

    void restore() throws IOException {
        if (Files.notExists(file)) return;
        var properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Invalid APRS notification preferences", malformed);
        }
        var loaded = new EnumMap<Category, Options>(Category.class);
        defaults().forEach((category, fallback) -> loaded.put(category, new Options(
                Boolean.parseBoolean(properties.getProperty(category.name() + ".sound", Boolean.toString(fallback.sound()))),
                Boolean.parseBoolean(properties.getProperty(category.name() + ".popup", "false")),
                Boolean.parseBoolean(properties.getProperty(category.name() + ".desktop", Boolean.toString(fallback.desktop()))))));
        options = Map.copyOf(loaded);
    }

    Options options(Category category) { return options.get(category); }

    void configure(Map<Category, Options> next) throws IOException {
        var properties = new Properties();
        next.forEach((category, value) -> {
            properties.setProperty(category.name() + ".sound", Boolean.toString(value.sound()));
            properties.setProperty(category.name() + ".popup", Boolean.toString(value.popup()));
            properties.setProperty(category.name() + ".desktop", Boolean.toString(value.desktop()));
        });
        AtomicFile.write(file, output -> properties.store(output, "APRS notifications"));
        options = Map.copyOf(next);
    }

    void accepted(Alert alert) {
        if (closed) return;
        var current = options(alert.category());
        if (current.sound()) audio.execute(() -> {
            if (!closed && options(alert.category()).sound()) sound.run();
        });
        if (current.popup()) popups.offer(alert);
        if (current.desktop()) desktop.submit(alert.desktopNotice(),
                () -> !closed && options(alert.category()).desktop(), () -> desktopActions.offer(alert), result -> {});
    }

    void activateDesktopActions(Consumer<Alert> activate) {
        for (int i = 0; i < 4; i++) {
            var alert = desktopActions.poll();
            if (alert == null) return;
            if (!closed && options(alert.category()).desktop()) activate.accept(alert);
        }
    }

    void showPending(Consumer<Alert> display) {
        for (int i = 0; i < 4; i++) {
            var alert = popups.poll();
            if (alert == null) return;
            if (!closed && options(alert.category()).popup()) display.accept(alert);
        }
    }

    JPanel settingsPanel() {
        var panel = new JPanel(new BorderLayout());
        var form = new JPanel(new GridLayout(0, 4, 8, 4));
        form.add(new JLabel("Incoming traffic"));
        form.add(new JLabel("Sound"));
        form.add(new JLabel("TAK-X popup"));
        form.add(new JLabel("Linux desktop"));
        var desktops = new EnumMap<Category, JCheckBox>(Category.class);
        var sounds = new EnumMap<Category, JCheckBox>(Category.class);
        var natives = new EnumMap<Category, JCheckBox>(Category.class);
        for (var category : Category.values()) {
            var current = options(category);
            var soundBox = new JCheckBox("", current.sound());
            var popupBox = new JCheckBox("", current.popup());
            soundBox.getAccessibleContext().setAccessibleName(category.label + " sound");
            popupBox.getAccessibleContext().setAccessibleName(category.label + " TAK-X popup");
            var desktopBox = new JCheckBox("", current.desktop());
            desktopBox.getAccessibleContext().setAccessibleName(category.label + " Linux desktop");
            desktops.put(category, desktopBox);
            sounds.put(category, soundBox);
            natives.put(category, popupBox);
            form.add(new JLabel(category.label));
            form.add(soundBox);
            form.add(popupBox);
            form.add(desktopBox);
        }
        var status = new JLabel("TAK-X popups follow the global preference.");
        var actions = BroadcastUi.row();
        var save = new JButton("Save Notifications");
        save.addActionListener(event -> {
            var next = new EnumMap<Category, Options>(Category.class);
            for (var category : Category.values()) {
                next.put(category, new Options(sounds.get(category).isSelected(), natives.get(category).isSelected(), desktops.get(category).isSelected()));
            }
            try {
                configure(next);
                status.setText("Notification settings saved.");
            } catch (IOException failure) {
                status.setText("Could not save notification settings.");
            }
        });
        actions.add(save);
        BroadcastUi.button(actions, "Test Sound", () -> audio.execute(sound));
        var test = new JButton("Test Desktop Notification");
        test.addActionListener(event -> {
            test.setEnabled(false);
            status.setText("Submitting desktop notification…");
            desktop.submit(new LinuxDesktopNotifications.Notice("TAK-X APRS Client test notification",
                    "Desktop notifications are independent of TAK-X popups. Click to test the action.", "Test Action"),
                    () -> !closed, () -> java.awt.EventQueue.invokeLater(() -> {
                        if (!closed) status.setText("Desktop notification action received.");
                    }), result -> java.awt.EventQueue.invokeLater(() -> {
                        if (closed) return;
                        if (!"Desktop notification action received.".equals(status.getText())) status.setText(result);
                        test.setEnabled(true);
                    }));
        });
        actions.add(test);
        var content = new JPanel(new BorderLayout(4, 8));
        content.add(form, BorderLayout.NORTH);
        content.add(actions, BorderLayout.CENTER);
        content.add(status, BorderLayout.SOUTH);
        panel.add(content, BorderLayout.NORTH);
        return panel;
    }

    private volatile javax.sound.sampled.SourceDataLine playing;

    private void playTone() {
        var format = new AudioFormat(16_000, 16, 1, true, false);
        var pcm = new byte[3_840];
        int samples = pcm.length / 2;
        for (int i = 0; i < samples; i++) {
            double envelope = Math.sin(Math.PI * i / samples);
            int sample = (int) (3500 * envelope * Math.sin(2 * Math.PI * 740 * i / format.getSampleRate()));
            pcm[2 * i] = (byte) sample;
            pcm[2 * i + 1] = (byte) (sample >> 8);
        }
        try (var line = AudioSystem.getSourceDataLine(format)) {
            line.open(format);
            playing = line;
            if (closed) return;
            line.start();
            line.write(pcm, 0, pcm.length);
            line.drain();
        } catch (javax.sound.sampled.LineUnavailableException | RuntimeException unavailable) {
            // A missing mixer or busy audio device leaves unread indicators functional.
        } finally {
            playing = null;
        }
    }

    @Override public void close() {
        closed = true;
        popups.clear();
        audio.shutdownNow();
        desktopActions.clear();
        desktop.close();
        var line = playing;
        if (line != null) {
            try {
                line.close();
            } catch (RuntimeException failure) {
                System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                        "Could not stop APRS audio", failure);
            }
        }
    }

    boolean awaitStop(long deadline) throws InterruptedException {
        return PluginSession.await("audio", audio, deadline) & desktop.awaitStop(deadline);
    }
}
