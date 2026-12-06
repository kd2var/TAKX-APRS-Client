package org.takx.aprs.plugin;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.bluetooth.BluetoothKissClient;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.kiss.KissCodec;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.transport.RfFrame;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class BluetoothTransportIntegrationTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void preservesAgwpeAndKissTcpProfilesWhenSelectingBluetooth() throws Exception {
        var dir = folder.getRoot().toPath();
        var agwpeFile = dir.resolve("connection.properties");
        var agwpe = new ConnectionSettings("direwolf.local", 8110, false, true, 12);
        agwpe.save(agwpeFile, true);
        var kiss = new RfSettings(RfSettings.Mode.KISS_TCP, "tnc.local", 8220, 5, false, false, 8, 5000);
        kiss.save(dir.resolve("rf-transport.properties"));
        byte[] previous = Files.readAllBytes(agwpeFile);
        var bluetooth = new BluetoothSettings("aa:bb:cc:dd:ee:ff", 4, 2, false, true, 8, 14000);
        var clock = Clock.fixed(START, ZoneOffset.UTC);
        try (var session = new PluginSession(dir, clock)) {
            session.start();
            assertEquals(kiss, session.rfSettings());
            assertEquals(BluetoothSettings.defaults(), session.bluetoothSettings());
            session.configureRf(kiss.withMode(RfSettings.Mode.BLUETOOTH_KISS), agwpe, bluetooth, true);
            assertEquals(BluetoothKissClient.PROTOCOL, session.transportName());
            assertArrayEquals(previous, Files.readAllBytes(agwpeFile));
        }
        try (var restored = new PluginSession(dir, clock)) {
            restored.start();
            assertEquals(bluetooth, restored.bluetoothSettings());
            assertEquals(kiss, restored.rfSettings().withMode(RfSettings.Mode.KISS_TCP));
            assertEquals(agwpe, restored.settings());
        }
    }

    @Test
    public void bluetoothFramesReachMatchingWrappedAckRejTextStationsAndObjects() throws Exception {
        var dir = folder.getRoot().toPath();
        var settings = new BeaconSettings("N1OWN", 15, false, 600, '/', '>', null, "Beacon", "APZTKX", "WIDE1-1");
        settings.save(dir.resolve("beacon.properties"));
        var bot = AprsMessage.stationAddress("WXBOT");
        var peer = AprsMessage.stationAddress("N0CALL-9");
        try (var session = new PluginSession(dir, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            session.configure(session.settings(), true);
            var route = settings.content();
            session.queueMessage(bot, "Weather request");
            var link = new MessageService.Link() {
                @Override public boolean ready() { return true; }
                @Override public boolean submit(byte[] frame, BooleanSupplier maySubmit) {
                    return maySubmit.getAsBoolean();
                }
            };
            session.messages().tick(route, link);
            session.queueMessage(peer, "Test");
            session.messages().tick(route, link);
            receive(session, packet(START, "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :ack1").rawAx25());
            receive(session, packet(START, ":N1OWN-15 :rej2").rawAx25());
            receive(session, packet(START, "}WXBOT>APRS,TCPIP,N0CALL-9*::N1OWN-15 :Unnumbered weather").rawAx25());
            receive(session, packet(START, ":N1OWN-15 :Normal numbered text{42").rawAx25());
            var coordinates = new PositionBeacon.Coordinates(49, -72);
            receive(session, PositionBeacon.encode(route, coordinates).frame());
            receive(session, new org.takx.aprs.core.ObjectPacket("REMOTE", route, coordinates).encode(START, true));
            assertEquals(List.of(MessageService.Status.ACKNOWLEDGED, MessageService.Status.REJECTED,
                    MessageService.Status.RECEIVED, MessageService.Status.ACK_QUEUED),
                    session.messages().history().stream().map(MessageService.Entry::status).toList());
            assertEquals(List.of(bot, peer), session.messages().conversations());
            assertEquals(1, session.entities().size());
            var packets = session.monitor().snapshot();
            assertEquals(PacketEvent.Type.POSITION, packets.get(4).type());
            assertEquals(PacketEvent.Type.OBJECT, packets.get(5).type());
            assertTrue(session.monitor().details(packets.get(0)).contains("Raw Bluetooth KISS envelope"));
        }
    }

    private static void receive(PluginSession session, byte[] bytes) throws Exception {
        byte[] wire = new KissCodec.Frame(0, KissCodec.DATA, bytes).encode();
        var decoded = new KissCodec.Reader(new ByteArrayInputStream(wire)).read();
        session.receiveRf(1, new RfFrame(BluetoothKissClient.PROTOCOL, decoded.port(), decoded.data(), wire));
    }
}
