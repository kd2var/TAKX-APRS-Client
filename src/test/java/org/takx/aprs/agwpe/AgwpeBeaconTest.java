package org.takx.aprs.agwpe;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.ObjectPacket;
import java.util.List;

import org.junit.Test;
import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.core.PositionBeacon.Content;

import static org.junit.Assert.*;

public class AgwpeBeaconTest {
    private final PositionBeacon beacon = PositionBeacon.encode(new Content(
            new Ax25Decoder.Address("N0CALL", 3), new Ax25Decoder.Address("APRS", 0), List.of(),
            new Symbol('/', '>', null, '/'), "Mock"),
            new PositionBeacon.Coordinates(12.5, 40.5));

    @Test
    public void buildsRawTransmitEnvelopeWithOneTncPrefixAndNoFcs() throws Exception {
        byte[] wire = AgwpeFrame.transmitBeacon(beacon).encode();
        assertEquals('K', wire[4]);
        assertEquals(0, wire[0]);
        assertEquals(0, wire[36]);
        assertEquals(beacon.frame().length + 37, wire.length);
        var envelope = AgwpeFrame.read(new ByteArrayInputStream(wire));
        assertArrayEquals(beacon.frame(), envelope.ax25Bytes());
        assertThrows(IOException.class, () -> new AgwpeClient(new AgwpeClient.Config("localhost"),
                frame -> {}).sendBeacon(beacon));
    }

    @Test(timeout = 10000)
    public void reusesOneDirewolfConnectionForBeaconObjectAndDirectMessage() throws Exception {
        var loopback = InetAddress.getLoopbackAddress();
        try (var server = new ServerSocket(0, 1, loopback);
             var client = new AgwpeClient(new AgwpeClient.Config(loopback.getHostAddress(), server.getLocalPort(),
                     Duration.ofMillis(50), 1000), frame -> {})) {
            server.setSoTimeout(3000);
            client.connect();
            try (var peer = server.accept()) {
                peer.setSoTimeout(3000);
                assertEquals('k', AgwpeFrame.read(peer.getInputStream()).kind());
                long deadline = System.nanoTime() + 2_000_000_000L;
                while (client.status() != AgwpeClient.Status.CONNECTED && System.nanoTime() < deadline) {
                    Thread.sleep(5);
                }
                client.sendBeacon(beacon);
                var sent = AgwpeFrame.read(peer.getInputStream());
                assertEquals('K', sent.kind());
                assertArrayEquals(beacon.frame(), sent.ax25Bytes());
                var object = new ObjectPacket("LEADER", beacon.content(), new PositionBeacon.Coordinates(12.5, 40.5));
                byte[] objectFrame = object.encode(Instant.EPOCH, true);
                client.sendRawFrame(objectFrame);
                assertArrayEquals(objectFrame, AgwpeFrame.read(peer.getInputStream()).ax25Bytes());
                byte[] messageFrame = AprsMessage.encodeText(beacon.content(),
                        AprsMessage.stationAddress("N1TEST-3"), "Test", "1");
                client.sendRawFrame(messageFrame);
                assertArrayEquals(messageFrame, AgwpeFrame.read(peer.getInputStream()).ax25Bytes());
                client.disconnect();
                assertEquals(-1, peer.getInputStream().read());
            }
        }
    }
}
