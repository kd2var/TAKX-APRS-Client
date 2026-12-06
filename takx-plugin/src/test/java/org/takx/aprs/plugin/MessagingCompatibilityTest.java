package org.takx.aprs.plugin;

import java.awt.Container;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.agwpe.AgwpeFrame;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.receive.AprsReceiver;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class MessagingCompatibilityTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static final BeaconSettings BEACON = new BeaconSettings("N1OWN", 15, false, 600,
            '/', '-', null, "", "APZTKX", "");
    private static final Ax25Decoder.Address PEER = AprsMessage.stationAddress("N0CALL-9");
    private static final Ax25Decoder.Address WEATHER = AprsMessage.stationAddress("WXBOT");
    private final MutableClock clock = new MutableClock();

    @Test
    public void standardAckStopsRetriesAndWrongPeerNumberOrSsidLeavesMessagePending() throws Exception {
        Path file = folder.getRoot().toPath().resolve("messages.bin");
        var messages = new MessageService(file, clock);
        var route = BEACON.content();
        var link = new RecordingLink();
        messages.queue(route, PEER, "Request");
        messages.tick(route, link);

        messages.receive(packet(START, ":N1OWN-15 :ack2"), route);
        messages.receive(packet(START, ":N1OWN-14 :ack1"), route);
        messages.receive(packet(START, "}WXBOT>APRS,TCPIP,IGATE*::N1OWN-15 :ack1"), route);
        messages.receive(packet(START, ":N1OWN-15 :RDY"), route);
        assertEquals(MessageService.Status.WAITING_FOR_ACK, messages.history().get(0).status());

        messages.receive(packet(START, ":N1OWN-15 :ack1\r"), route);
        assertEquals(MessageService.Status.ACKNOWLEDGED, messages.history().get(0).status());
        assertEquals(2, messages.history().size());
        var reopened = new MessageService(file, clock);
        reopened.restore();
        assertEquals(messages.history(), reopened.history());
        clock.now = START.plusSeconds(120);
        reopened.tick(route, link);
        assertEquals(List.of(":N0CALL-9 :Request{1"), link.frames);
    }

    @Test
    public void ackAfterReservedWriteFailureFollowsReleased049Matching() throws Exception {
        var messages = new MessageService(folder.getRoot().toPath().resolve("messages.bin"), clock);
        var route = BEACON.content();
        messages.queue(route, PEER, "Request");
        assertThrows(IOException.class, () -> messages.tick(route, new MessageService.Link() {
            @Override public boolean ready() { return true; }

            @Override public boolean submit(byte[] frame, BooleanSupplier maySubmit) throws IOException {
                assertTrue(maySubmit.getAsBoolean());
                throw new IOException("Indeterminate TCP write");
            }
        }));
        assertEquals(MessageService.Status.QUEUED, messages.history().get(0).status());
        assertEquals(1, messages.history().get(0).attempts());
        messages.receive(packet(START, ":N1OWN-15 :ack1"), route);
        assertEquals(MessageService.Status.QUEUED, messages.history().get(0).status());
    }

    @Test
    public void standaloneReplyAckExtensionMatchesReleased049Parser() {
        var response = AprsMessage.decode(":N1OWN-15 :ack10}09");
        assertEquals(AprsMessage.Type.ACK, response.type());
        assertEquals("10", response.number());
        assertNull(response.replyAck());
        assertEquals(AprsMessage.Type.ACK, AprsMessage.decode(":N1OWN-15 :ack10}").type());
        assertEquals(AprsMessage.Type.REJECT, AprsMessage.decode(":N1OWN-15 :rej10").type());
    }

    @Test
    public void unknownWxbotDirectAndWrappedUnnumberedTextAppearsAndSurvivesRestart() throws Exception {
        var dir = folder.getRoot().toPath();
        BEACON.save(dir.resolve("beacon.properties"));
        try (var session = new PluginSession(dir, clock)) {
            session.start();
            assertNull(session.findStation(WEATHER));
            byte[] direct = packet(START, ":N1OWN-15 :Weather direct report").rawAx25();
            byte[] encodedCall = WEATHER.callsign().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            for (int i = 0; i < 6; i++) {
                direct[7 + i] = (byte) ((i < encodedCall.length ? encodedCall[i] : ' ') << 1);
            }
            direct[13] = (byte) (direct[13] & 0xe1);
            receive(session, direct);
            receive(session, packet(START, "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :Weather gated report").rawAx25());
            assertNull(session.findStation(WEATHER).position());
            assertEquals(List.of(WEATHER), session.messages().conversations());
            assertEquals(2, session.messages().history().size());
            for (var entry : session.messages().history()) {
                assertEquals(WEATHER, entry.sender());
                assertNull(entry.number());
                assertEquals(MessageService.Status.RECEIVED, entry.status());
            }
            assertWxbotDisplayed(session);
        }
        try (var restored = new PluginSession(dir, clock)) {
            restored.start();
            assertEquals(List.of(WEATHER), restored.messages().conversations());
            assertWxbotDisplayed(restored);
        }
    }

    private void receive(PluginSession session, byte[] wire) throws IOException {
        byte[] data = new byte[wire.length + 1];
        System.arraycopy(wire, 0, data, 1, wire.length);
        var input = new ByteArrayInputStream(new AgwpeFrame(0, 'K', 0, "", "", 0, data).encode());
        var frame = AgwpeFrame.read(input);
        session.receive(1, AprsReceiver.decode(clock.instant(), frame.port(), frame.ax25Bytes()), frame);
    }

    private static void assertWxbotDisplayed(PluginSession session) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new AprsMessagesPanel(session, () -> {});
            var history = findHistory(panel);
            assertNotNull(history);
            assertTrue(history.getText().contains("WXBOT → N1OWN-15"));
            assertTrue(history.getText().contains("Weather direct report"));
            assertTrue(history.getText().contains("Weather gated report"));
        });
    }

    private static JTextArea findHistory(Container parent) {
        for (var child : parent.getComponents()) {
            if (child instanceof JTextArea area) {
                return area;
            }
            if (child instanceof Container container) {
                var area = findHistory(container);
                if (area != null) {
                    return area;
                }
            }
        }
        return null;
    }

    private static final class RecordingLink implements MessageService.Link {
        final List<String> frames = new ArrayList<>();

        @Override public boolean ready() { return true; }

        @Override public boolean submit(byte[] frame, BooleanSupplier maySubmit) {
            if (!maySubmit.getAsBoolean()) {
                return false;
            }
            frames.add(Ax25Decoder.decode(frame).informationText());
            return true;
        }
    }

    private static final class MutableClock extends Clock {
        Instant now = START;

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
