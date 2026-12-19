package org.takx.aprs.plugin;

import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.AprsNotifications.Category.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class DesktopNotificationTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static final Clock CLOCK = Clock.fixed(START, ZoneOffset.UTC);
    private static final BeaconSettings BEACON = new BeaconSettings("N1OWN", 15, false, 600,
            '/', '>', null, "", "APZTKX", "WIDE1-1");
    private static final LinuxDesktopNotifications.Notice PREVIEW =
            new LinuxDesktopNotifications.Notice("Test", "Sample", "Open Message");

    @Test public void commandTreatsReceivedContentAsLiteralArguments() {
        String arbitrary = "--action=default=x $(touch example) <b>text</b> & \"quoted\"";
        var alert = new AprsNotifications.Alert(PERSONAL, "WHOIS", "N1OWN-15", arbitrary, START);
        assertEquals(List.of("notify-send", "-a", "TAK-X APRS Client", "-i", "mail-unread", "-u", "normal",
                "--action=default=Open Message", "--action=open=Open Message", "--",
                "New APRS message from WHOIS", "--action=default=x $(touch example) &lt;b&gt;text&lt;/b&gt; &amp; \"quoted\""),
                LinuxDesktopNotifications.command(alert.desktopNotice(), true));
        assertEquals("APRS group CQ message from N0PEER", new AprsNotifications.Alert(
                GROUP, "N0PEER", "CQ", "Text", START).desktopNotice().title());
        assertEquals("APRS bulletin for WX from N0PEER", new AprsNotifications.Alert(
                BULLETIN, "N0PEER", "BLN1WX", "Text", START).desktopNotice().title());
        assertEquals("APRS announcement from N0PEER", new AprsNotifications.Alert(
                BULLETIN, "N0PEER", "BLNA", "Text", START).desktopNotice().title());
    }

    @Test public void legacyPreferencesKeepSoundAndPopupAndDefaultOnlyPersonalDesktop() throws Exception {
        var file = folder.newFile().toPath();
        Files.writeString(file, "PERSONAL.sound=false\nPERSONAL.popup=true\nGROUP.sound=true\nBULLETIN.popup=true\n");
        try (var notifications = new AprsNotifications(file)) {
            notifications.restore();
            assertEquals(new AprsNotifications.Options(false, true, true), notifications.options(PERSONAL));
            assertEquals(new AprsNotifications.Options(true, false, false), notifications.options(GROUP));
            assertEquals(new AprsNotifications.Options(false, true, false), notifications.options(BULLETIN));
        }
    }

    @Test public void acceptedTrafficOnlyAndNoReplayAcrossRestart() throws Exception {
        var path = folder.getRoot().toPath();
        BEACON.save(path.resolve("beacon.properties"));
        var launches = new LinkedBlockingQueue<List<String>>();
        for (int pass = 0; pass < 2; pass++) {
            var backend = new LinuxDesktopNotifications("Linux", false, args -> {
                if (args.contains("--help")) return new StubProcess("", 0, false);
                launches.add(args);
                return new StubProcess("", 0, false);
            });
            var notifications = new AprsNotifications(path.resolve("notifications.properties"), () -> {}, backend);
            if (pass == 0) notifications.configure(Map.of(PERSONAL, new AprsNotifications.Options(false, false, true),
                    GROUP, new AprsNotifications.Options(false, false, true),
                    BULLETIN, new AprsNotifications.Options(false, false, true)));
            try (var session = new PluginSession(path, CLOCK, notifications)) {
                session.start();
                session.broadcastAction(() -> "").get(5, TimeUnit.SECONDS);
                if (pass == 0) {
                    var bot = packet(START, "}FIND>APRS,TCPIP,IGATE*::N1OWN-15 :KD2VAR-9 heard 8m ago{4");
                    session.messages().receiveInternet(bot, BEACON.content());
                    session.receive(1, bot);
                    session.receive(1, packet(START, ":N1OWN-15 :ack4"));
                    session.receive(1, packet(START, "}N1OWN-15>APRS,TCPIP,IGATE*::N1OWN-15 :Own echo"));
                    session.receive(1, packet(START, ":CQ       :Group text"));
                    session.receive(1, packet(START, ":CQ       :Group text"));
                    session.receive(1, packet(START, ":OTHER    :Unsubscribed"));
                    session.receive(1, packet(START, ":BLN1     :Bulletin text"));
                    session.receive(1, packet(START, ":BLN1     :Bulletin text"));
                    session.receive(1, packet(START, ":BLN1     :Changed bulletin"));
                    session.receive(1, packet(START, ":BLN2WX   :Unsubscribed bulletin"));
                    var titles = new java.util.ArrayList<String>();
                    for (int i = 0; i < 4; i++) {
                        var command = launches.poll(3, TimeUnit.SECONDS);
                        assertNotNull(command);
                        titles.add(command.get(command.indexOf("--") + 1));
                        assertFalse(command.stream().anyMatch(arg -> arg.startsWith("--action")));
                    }
                    assertEquals(List.of("New APRS message from FIND", "APRS group CQ message from N0CALL-9",
                            "APRS bulletin from N0CALL-9", "APRS bulletin from N0CALL-9"), titles);
                }
                assertNull(launches.poll(250, TimeUnit.MILLISECONDS));
                assertEquals(2, session.unreadMessages());
                assertEquals(1, session.unreadBulletins());
                notifications.showPending(alert -> fail("Native popups are disabled"));
            }
        }
    }

    @Test public void previewUsesDesktopPipelineAndDoesNotWriteHistory() throws Exception {
        var path = folder.getRoot().toPath();
        var sent = new LinkedBlockingQueue<List<String>>();
        var backend = new LinuxDesktopNotifications("Linux", false, args -> {
            if (args.contains("--help")) return new StubProcess("--action", 0, false);
            sent.add(args);
            return new StubProcess("default\n", 0, false);
        });
        var notifications = new AprsNotifications(path.resolve("notifications.properties"), () -> {}, backend);
        try (var session = new PluginSession(path, CLOCK, notifications)) {
            session.start();
            var panel = new java.util.concurrent.atomic.AtomicReference<Container>();
            SwingUtilities.invokeAndWait(() -> {
                panel.set(notifications.settingsPanel());
                var button = find(panel.get(), JButton.class, item -> item.getText().equals("Test Desktop Notification"));
                button.doClick(0);
            });
            var command = sent.poll(3, TimeUnit.SECONDS);
            assertNotNull(command);
            assertTrue(command.contains("TAK-X APRS Client test notification"));
            for (int i = 0; i < 30; i++) {
                var found = new java.util.concurrent.atomic.AtomicBoolean();
                SwingUtilities.invokeAndWait(() -> found.set(find(panel.get(), JLabel.class,
                        item -> item.getText().equals("Desktop notification action received.")) != null));
                if (found.get()) break;
                if (i == 29) fail("Preview action did not reach the settings panel");
                Thread.sleep(50);
            }
            assertTrue(session.messages().history().isEmpty());
            assertEquals(0, session.unreadMessages());
            assertEquals(0, session.unreadBulletins());
        }
    }

    @Test public void unsupportedPlatformMissingUtilityAndUnavailableServiceReportFeedback() throws Exception {
        assertFailure(new LinuxDesktopNotifications("Windows 11", false, args -> {
            fail("Should not spawn on Windows");
            return null;
        }), "require Linux");
        assertFailure(new LinuxDesktopNotifications("Linux", true, args -> {
            fail("Should not spawn in headless mode");
            return null;
        }), "graphical session");
        assertFailure(new LinuxDesktopNotifications("Linux", false, args -> {
            throw new IOException("Not found");
        }), "notify-send");
        assertFailure(new LinuxDesktopNotifications("Linux", false, args -> args.contains("--help")
                ? new StubProcess("--action", 0, false) : new StubProcess("", 1, false)), "notification service");
    }

    @Test public void desktopWithoutActionCapabilityStillReceivesNotifications() throws Exception {
        var commands = new LinkedBlockingQueue<List<String>>();
        var feedback = new LinkedBlockingQueue<String>();
        try (var backend = new LinuxDesktopNotifications("Linux", false, args -> {
            if (args.contains("--help")) return new StubProcess("--action", 0, false);
            commands.add(args);
            return args.stream().anyMatch(arg -> arg.startsWith("--action"))
                    ? new StubProcess("", "Actions are not supported by this notifications server. Displaying non-interactively.", 1, false)
                    : new StubProcess("", 0, false);
        })) {
            backend.submit(PREVIEW, () -> true, () -> fail("Passive daemon activated an action"), feedback::add);
            assertEquals("Desktop notification submitted. This desktop does not support actions.",
                    feedback.poll(3, TimeUnit.SECONDS));
            assertNotNull(commands.poll(3, TimeUnit.SECONDS));
            backend.submit(PREVIEW, () -> true, () -> fail("Noninteractive notification activated"), feedback::add);
            assertEquals("Desktop notification submitted without an action.", feedback.poll(3, TimeUnit.SECONDS));
            var second = commands.poll(3, TimeUnit.SECONDS);
            assertNotNull(second);
            assertFalse(second.stream().anyMatch(arg -> arg.startsWith("--action")));
        }
    }

    @Test public void groupAndBulletinDesktopSettingsDoNotFollowPersonalOrNativePopup() throws Exception {
        var path = folder.getRoot().toPath();
        var launched = new LinkedBlockingQueue<List<String>>();
        try (var notifications = new AprsNotifications(path.resolve("notifications.properties"), () -> {},
                new LinuxDesktopNotifications("Linux", false, args -> {
                    if (args.contains("--help")) return new StubProcess("--action", 0, false);
                    launched.add(args);
                    return new StubProcess("", 0, false);
                }))) {
            notifications.configure(Map.of(PERSONAL, new AprsNotifications.Options(false, true, false),
                    GROUP, new AprsNotifications.Options(false, false, true),
                    BULLETIN, new AprsNotifications.Options(false, true, false)));
            notifications.accepted(new AprsNotifications.Alert(PERSONAL, "WHOIS", "N1OWN-15", "Hello", START));
            notifications.accepted(new AprsNotifications.Alert(GROUP, "N0PEER", "CQ", "Group text", START));
            notifications.accepted(new AprsNotifications.Alert(BULLETIN, "N0PEER", "BLN1", "Bulletin", START));
            var command = launched.poll(3, TimeUnit.SECONDS);
            assertNotNull(command);
            assertTrue(command.contains("Group text"));
            assertNull(launched.poll(250, TimeUnit.MILLISECONDS));
            var popups = new java.util.ArrayList<AprsNotifications.Category>();
            notifications.showPending(alert -> popups.add(alert.category()));
            assertEquals(List.of(PERSONAL, BULLETIN), popups);
            notifications.activateDesktopActions(alert -> fail("Dismissal activated a conversation"));
        }
    }

    @Test public void boundedProcessesDispatchOnlyExplicitActionsAndAreKilledOnClose() throws Exception {
        var processes = new LinkedBlockingQueue<StubProcess>();
        var activated = new LinkedBlockingQueue<Integer>();
        var launcherEntered = new CountDownLatch(1);
        var backend = new LinuxDesktopNotifications("Linux", false, args -> {
            if (args.contains("--help")) return new StubProcess("--action", 0, false);
            launcherEntered.countDown();
            var process = new StubProcess("default\n", 0, true);
            processes.add(process);
            return process;
        });
        try (backend) {
            for (int i = 0; i < 100; i++) {
                int id = i;
                backend.submit(PREVIEW, () -> true, () -> activated.add(id), ignored -> {});
            }
            assertTrue(launcherEntered.await(3, TimeUnit.SECONDS));
            var active = new java.util.ArrayList<StubProcess>();
            for (int i = 0; i < 8; i++) {
                var process = processes.poll(3, TimeUnit.SECONDS);
                assertNotNull(process);
                active.add(process);
            }
            assertNull(processes.poll(250, TimeUnit.MILLISECONDS));
            assertNull(activated.poll(100, TimeUnit.MILLISECONDS));
            active.get(1).destroy();
            assertEquals(Integer.valueOf(1), activated.poll(3, TimeUnit.SECONDS));
            backend.close();
            for (var process : active) assertTrue(process.exited.await(3, TimeUnit.SECONDS));
            assertTrue(backend.awaitStop(System.nanoTime() + TimeUnit.SECONDS.toNanos(3)));
            assertTrue(activated.isEmpty());
        }
    }

    @Test public void minimizedAndClippedViewsAreNotReadAndMessageCountsRemainVisible() throws Exception {
        var area = new Rectangle(1, 1, 300, 200);
        assertTrue(AprsNotifications.viewable(true, area, true, false));
        assertFalse(AprsNotifications.viewable(false, area, true, false));
        assertFalse(AprsNotifications.viewable(true, new Rectangle(), true, false));
        assertFalse(AprsNotifications.viewable(true, area, true, true));
        assertFalse(AprsNotifications.viewable(true, area, false, false));

        var path = folder.getRoot().toPath();
        BEACON.save(path.resolve("beacon.properties"));
        try (var session = new PluginSession(path, CLOCK)) {
            session.start();
            session.broadcastAction(() -> "").get(5, TimeUnit.SECONDS);
            session.receive(1, packet(START, ":N1OWN-15 :New inbound text"));
            session.receive(1, packet(START, ":CQ       :New group text"));
            session.receive(1, packet(START, ":BLN1     :New bulletin"));
            session.broadcastAction(() -> "").get(5, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> {
                var messages = new AprsMessagesPanel(session, () -> {});
                assertNotNull(find(messages, JLabel.class, item -> item.getText().equals("Unread messages · Personal 1 · Groups 1")));
                assertTrue(messages.openReceived(new AprsNotifications.Alert(
                        PERSONAL, "N0CALL-9", "N1OWN-15", "New inbound text", START)));
                assertNotNull(find(messages, javax.swing.JTextArea.class, item -> item.getText().contains("New inbound text")));
                assertTrue(messages.openReceived(new AprsNotifications.Alert(
                        GROUP, "N0CALL-9", "CQ", "New group text", START, "")));
                assertNotNull(find(messages, javax.swing.JTextArea.class, item -> item.getText().contains("New group text")));
                var bulletins = new BulletinsPanel(session);
                assertTrue(bulletins.openReceived(new AprsNotifications.Alert(
                        BULLETIN, "N0CALL-9", "BLN1", "New bulletin", START)));
                assertFalse(messages.openReceived(new AprsNotifications.Alert(
                        PERSONAL, "N0CALL-9", "N1OWN-15", "Expired text", START)));
                assertFalse(bulletins.openReceived(new AprsNotifications.Alert(
                        BULLETIN, "N0CALL-9", "BLN1", "Old bulletin", START)));
                messages.refresh();
                bulletins.refresh();
                assertEquals(2, session.unreadMessages());
                assertEquals(1, session.unreadBulletins());
                var mark = find(messages, JButton.class, item -> item.getText().equals("Mark All Messages Read"));
                mark.doClick(0);
            });
            for (int i = 0; i < 60 && session.unreadMessages() > 0; i++) Thread.sleep(50);
            assertEquals(0, session.unreadMessages());
            assertEquals(1, session.unreadBulletins());
        }
    }

    private static void assertFailure(LinuxDesktopNotifications backend, String expected) throws Exception {
        try (backend) {
            var feedback = new LinkedBlockingQueue<String>();
            backend.submit(PREVIEW, () -> true, () -> fail("No action expected"), feedback::add);
            var result = feedback.poll(3, TimeUnit.SECONDS);
            assertNotNull(result);
            assertTrue(result, result.contains(expected));
        }
    }

    private static <T extends Component> T find(Container root, Class<T> type, java.util.function.Predicate<T> predicate) {
        var queue = new ArrayDeque<Component>();
        queue.add(root);
        while (!queue.isEmpty()) {
            var item = queue.removeFirst();
            if (type.isInstance(item) && predicate.test(type.cast(item))) return type.cast(item);
            if (item instanceof Container container) queue.addAll(List.of(container.getComponents()));
        }
        return null;
    }

    private static final class StubProcess extends Process {
        private final InputStream output;
        private final InputStream errors;
        private final int status;
        final CountDownLatch exited = new CountDownLatch(1);

        StubProcess(String stdout, int status, boolean alive) {
            this(stdout, "", status, alive);
        }

        StubProcess(String stdout, String stderr, int status, boolean alive) {
            this.output = new ByteArrayInputStream(stdout.getBytes(StandardCharsets.UTF_8));
            this.errors = new ByteArrayInputStream(stderr.getBytes(StandardCharsets.UTF_8));
            this.status = status;
            if (!alive) exited.countDown();
        }

        @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        @Override public InputStream getInputStream() { return output; }
        @Override public InputStream getErrorStream() { return errors; }
        @Override public int waitFor() throws InterruptedException { exited.await(); return status; }
        @Override public boolean waitFor(long time, TimeUnit unit) throws InterruptedException { return exited.await(time, unit); }
        @Override public int exitValue() {
            if (isAlive()) throw new IllegalThreadStateException();
            return status;
        }
        @Override public boolean isAlive() { return exited.getCount() != 0; }
        @Override public void destroy() { exited.countDown(); }
    }
}
