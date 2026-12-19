package org.takx.aprs.plugin;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.*;

public class MessageServiceTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final MutableClock clock = new MutableClock();
    private final org.takx.aprs.core.PositionBeacon.Content route = new BeaconSettings("N1OWN", 15, false,
            600, '/', '-', null, "", "APZTKX", "").content();
    private final RecordingLink link = new RecordingLink();


    @Test
    public void expiresMultipleMessagesBeforeDurablyReservingNext() throws Exception {
        var file = folder.getRoot().toPath().resolve("messages.bin");
        var service = new MessageService(file, clock);
        var peer = AprsMessage.stationAddress("N0CALL-9");
        service.queue(route, peer, "old1");
        service.queue(route, peer, "old2");
        clock.now = START.plusSeconds(3601);
        service.queue(route, peer, "new");
        service.tick(route, link);
        assertEquals(List.of(":N0CALL-9 :new{3"), link.frames);
        var restored = new MessageService(file, clock);
        restored.restore();
        assertEquals(service.history(), restored.history());
        assertEquals(MessageService.Status.EXPIRED, restored.history().get(0).status());
        assertEquals(MessageService.Status.EXPIRED, restored.history().get(1).status());
    }

    @Test
    public void queuesUnheardDestinationRetriesAndRestoresRejectionAndPolicy() throws Exception {
        Path file = folder.getRoot().toPath().resolve("messages.bin");
        var service = new MessageService(file, clock);
        service.configure(new MessageService.Retry(1, 30));
        var peer = AprsMessage.stationAddress("n0call-9");
        service.queue(route, peer, "Testing");
        assertTrue(link.frames.isEmpty());
        service.tick(route, link);
        assertEquals(List.of(":N0CALL-9 :Testing{1"), link.frames);
        service.receive(packet(START, ":N1OWN    :ack1"), route);
        assertEquals(MessageService.Status.WAITING_FOR_ACK, service.history().get(0).status());

        clock.now = START.plusSeconds(30);
        service.tick(route, link);
        assertEquals(2, link.frames.size());
        service.receive(packet(clock.now, ":N1OWN-15 :rej1"), route);
        assertEquals(MessageService.Status.REJECTED, service.history().get(0).status());

        var restored = new MessageService(file, clock);
        restored.restore();
        assertEquals(service.history(), restored.history());
        assertEquals(new MessageService.Retry(1, 30), restored.retry());
        restored.queue(route, peer, "Another");
        assertEquals("2", restored.history().get(1).number());
        restored.tick(route, link);
        clock.now = clock.now.plusSeconds(30);
        restored.tick(route, link);
        clock.now = clock.now.plusSeconds(30);
        restored.tick(route, link);
        assertEquals(4, link.frames.size());
        assertEquals(MessageService.Status.EXPIRED, restored.history().get(1).status());
    }

    @Test
    public void matchesAckAndSuppressesDuplicateTextWhileReacknowledgingAtThirtySeconds() throws Exception {
        var file = folder.getRoot().toPath().resolve("messages.bin");
        var service = new MessageService(file, clock);
        service.queue(route, AprsMessage.stationAddress("N0CALL-9"), "Outgoing");
        service.tick(route, link);
        service.receive(packet(START, ":N1OWN-15 :ack1"), route);
        assertEquals(MessageService.Status.ACKNOWLEDGED, service.history().get(0).status());
        service.receive(packet(START, ":N1OWN-14 :Other local SSID{20"), route);
        service.receive(packet(START, ":N1OWN-15 :Unnumbered"), route);
        service.receive(packet(START, ":N1OWN-15 :Inbound{21"), route);
        service.tick(route, link);
        assertEquals(":" + "N0CALL-9 " + ":ack21", link.frames.get(1));

        var restored = new MessageService(file, clock);
        restored.restore();
        restored.receive(packet(START, ":N1OWN-15 :Inbound{21"), route);
        restored.tick(route, link);
        assertEquals(2, link.frames.size());
        clock.now = START.plusSeconds(30);
        restored.tick(route, link);
        assertEquals(3, link.frames.size());
        assertEquals(link.frames.get(1), link.frames.get(2));
        assertEquals(4, restored.history().size());
        assertEquals(MessageService.Status.RECEIVED, restored.history().get(1).status());
        assertEquals("N1OWN-14", restored.history().get(1).recipient().toString());
        assertEquals(MessageService.Status.ACK_SUBMITTED, restored.history().get(3).status());
    }

    @Test
    public void rejectsInvalidAddressAndPayload() {
        assertEquals("N0CALL-15", AprsMessage.stationAddress(" n0call-15 ").toString());
        assertThrows(IllegalArgumentException.class, () -> AprsMessage.stationAddress("N0CALL-16"));
        assertThrows(IllegalArgumentException.class, () -> AprsMessage.stationAddress("N0CALL-XY"));
        assertThrows(IllegalArgumentException.class, () -> AprsMessage.stationAddress("BLN1 TEXT"));
        assertThrows(IllegalArgumentException.class, () -> AprsMessage.encodeText(route,
                AprsMessage.stationAddress("N0CALL"), "x".repeat(68), "1"));
    }

    @Test
    public void individualDeletionCancelsPendingAndKeepsIncomingDuplicatesOutAfterRestart() throws Exception {
        Path file = folder.getRoot().toPath().resolve("messages.bin");
        var service = new MessageService(file, clock);
        service.queue(route, AprsMessage.stationAddress("N0CALL-9"), "Remove outgoing");
        service.tick(route, link);
        var incoming = packet(START, ":N1OWN-15 :Delete this too{23");
        service.receive(incoming, route);
        service.queue(route, AprsMessage.stationAddress("WXBOT"), "Keep this");
        service.delete(service.history().get(0));
        service.delete(service.history().get(0));

        var restored = new MessageService(file, clock);
        restored.restore();
        clock.now = START.plusSeconds(61);
        restored.receive(packet(clock.now, incoming.information()), route);
        restored.tick(route, link);
        assertEquals(List.of(":N0CALL-9 :Remove outgoing{1", ":WXBOT    :Keep this{2"), link.frames);
        assertEquals(1, restored.history().size());
        assertEquals("Keep this", restored.history().get(0).text());
    }

    @Test
    public void deletesOnlyTheChosenConversationThenClearsRemainingAprsHistory() throws Exception {
        Path file = folder.getRoot().toPath().resolve("messages.bin");
        var service = new MessageService(file, clock);
        var deletedPeer = AprsMessage.stationAddress("N0CALL-9");
        service.queue(route, deletedPeer, "First");
        service.queue(route, deletedPeer, "Second");
        service.queue(route, AprsMessage.stationAddress("WXBOT"), "Unrelated");
        var incoming = packet(START, ":N1OWN-15 :Incoming{4");
        service.receive(incoming, route);
        service.tick(route, link);
        service.deleteConversation(deletedPeer);
        service.receive(incoming, route);
        assertEquals(1, service.history().size());
        service.clear();
        var restored = new MessageService(file, clock);
        restored.restore();
        restored.receive(incoming, route);
        clock.now = START.plusSeconds(60);
        restored.tick(route, link);
        assertTrue(restored.history().isEmpty());
        assertEquals(1, link.frames.size());
    }

    @Test
    public void canceledEntrySurvivesRestartAndManualRetryStartsAFreshLimitedSeries() throws Exception {
        Path file = folder.getRoot().toPath().resolve("messages.bin");
        var service = new MessageService(file, clock);
        service.configure(new MessageService.Retry(0, 30));
        service.queue(route, AprsMessage.stationAddress("N0CALL-9"), "Testing");
        var queued = service.history().get(0);
        service.tick(route, link);
        service.cancel(queued); // The UI selected it before its TCP submission completed.
        service.receive(packet(START, ":N1OWN-15 :ack1"), route);

        var restored = new MessageService(file, clock);
        restored.restore();
        clock.now = START.plusSeconds(31);
        restored.tick(route, link);
        var canceled = restored.history().get(0);
        assertEquals(MessageService.Status.CANCELED, canceled.status());
        assertEquals(1, link.frames.size());
        restored.retry(route, canceled);
        assertEquals(canceled, restored.history().get(0));
        assertEquals(MessageService.Status.QUEUED, restored.history().get(1).status());
        restored.tick(route, link);
        restored.receive(packet(clock.now, ":N1OWN-15 :ack1"), route);
        assertEquals(MessageService.Status.WAITING_FOR_ACK, restored.history().get(1).status());
        assertEquals(List.of(":N0CALL-9 :Testing{1", ":N0CALL-9 :Testing{2"), link.frames);
        clock.now = clock.now.plusSeconds(30);
        restored.tick(route, link);
        assertEquals(MessageService.Status.EXPIRED, restored.history().get(1).status());
    }

    @Test
    public void cancelAfterReservationPreventsWriteAndCancelDuringWritePreventsRetry() throws Exception {
        var service = new MessageService(folder.getRoot().toPath().resolve("messages.bin"), clock);
        var peer = AprsMessage.stationAddress("N0CALL-9");
        service.queue(route, peer, "Cancel before write");
        var entry = service.history().get(0);
        service.tick(route, new MessageService.Link() {
            @Override public boolean ready() { return true; }
            @Override public boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit)
                    throws java.io.IOException {
                service.cancel(entry);
                assertFalse("Canceled reservation reached the socket", maySubmit.getAsBoolean());
                return false;
            }
        });
        service.queue(route, peer, "Cancel during write");
        var inFlight = service.history().get(1);
        service.tick(route, new MessageService.Link() {
            @Override public boolean ready() { return true; }
            @Override public boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit)
                    throws java.io.IOException {
                assertTrue(maySubmit.getAsBoolean());
                service.cancel(inFlight);
                return true;
            }
        });
        assertEquals(MessageService.Status.CANCELED, service.history().get(1).status());
        clock.now = START.plusSeconds(90);
        service.tick(route, link);
        assertTrue(link.frames.isEmpty());
    }

    @Test
    public void tcpWriteFailureIsNeverShownAsSubmittedAndConsumesAnAttempt() throws Exception {
        var service = new MessageService(folder.getRoot().toPath().resolve("messages.bin"), clock);
        service.configure(new MessageService.Retry(0, 30));
        service.queue(route, AprsMessage.stationAddress("WXBOT"), "Test");
        var failedLink = new MessageService.Link() {
            @Override public boolean ready() { return true; }
            @Override public boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit)
                    throws java.io.IOException {
                assertTrue(maySubmit.getAsBoolean());
                throw new java.io.IOException("Mock TCP write failure");
            }
        };
        assertThrows(java.io.IOException.class, () -> service.tick(route, failedLink));
        assertEquals(MessageService.Status.QUEUED, service.history().get(0).status());
        clock.now = START.plusSeconds(30);
        service.tick(route, link);
        assertEquals(MessageService.Status.EXPIRED, service.history().get(0).status());
        assertTrue(link.frames.isEmpty());
    }

    @Test
    public void readsThePrevious046HistoryFormatAndKeepsUnrelatedRecords() throws Exception {
        var file = folder.newFile().toPath();
        try (var out = new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(file))) {
            out.writeInt(0x41504d01);
            out.writeInt(1);
            out.writeInt(30);
            out.writeInt(7);
            out.writeInt(1);
            out.writeBoolean(true);
            out.writeUTF("N1OWN-15");
            out.writeUTF("WXBOT");
            out.writeUTF("Legacy");
            out.writeUTF("7");
            out.writeLong(START.toEpochMilli());
            out.writeUTF("WAITING_FOR_ACK");
            out.writeInt(1);
            out.writeLong(START.plusSeconds(30).toEpochMilli());
        }
        var service = new MessageService(file, clock);
        service.restore();
        assertEquals("Legacy", service.history().get(0).text());
        service.cancel(service.history().get(0));
        var restored = new MessageService(file, clock);
        restored.restore();
        assertEquals(MessageService.Status.CANCELED, restored.history().get(0).status());
        assertEquals(new MessageService.Retry(1, 30), restored.retry());
    }

    @Test
    public void emptyConversationsPersistAndCanBeDeletedWithoutSending() throws Exception {
        var file = folder.getRoot().toPath().resolve("messages.bin");
        var peer = AprsMessage.stationAddress("WXBOT");
        var other = AprsMessage.stationAddress("N0CALL-9");
        var service = new MessageService(file, clock);
        service.openConversation(peer);
        service.openConversation(other);
        var restored = new MessageService(file, clock);
        restored.restore();
        assertEquals(List.of(peer, other), restored.conversations());
        assertTrue(restored.history().isEmpty());
        restored.deleteConversation(peer);
        var reopened = new MessageService(file, clock);
        reopened.restore();
        assertEquals(List.of(other), reopened.conversations());
        reopened.tick(route, link);
        assertTrue(link.frames.isEmpty());
    }

    @Test
    public void cancelOneMessageKeepsItsContentsAndOtherRetrySeries() throws Exception {
        var file = folder.getRoot().toPath().resolve("messages.bin");
        var service = new MessageService(file, clock);
        var peer = AprsMessage.stationAddress("N0CALL-9");
        var other = AprsMessage.stationAddress("WXBOT");
        service.queue(route, peer, "Stop this one");
        service.queue(route, peer, "Same conversation");
        service.queue(route, other, "Other conversation");
        service.cancel(service.history().get(0));
        var restored = new MessageService(file, clock);
        restored.restore();
        var canceled = restored.history().get(0);
        assertEquals("1", canceled.number());
        assertEquals("Stop this one", canceled.text());
        assertEquals(MessageService.Status.CANCELED, canceled.status());
        assertEquals(List.of(peer, other), restored.conversations());
        restored.tick(route, link);
        restored.tick(route, link);
        clock.now = START.plusSeconds(60);
        restored.tick(route, link);
        restored.tick(route, link);
        assertEquals(List.of(":N0CALL-9 :Same conversation{2", ":WXBOT    :Other conversation{3",
                ":N0CALL-9 :Same conversation{2", ":WXBOT    :Other conversation{3"), link.frames);
    }

    @Test
    public void receivesGatedServiceReplyThroughAgwpeWithoutStationPositionAndRestoresConversation() throws Exception {
        var data = folder.getRoot().toPath();
        new BeaconSettings("N1OWN", 15, false, 600, '/', '-', null, "", "APZTKX", "")
                .save(data.resolve("beacon.properties"));
        var wxbot = AprsMessage.stationAddress("WXBOT");
        String wrapped = "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :Weather reply{A1}\r";
        try (var session = new PluginSession(data, clock)) {
            session.start();
            session.messages().openConversation(wxbot);
            var raw = packet(START, wrapped).rawAx25();
            var envelope = new byte[raw.length + 1];
            System.arraycopy(raw, 0, envelope, 1, raw.length);
            var receiver = new org.takx.aprs.receive.AprsReceiver(clock, event -> {
                assertEquals("N0CALL-9", event.source().toString());
                assertNull(event.report());
                assertNull(event.error());
                assertArrayEquals(raw, event.rawAx25());
                session.receive(1, event);
            });
            receiver.accept(new org.takx.aprs.agwpe.AgwpeFrame(0, 'K', 0, "", "", 0, envelope));
            assertNull(session.findStation(wxbot));
            var reply = session.messages().history().get(0);
            assertEquals(wxbot, reply.sender());
            assertEquals(route.source(), reply.recipient());
            assertEquals("A1", reply.number());
            assertEquals("Weather reply", reply.text());
            assertEquals(List.of(wxbot), session.messages().conversations());

            var saved = new MessageService(data.resolve("messages.bin"), clock);
            saved.restore();
            saved.tick(route, link);
            assertEquals(List.of(":WXBOT    :ackA1"), link.frames);
        }
        try (var restarted = new PluginSession(data, clock)) {
            restarted.start();
            var reply = restarted.messages().history().get(0);
            assertEquals(wxbot, reply.peer());
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                var panel = new AprsMessagesPanel(restarted, () -> {});
                var history = findHistory(panel);
                assertNotNull(history);
                assertTrue(history.getText().contains("Weather reply"));
                assertTrue(history.getText().contains("WXBOT → N1OWN-15"));
            });
        }
    }

    @Test
    public void directUnknownAndPositionedStationsReceiveTextWhileGatedResponsesStayOutOfChat() throws Exception {
        var data = folder.getRoot().toPath();
        new BeaconSettings("N1OWN", 15, false, 600, '/', '-', null, "", "APZTKX", "")
                .save(data.resolve("beacon.properties"));
        try (var session = new PluginSession(data, clock)) {
            session.start();
            var direct = packet(START, ":N1OWN-15 :Unknown station");
            assertNull(session.findStation(direct.source()));
            session.receive(1, direct);
            assertEquals("Unknown station", session.messages().history().get(0).text());
            assertEquals(List.of(direct.source()), session.messages().conversations());

            session.receive(1, packet(START, "!4903.50N/07201.75W>Known position"));
            assertNotNull(session.findStation(direct.source()).position());
            session.receive(1, packet(START, ":N1OWN-15 :From known station"));
            assertEquals(2, session.messages().history().size());

            var wxbot = AprsMessage.stationAddress("WXBOT");
            for (String response : List.of("ack1", "rej2")) {
                session.queueMessage(wxbot, "Request");
                session.messages().tick(route, link);
                session.receive(1, packet(START, "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :" + response));
            }
            var entries = session.messages().history();
            assertEquals(4, entries.size());
            assertEquals(MessageService.Status.ACKNOWLEDGED, entries.get(2).status());
            assertEquals(MessageService.Status.REJECTED, entries.get(3).status());
        }
    }

    private static javax.swing.JTextArea findHistory(java.awt.Container container) {
        for (var child : container.getComponents()) {
            if (child instanceof javax.swing.JTextArea area) {
                return area;
            }
            if (child instanceof java.awt.Container nested) {
                var area = findHistory(nested);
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
        @Override public boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit) {
            if (!maySubmit.getAsBoolean()) {
                return false;
            }
            var decoded = Ax25Decoder.decode(frame);
            assertEquals("N1OWN-15", decoded.source().toString());
            frames.add(decoded.informationText());
            return true;
        }
    }

    private static final class MutableClock extends Clock {
        Instant now = START;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
