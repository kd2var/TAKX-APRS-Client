package org.takx.aprs.is;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;

import static org.junit.Assert.*;

public class AprsIsClientTest {
    private static final Address ID = new Address("N1OWN", 15);
    private static final RangeFilter FILTER = new RangeFilter(new Coordinates(-33.5, -72.25), 100);
    private static final PositionBeacon.Content ROUTE = new PositionBeacon.Content(ID, new Address("APZTKX", 0),
            List.of(new Address("WIDE1", 1)), new Symbol('/', '>', null, '/'), "Test");

    @Test
    public void optInAndFilteredLoginAreIndependentOfTransmit() {
        var openings = new AtomicInteger();
        var config = config(false, true, "12345");
        try (var client = new AprsIsClient(config, FILTER, ignored -> fail(), () -> {
            openings.incrementAndGet();
            throw new IOException();
        })) {
            client.connect();
            assertEquals(0, openings.get());
            assertEquals("Disconnected", client.state().status());
        }
        assertTrue(AprsIsClient.login(config(true, false, "12345"), FILTER)
                .contains("pass -1 vers TAKX-APRS 0.8.2 filter r/-33.50000/-72.25000/100.00"));
        assertFalse(config.toString().contains("12345"));
        assertThrows(IllegalArgumentException.class,
                () -> new AprsIsClient.Config("localhost", 10152, ID, true, false, ""));
    }

    @Test
    public void rejectedCredentialsStillReceiveAndCannotSendBeaconOrObject() throws Exception {
        var socket = new ScriptedSocket();
        var packets = new LinkedBlockingQueue<String>();
        try (var client = new AprsIsClient(config(true, true, "12345"), FILTER, packets::add, () -> socket)) {
            socket.feed("# server\r\n# logresp N1OWN-15 unverified, server TEST\r\nN0CALL>APRS:>Nearby\r\n");
            client.connect();
            assertEquals("N0CALL>APRS:>Nearby", packets.poll(2, TimeUnit.SECONDS));
            assertFalse(client.authorized());
            assertFalse(client.sendBeacon(PositionBeacon.encode(ROUTE, FILTER.center()), () -> true));
            assertFalse(client.sendPublishedObject(new ObjectPacket("TEST", ROUTE, FILTER.center()),
                    Instant.EPOCH, true, () -> true));
            assertEquals(1, socket.writes().lines().count());
            assertFalse(client.state().status().contains("12345"));
        }
    }

    @Test
    public void verifiedConnectionSendsTypedPublicationsAndCanRevokeWithoutDisconnecting() throws Exception {
        var socket = new ScriptedSocket();
        var packets = new LinkedBlockingQueue<String>();
        try (var client = new AprsIsClient(config(true, true, "12345"), FILTER, packets::add, () -> socket)) {
            socket.feed("# server\r\n# logresp N1OWN-15 verified, server TEST\r\n");
            client.connect();
            await(client::authorized);
            var beacon = PositionBeacon.encode(ROUTE, FILTER.center());
            var object = new ObjectPacket("TRAIL", ROUTE, FILTER.center());
            assertFalse(client.sendPublishedObject(object, Instant.EPOCH, true, () -> false));
            assertTrue(client.sendBeacon(beacon, () -> true));
            assertTrue(client.sendPublishedObject(object, Instant.EPOCH, true, () -> true));
            assertTrue(client.sendPublishedObject(object, Instant.EPOCH, false, () -> true));
            client.updateFilter(new RangeFilter(new Coordinates(-33.501, -72.25), 100));
            client.updateFilter(new RangeFilter(new Coordinates(-34, -72.25), 50));
            assertTrue(socket.writes().contains("N1OWN-15>APZTKX,TCPIP*:" + beacon.information()));
            assertTrue(socket.writes().contains(";TRAIL    *"));
            assertTrue(socket.writes().contains(";TRAIL    _"));
            assertFalse(socket.writes().contains("WIDE1"));
            assertEquals(1, socket.writes().lines().filter(line -> line.startsWith("#filter")).count());
            assertEquals(50, client.appliedFilter().kilometers(), 0);
            long active = client.state().session();
            client.suppressTransmission();
            assertFalse(client.sendBeacon(beacon, () -> true));
            assertEquals(active, client.state().session());
            socket.feed("N0CALL>APRS:>Still receiving\r\n");
            assertEquals("N0CALL>APRS:>Still receiving", packets.poll(2, TimeUnit.SECONDS));
        }
    }

    @Test
    public void preservesTnc2AndDecodesPositionsObjectsAndWrappedMessages() {
        var time = Instant.EPOCH;
        String raw = "N0CALL-1>APRS,WIDE1-1*,qAR,GATE:!4903.50N/07201.75W>Position";
        var position = AprsReceiver.decodeTnc2(time, raw);
        assertEquals(PacketEvent.Type.POSITION, position.type());
        assertEquals("N0CALL-1", position.source().toString());
        assertEquals(raw, new String(position.rawAx25(), StandardCharsets.ISO_8859_1));
        assertTrue(position.path().get(0).repeated());
        assertEquals(PacketEvent.Type.OBJECT, AprsReceiver.decodeTnc2(time,
                "N0CALL>APRS,TCPIP*,qAC,SERVER:;TRAIL    *010000z4903.50N/07201.75W>Object").type());
        assertEquals("WXBOT", AprsReceiver.decodeTnc2(time,
                "GATE>APRS,qAR,OTHER:}WXBOT>APRS,TCPIP,GATE*::N1OWN-15 :Weather").messageReception().sender().toString());
        assertFalse(AprsIsClient.verified("# logresp N1OWN unverified, server TEST", ID));
        assertFalse(AprsIsClient.verified("# logresp N1OWN verified, server TEST", ID));
    }

    private static AprsIsClient.Config config(boolean enabled, boolean transmit, String pass) {
        return new AprsIsClient.Config("localhost", 14580, ID, enabled, transmit, pass);
    }

    private static void await(BooleanSupplier ready) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(5);
        assertTrue(ready.getAsBoolean());
    }

    private static final class ScriptedSocket extends Socket {
        private final PipedOutputStream server = new PipedOutputStream();
        private final PipedInputStream input = new PipedInputStream(server, 4096);
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        ScriptedSocket() throws IOException {}
        @Override public void connect(SocketAddress endpoint, int timeout) {}
        @Override public void setSoTimeout(int timeout) {}
        @Override public PipedInputStream getInputStream() { return input; }
        @Override public ByteArrayOutputStream getOutputStream() { return output; }
        void feed(String text) throws IOException { server.write(text.getBytes(StandardCharsets.US_ASCII)); }
        String writes() { return output.toString(StandardCharsets.US_ASCII); }
        @Override public synchronized void close() throws IOException {
            input.close();
            server.close();
        }
    }
}
