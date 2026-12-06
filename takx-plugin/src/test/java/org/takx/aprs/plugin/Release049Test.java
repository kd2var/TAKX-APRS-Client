package org.takx.aprs.plugin;

import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;

import javax.swing.JMenuItem;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.KeyStroke;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.PositionBeacon.Coordinates;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class Release049Test {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final BeaconSettings BEACON = new BeaconSettings("N1OWN", 15, false, 600,
            '/', '-', null, "", "APZTKX", "WIDE1-1,WIDE2-1");
    private static final org.takx.aprs.core.Ax25Decoder.Address PEER = AprsMessage.stationAddress("N0CALL-9");

    @Test
    public void directAndGatedResponsesRequireExactSenderRecipientAndNumber() throws Exception {
        var service = new MessageService(folder.getRoot().toPath().resolve("messages.bin"), new MutableClock());
        var route = BEACON.content();
        for (int i = 1; i <= 10; i++) {
            service.queue(route, PEER, "Request " + i);
            service.tick(route, new MessageService.Link() {
                @Override public boolean ready() { return true; }
                @Override public boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit) {
                    return maySubmit.getAsBoolean();
                }
            });
        }
        assertTrue(service.receive(packet(START, ":N1OWN-14 :ack10"), route).contains("addressee"));
        assertTrue(service.receive(packet(START, ":N1OWN-15 :ack99"), route).contains("number"));
        assertTrue(service.receive(packet(START, "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :ack10"),
                route).contains("sender and recipient"));
        service.receive(packet(START, ":N1OWN-15 :Automatic weather report"), route);
        assertEquals(MessageService.Status.WAITING_FOR_ACK, service.history().get(9).status());
        assertTrue(service.receive(packet(START, "}N0CALL-9>APRS,TCPIP,IGATE*::N1OWN-15 :ack10}09\r"),
                route).contains("ACKNOWLEDGED"));
        assertEquals(MessageService.Status.WAITING_FOR_ACK, service.history().get(8).status());
        assertTrue(service.receive(packet(START, ":N1OWN-15 :rej9"), route).contains("REJECTED"));
        assertEquals(MessageService.Status.ACKNOWLEDGED, service.history().get(9).status());
        assertEquals(MessageService.Status.REJECTED, service.history().get(8).status());
        assertEquals(11, service.history().size());
    }

    @Test
    public void anUnsuppliedSocketWriteCannotAcknowledgeAQueuedMessageAndFastResponseCan() throws Exception {
        var service = new MessageService(folder.getRoot().toPath().resolve("messages.bin"), new MutableClock());
        var route = BEACON.content();
        var response = packet(START, ":N1OWN-15 :ack1");
        service.queue(route, PEER, "Request");
        service.tick(route, new MessageService.Link() {
            @Override public boolean ready() { return true; }

            @Override public boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit) throws java.io.IOException {
                assertTrue(service.receive(response, route).contains("has not been submitted"));
                assertTrue(maySubmit.getAsBoolean());
                assertTrue(service.receive(response, route).contains("ACKNOWLEDGED"));
                return true;
            }
        });
        assertEquals(MessageService.Status.ACKNOWLEDGED, service.history().get(0).status());
    }

    @Test
    public void stationRetentionAndVisibilityApplyToReceivedObjectsAcrossRestart() throws Exception {
        var dir = folder.getRoot().toPath();
        var clock = new MutableClock();
        var remote = packet(START, ";TRAIL    *010000z4903.50N/07201.75W>Trail");
        try (var session = new PluginSession(dir, clock)) {
            session.start();
            session.configureStations(settings(false, true));
            session.receive(1, remote);
            clock.time = START.plusSeconds(61);
            assertTrue(session.staleEntity(session.entities().get(0)));
            assertEquals(1, session.mapEntities().size());
            assertTrue(session.allPublishedObjects().isEmpty());
            session.configureStations(settings(true, true));
            assertTrue(session.mapEntities().isEmpty());
        }
        try (var restored = new PluginSession(dir, clock)) {
            restored.start();
            assertEquals(START, restored.entities().get(0).packet().receivedAt());
            assertTrue(restored.staleEntity(restored.entities().get(0)));
            assertTrue(restored.mapEntities().isEmpty());
            restored.configureStations(settings(true, false));
            assertTrue(restored.entities().isEmpty());
            clock.time = START.plusSeconds(90);
            restored.receive(1, org.takx.aprs.receive.AprsReceiver.decode(clock.time, remote.radioPort(), remote.rawAx25()));
            assertFalse(restored.staleEntity(restored.entities().get(0)));
            assertEquals(clock.time, restored.entities().get(0).packet().receivedAt());
            clock.time = START.plusSeconds(211);
            assertTrue(restored.entities().isEmpty());
            assertTrue(restored.mapEntities().isEmpty());
        }
    }

    @Test
    public void localDeleteAndOfflineKillAreDistinctAndSurviveRestart() throws Exception {
        var dir = folder.getRoot().toPath();
        BEACON.save(dir.resolve("beacon.properties"));
        var first = published("TRAIL");
        var second = published("AID");
        var clock = new MutableClock();
        var file = dir.resolve("published-objects.properties");
        var seed = new PublishedObjects(file);
        seed.record(first, true, START);
        seed.record(second, true, START);
        seed.setAutomatic(seed.find(BEACON.content().source(), first.name()), true);
        try (var session = new PluginSession(dir, clock)) {
            session.start();
            var current = session.publishedObjects().stream().filter(p -> p.packet().name().equals("TRAIL")).findFirst().orElseThrow();
            session.setObjectInterval(current, 3);
            var restored = new PublishedObjects(file);
            restored.restore();
            var saved = restored.find(BEACON.content().source(), first.name());
            assertEquals(START, saved.createdAt());
            var schedule = new ObjectSchedule();
            schedule.refresh(1, START, new ObjectSettings(true, 10, false), List.of(saved));
            assertEquals(START.plusSeconds(180), schedule.next(first.name()));
            session.deletePublication(current);
            var outcome = session.submitObject(second, PluginSession.ObjectAction.KILL).join();
            assertTrue(outcome.contains("marked killed locally"));
            assertTrue(outcome.contains("unconfirmed"));
            assertTrue(session.monitor().snapshot().isEmpty());
        }
        try (var session = new PluginSession(dir, clock)) {
            session.start();
            assertEquals(1, session.allPublishedObjects().size());
            assertFalse(session.allPublishedObjects().get(0).active());
            assertEquals("AID", session.allPublishedObjects().get(0).packet().name());
            assertNull(session.nextObjectTransmission());
        }
    }

    @Test
    public void mouseAndKeyboardSelectionsHighlightWholeMessagesAndActionsKeepTheirTarget() throws Exception {
        var dir = folder.getRoot().toPath();
        BEACON.save(dir.resolve("beacon.properties"));
        try (var session = new PluginSession(dir, new MutableClock())) {
            session.start();
            session.queueMessage(PEER, "First row");
            session.queueMessage(PEER, "Second row");
            SwingUtilities.invokeAndWait(() -> {
                var panel = new AprsMessagesPanel(session, () -> {});
                var history = findHistory(panel);
                assertNotNull(history);
                history.setSize(700, 400);
                var text = history.getText();
                int first = text.indexOf("First row");
                int secondHeader = text.indexOf("APRS outgoing", first);
                try {
                    var firstBounds = history.modelToView2D(first + 2);
                    history.dispatchEvent(new MouseEvent(history, MouseEvent.MOUSE_CLICKED, 0, 0,
                            (int) firstBounds.getX(), (int) firstBounds.getCenterY(), 1, false, MouseEvent.BUTTON1));
                } catch (javax.swing.text.BadLocationException failure) {
                    throw new AssertionError(failure);
                }
                assertEquals(1, history.getHighlighter().getHighlights().length);
                assertEquals(0, history.getHighlighter().getHighlights()[0].getStartOffset());
                assertTrue(history.getHighlighter().getHighlights()[0].getEndOffset() > first);
                var cancel = menuItem(panel, "Cancel Retries");
                Object nextMessage = history.getInputMap().get(KeyStroke.getKeyStroke("ctrl DOWN"));
                history.getActionMap().get(nextMessage)
                        .actionPerformed(new ActionEvent(history, ActionEvent.ACTION_PERFORMED, "next-message"));
                assertEquals(secondHeader, history.getHighlighter().getHighlights()[0].getStartOffset());
                cancel.doClick(0);
                assertEquals(MessageService.Status.CANCELED, session.messages().history().get(0).status());
                assertEquals("1", session.messages().history().get(0).number());
                assertEquals(MessageService.Status.QUEUED, session.messages().history().get(1).status());
                menuItem(panel, "Delete message").doClick(0);
                assertEquals(List.of("First row"), session.messages().history().stream().map(MessageService.Entry::text).toList());
                assertEquals(List.of(PEER), session.messages().conversations());
                assertEquals(0, history.getHighlighter().getHighlights().length);
            });
        }
    }

    @Test
    public void hostCapturedZoneSurvivesTakxJvmUtcOverrideAndAppliesDst() {
        var previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            LocalTimeDisplay.useHostLocalZone(TimeZone.getTimeZone("America/New_York"));
            assertEquals("2026-03-08 01:59:00 EST", LocalTimeDisplay.format(Instant.parse("2026-03-08T06:59:00Z")));
            assertEquals("2026-03-08 03:00:00 EDT", LocalTimeDisplay.format(Instant.parse("2026-03-08T07:00:00Z")));
            assertEquals("UTC", ZoneId.systemDefault().getId());
        } finally {
            LocalTimeDisplay.useHostLocalZone(null);
            TimeZone.setDefault(previous);
        }
    }

    private static JTextArea findHistory(Container parent) {
        for (var child : parent.getComponents()) {
            if (child instanceof JTextArea area) return area;
            if (child instanceof Container container) {
                var area = findHistory(container);
                if (area != null) return area;
            }
        }
        return null;
    }

    private static JMenuItem menuItem(AprsMessagesPanel panel, String label) {
        for (var child : panel.managementMenu().getComponents()) {
            if (child instanceof JMenuItem item && label.equals(item.getText())) return item;
        }
        throw new AssertionError(label);
    }

    private static StationSettings settings(boolean hideMap, boolean showList) {
        return new StationSettings(1, 2, hideMap, showList, StationSettings.Sort.LAST_HEARD, StationSettings.Units.MILES);
    }

    private static ObjectPacket published(String name) {
        return new ObjectPacket(name, BEACON.content(), new Coordinates(49, -72));
    }

    private static final class MutableClock extends Clock {
        Instant time = START;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
        @Override public Instant instant() { return time; }
    }
}
