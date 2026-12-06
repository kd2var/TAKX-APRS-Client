package org.takx.aprs.plugin;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.kiss.KissCodec;
import org.takx.aprs.kiss.KissTcpClient;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.transport.RfFrame;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class KissTransportIntegrationTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void preservesLegacyAgwpeProfileWhilePersistingTheKissSelection() throws Exception {
        var dir = folder.getRoot().toPath();
        var agwpeFile = dir.resolve("connection.properties");
        var legacy = new ConnectionSettings("direwolf.local", 8321, false, false, 12);
        legacy.save(agwpeFile, true);
        byte[] previous = java.nio.file.Files.readAllBytes(agwpeFile);
        var kiss = new RfSettings(RfSettings.Mode.KISS_TCP, "radio.local", 8240, 4, false, true, 8, 2000);
        var clock = Clock.fixed(START, ZoneOffset.UTC);
        try (var session = new PluginSession(dir, clock)) {
            session.start();
            assertEquals("AGWPE", session.transportName());
            assertEquals(legacy, session.settings());
            session.configureRf(kiss, session.settings(), true);
            assertEquals("KISS TCP", session.transportName());
            assertArrayEquals(previous, java.nio.file.Files.readAllBytes(agwpeFile));
        }
        try (var reloaded = new PluginSession(dir, clock)) {
            reloaded.start();
            assertEquals(kiss, reloaded.rfSettings());
            assertEquals(legacy, reloaded.settings());
            assertTrue(reloaded.receiveDiagnostics());
        }
    }

    @Test
    public void kissFeedsWrappedWxbotAckAndTextPositionsAndObjectsIntoTheSameSession() throws Exception {
        var dir = folder.getRoot().toPath();
        var settings = new BeaconSettings("N1OWN", 15, false, 600, '/', '>', null, "", "APZTKX", "WIDE1-1,WIDE2-1");
        settings.save(dir.resolve("beacon.properties"));
        var peer = AprsMessage.stationAddress("WXBOT");
        try (var session = new PluginSession(dir, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            session.configure(session.settings(), true);
            session.queueMessage(peer, "Weather request");
            session.messages().tick(settings.content(), new MessageService.Link() {
                @Override public boolean ready() { return true; }
                @Override public boolean submit(byte[] frame, BooleanSupplier maySubmit) {
                    return maySubmit.getAsBoolean();
                }
            });
            receive(session, "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :ack1");
            receive(session, "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :Unnumbered weather reply");
            receive(session, "!4903.50N/07201.75W>Station");
            receive(session, ";TRAIL    *010000z4903.50N/07201.75W>Object");
            assertEquals(List.of(MessageService.Status.ACKNOWLEDGED, MessageService.Status.RECEIVED),
                    session.messages().history().stream().map(MessageService.Entry::status).toList());
            assertEquals(List.of(peer), session.messages().conversations());
            assertEquals(1, session.entities().size());
            assertEquals(List.of(PacketEvent.Type.MESSAGE, PacketEvent.Type.MESSAGE,
                    PacketEvent.Type.POSITION, PacketEvent.Type.OBJECT),
                    session.monitor().snapshot().stream().map(PacketEvent::type).toList());
            var ack = session.monitor().snapshot().get(0);
            assertEquals("KISS TCP", session.monitor().protocol(ack));
            assertEquals(4, ack.radioPort());
            assertTrue(session.monitor().details(ack).contains("Raw KISS TCP envelope"));
            assertTrue(session.monitor().details(ack).contains("Matched and saved as ACKNOWLEDGED"));
        }
    }

    private static void receive(PluginSession session, String information) throws Exception {
        byte[] ax25 = packet(START, information).rawAx25();
        byte[] wire = new KissCodec.Frame(4, KissCodec.DATA, ax25).encode();
        var frame = new KissCodec.Reader(new ByteArrayInputStream(wire)).read();
        session.receiveRf(1, new RfFrame(KissTcpClient.PROTOCOL, frame.port(), frame.data(), wire));
    }
}
