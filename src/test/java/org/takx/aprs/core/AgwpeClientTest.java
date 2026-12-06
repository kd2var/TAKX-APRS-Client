package org.takx.aprs.core;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.Test;
import org.takx.aprs.agwpe.AgwpeClient;
import org.takx.aprs.agwpe.AgwpeFrame;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.station.StationRepository;

import static org.junit.Assert.*;

public class AgwpeClientTest {
    @Test(timeout = 15000)
    public void resubscribesOnReconnectionAndContinuesAfterMalformedAx25() throws Exception {
        var events = new LinkedBlockingQueue<PacketEvent>();
        var clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
        var stations = new StationRepository(clock, StationRepository.Config.defaults());
        var receiver = new AprsReceiver(clock, event -> {
            stations.accept(event);
            events.add(event);
        });
        try (var server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
             var client = new AgwpeClient(new AgwpeClient.Config(server.getInetAddress().getHostAddress(),
                     server.getLocalPort(), Duration.ofMillis(20), 1000), receiver)) {
            server.setSoTimeout(4000);
            client.connect();
            client.connect();
            try (Socket first = server.accept()) {
                verifySubscription(first);
                // Unrelated envelopes are ignored. A bad AX.25 payload still emits an event.
                first.getOutputStream().write(new AgwpeFrame(0, 'R', 0, "", "", 0, new byte[8]).encode());
                send(first, new byte[]{0, 1});
                assertEquals(PacketDecodeException.Reason.MALFORMED, next(events).error().reason());

                byte[] raw = Ax25DecoderTest.wire("APRS", 0, "N0CALL", 9, "!4903.50N/07201.75W>Hi");
                byte[] payload = new byte[raw.length + 1];
                payload[0] = 0x20;
                System.arraycopy(raw, 0, payload, 1, raw.length);
                send(first, payload);
                PacketEvent packet = next(events);
                assertNull(packet.error());
                assertArrayEquals(raw, packet.rawAx25());
                assertEquals(2, packet.radioPort());
                assertEquals(49.05833333, stations.snapshots(false).get(0).position().latitude(), 0.000001);
            }

            try (Socket second = server.accept()) {
                verifySubscription(second);
                byte[] invalidHeader = new byte[36];
                invalidHeader[4] = 'K';
                invalidHeader[31] = 1;
                second.getOutputStream().write(invalidHeader);
                assertEquals(-1, second.getInputStream().read());
            }

            try (Socket third = server.accept()) {
                verifySubscription(third);
                client.disconnect();
                assertEquals(AgwpeClient.Status.DISCONNECTED, client.status());
                assertEquals(-1, third.getInputStream().read());
                assertTrue(events.isEmpty());
            }
        }
    }

    private static void verifySubscription(Socket socket) throws Exception {
        socket.setSoTimeout(4000);
        byte[] header = new byte[36];
        header[4] = 'k';
        assertArrayEquals(header, socket.getInputStream().readNBytes(36));
    }

    private static void send(Socket socket, byte[] data) throws Exception {
        byte[] frame = new AgwpeFrame(2, 'K', 0, "", "", 0, data).encode();
        socket.getOutputStream().write(frame, 0, 7);
        socket.getOutputStream().write(frame, 7, frame.length - 7);
    }

    private static PacketEvent next(LinkedBlockingQueue<PacketEvent> events) throws InterruptedException {
        PacketEvent event = events.poll(4, TimeUnit.SECONDS);
        assertNotNull("Timed out waiting for AGWPE receive event", event);
        return event;
    }
}
