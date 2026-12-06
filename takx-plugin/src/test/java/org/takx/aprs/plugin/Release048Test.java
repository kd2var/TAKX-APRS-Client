package org.takx.aprs.plugin;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.TimeZone;
import javax.imageio.ImageIO;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.agwpe.AgwpeFrame;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class Release048Test {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static final BeaconSettings CUSTOM = new BeaconSettings("N1OWN", 15, false, 900,
            '\\', '#', '7', "Aid", "APTEST", "WIDE2-2");

    private static ObjectPacket object(String name) {
        return new ObjectPacket(name, CUSTOM.content(), new Coordinates(49.05, -72.03));
    }

    @Test
    public void globalAndIndividualSchedulesRestartWithoutReplayingOverdueFrames() throws Exception {
        var dir = folder.getRoot().toPath();
        var file = dir.resolve("objects.properties");
        assertEquals(new ObjectSettings(false, 10, false), ObjectSettings.load(file));
        var settings = new ObjectSettings(true, 12, true);
        settings.save(file);
        assertEquals(settings, ObjectSettings.load(file));
        var records = new PublishedObjects(dir.resolve("published-objects.properties"));
        var first = object("ALPHA");
        var second = object("BRAVO");
        records.record(first, true, START);
        records.record(second, true, START);
        var schedule = new ObjectSchedule();
        var source = first.route().source();
        schedule.refresh(1, START, settings, records.forSource(source));
        assertNull(schedule.next("ALPHA"));
        records.setAutomatic(records.find(source, "ALPHA"), true);
        records.setAutomatic(records.find(source, "BRAVO"), true);
        schedule.refresh(1, START, settings, records.forSource(source));
        var due = START.plusSeconds(720);
        assertEquals(due, schedule.next("ALPHA"));
        assertNull(schedule.reserve(due.minusSeconds(1)));
        assertEquals("ALPHA", schedule.reserve(due));
        assertNull(schedule.reserve(due.plusSeconds(1)));
        assertEquals("BRAVO", schedule.reserve(due.plusSeconds(15)));
        records.record(first, true, due, true);
        assertEquals(PublishedObjects.State.ACTIVE, records.find(source, "ALPHA").state());
        records.stop(first);

        var restored = new PublishedObjects(dir.resolve("published-objects.properties"));
        restored.restore();
        assertFalse(restored.find(source, "ALPHA").active());
        assertFalse(restored.find(source, "ALPHA").automatic());
        assertTrue(restored.find(source, "BRAVO").automatic());
        var reconnect = due.plusSeconds(3700);
        schedule.refresh(2, reconnect, settings, restored.forSource(source));
        assertNull(schedule.next("ALPHA"));
        assertEquals(reconnect.plusSeconds(720), schedule.next("BRAVO"));
        assertNull(schedule.reserve(reconnect));
        schedule.refresh(2, reconnect, ObjectSettings.defaults(), restored.forSource(source));
        assertNull(schedule.next("BRAVO"));
    }

    @Test
    public void localObjectSuppressionPreservesSameNameRemoteObjectAndMonitorAcrossRestart() throws Exception {
        var dir = folder.getRoot().toPath();
        CUSTOM.save(dir.resolve("beacon.properties"));
        var local = object("TRAIL");
        var file = dir.resolve("published-objects.properties");
        new PublishedObjects(file).record(local, true, START);
        var clock = Clock.fixed(START.plusSeconds(30), ZoneOffset.UTC);
        try (var session = new PluginSession(dir, clock)) {
            session.start();
            var echoed = AprsReceiver.decode(START, 0, local.encode(START, true));
            session.receive(1, echoed);
            var remote = packet(START.plusSeconds(1), ";TRAIL    *010000z4903.50N/07201.75W>Remote");
            session.receive(1, remote);
            assertEquals(2, session.mapEntities().size());
            session.configureObjects(new ObjectSettings(true, 10, true));
            assertEquals(List.of(remote.source()), session.mapEntities().stream().map(EntityStore.Entity::source).toList());
            assertEquals(1, session.entities().size());
            assertEquals(2, session.monitor().snapshot().size());
            assertTrue(session.publishedObjects().get(0).active());
        }
        try (var restored = new PluginSession(dir, clock)) {
            restored.start();
            assertTrue(restored.objectSettings().hideLocal());
            assertEquals(1, restored.mapEntities().size());
            assertEquals(1, restored.entities().size());
            assertEquals(CUSTOM.content().destination(), restored.objectPacket("SECOND",
                    local.position(), local.route().symbol(), "").route().destination());
            assertEquals(CUSTOM.content().path(), restored.beaconSettings().content().path());
            var decoded = AprsReceiver.decode(START, 0, local.encode(START, true));
            assertEquals("APTEST", decoded.destination().toString());
            assertEquals("WIDE2-2", PacketMonitor.path(decoded));
            assertEquals('7', decoded.report().position().symbol().wireTable());
        }
    }

    @Test
    public void monitorSeparatesTcpSubmissionFromRxAndReportsRepeatedFlagsAndObjectState() {
        var monitor = new PacketMonitor(10);
        var local = object("TRAIL");
        var wire = local.encode(START, true);
        var submitted = AprsReceiver.decode(START, 0, wire);
        monitor.submitted(submitted, PluginSession.ObjectAction.CREATE);
        assertEquals("TX", monitor.direction(submitted));
        assertTrue(monitor.details(submitted).contains("RF transmission unconfirmed"));
        wire[20] |= (byte) 0x80;
        var echoed = AprsReceiver.decode(START.plusSeconds(1), 0, wire);
        monitor.receive(echoed, null, null, local.route().source());
        assertEquals("RX", monitor.direction(echoed));
        assertTrue(monitor.details(echoed).contains("digipeated (H bit)"));
        assertTrue(monitor.details(echoed).contains("WIDE2-2*"));
        var moved = new ObjectPacket(local.name(), local.route(), new Coordinates(50, -72));
        var update = AprsReceiver.decode(START.plusSeconds(2), 0, moved.encode(START, true));
        monitor.receive(update, null, null, local.route().source());
        assertTrue(monitor.classification(update).contains("update"));
        var kill = AprsReceiver.decode(START.plusSeconds(3), 0, moved.encode(START, false));
        monitor.receive(kill, null, null, local.route().source());
        assertTrue(monitor.classification(kill).contains("kill"));
        var weather = packet(START, ";WEATHER  *010000z4903.50N/07201.75W_220/004g005t077");
        assertEquals(PacketEvent.Type.OBJECT, weather.type());
    }

    @Test
    public void detailedReceiveIncludesOriginalEnvelopeAndPersistenceDecisionOnlyWhenEnabled() throws Exception {
        var dir = folder.getRoot().toPath();
        CUSTOM.save(dir.resolve("beacon.properties"));
        var event = packet(START, "}WX>APRS,TCPIP,N0CALL-9*::N1OWN    :Weather{A1}");
        byte[] raw = event.rawAx25();
        byte[] prefixed = new byte[raw.length + 1];
        System.arraycopy(raw, 0, prefixed, 1, raw.length);
        byte[] bytes = new AgwpeFrame(0, 'K', 0, "", "", 0, prefixed).encode();
        bytes[3] = 0x52;
        var envelope = AgwpeFrame.read(new ByteArrayInputStream(bytes));
        assertArrayEquals(bytes, envelope.wireBytes());
        try (var session = new PluginSession(dir, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            session.receive(1, event, envelope);
            assertFalse(session.monitor().details(event).contains("Raw AGWPE envelope"));
            session.configure(session.settings(), true);
            session.receive(1, event, envelope);
            String detail = session.monitor().details(event);
            assertTrue(detail.contains(HexFormat.of().formatHex(bytes)));
            assertTrue(detail.contains("Inner header: WX>APRS"));
            assertTrue(detail.contains("Message addressee: N1OWN"));
            assertTrue(detail.contains("Message number: A1"));
            assertTrue(detail.contains("duplicate in conversation WX"));
            assertEquals(MessageService.Status.RECEIVED, session.messages().history().get(0).status());
        }
        try (var restored = new PluginSession(dir, Clock.fixed(START, ZoneOffset.UTC))) {
            restored.start();
            assertTrue(restored.receiveDiagnostics());
            assertEquals("WX", restored.messages().history().get(0).sender().toString());
        }
    }

    @Test
    public void anotherConversationStaysSelectedUntilOperatorOpensNewIncomingText() throws Exception {
        var dir = folder.getRoot().toPath();
        CUSTOM.save(dir.resolve("beacon.properties"));
        try (var session = new PluginSession(dir, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                var panel = new AprsMessagesPanel(session, () -> {});
                panel.openManualConversation("N0PEER");
                session.receive(1, packet(START, ":N1OWN-15 :New inbound text"));
                panel.refresh();
                assertFalse(containsText(panel, "New inbound text"));
                var notification = findButton(panel, "New APRS message from N0CALL-9");
                assertNotNull(notification);
                assertTrue(notification.isVisible());
                notification.doClick(0);
                assertTrue(containsText(panel, "New inbound text"));
                assertFalse(notification.isVisible());
            });
        }
    }

    private static boolean containsText(java.awt.Container parent, String value) {
        for (var child : parent.getComponents()) {
            if (child instanceof javax.swing.JTextArea text && text.getText().contains(value)) {
                return true;
            }
            if (child instanceof java.awt.Container container && containsText(container, value)) {
                return true;
            }
        }
        return false;
    }

    private static javax.swing.JButton findButton(java.awt.Container parent, String label) {
        for (var child : parent.getComponents()) {
            if (child instanceof javax.swing.JButton button && label.equals(button.getText())) {
                return button;
            }
            if (child instanceof java.awt.Container container) {
                var button = findButton(container, label);
                if (button != null) {
                    return button;
                }
            }
        }
        return null;
    }

    @Test
    public void exactImageFallbackRecognizesUnambiguousRealArtworkAndRejectsReservedOrUnknownImages() throws Exception {
        for (int table = 0; table < 2; table++) {
            var primaryOrAlternate = ImageIO.read(AprsIcons.original(table, 2));
            var symbol = AprsIcons.imageSymbol(primaryOrAlternate);
            assertNotNull(symbol);
            assertEquals(table == 0 ? '/' : '\\', symbol.table());
            assertEquals('#', symbol.code());
            for (int index = 94; index <= 95; index++) {
                assertNull(AprsIcons.imageSymbol(ImageIO.read(AprsIcons.original(table, index))));
            }
        }
        assertNull(AprsIcons.imageSymbol(new java.awt.image.BufferedImage(3, 3, java.awt.image.BufferedImage.TYPE_INT_ARGB)));
    }

    @Test
    public void usesSystemTimeZoneWithDstAndPreservesInstantOrdering() {
        TimeZone previous = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
            var first = Instant.parse("2026-11-01T05:45:00Z");
            var second = Instant.parse("2026-11-01T06:15:00Z");
            assertEquals("2026-11-01 01:45:00 EDT", LocalTimeDisplay.format(first));
            assertEquals("2026-11-01 01:15:00 EST", LocalTimeDisplay.format(second));
            assertTrue(first.isBefore(second));
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
            assertTrue(LocalTimeDisplay.format(second).startsWith("2026-11-01 06:15:00"));
        } finally {
            TimeZone.setDefault(previous);
        }
    }
}
