package org.takx.aprs.kiss;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.transport.RfFrame;
import org.takx.aprs.transport.RfTransport.Status;

import static org.junit.Assert.*;

public class KissTcpClientTest {
    @Test
    public void reconnectsAndDeliversFragmentsOnlyForConfiguredPortAndDataCommand() throws Exception {
        var first = new StreamSocket();
        var second = new StreamSocket();
        var opened = new AtomicInteger();
        var received = new LinkedBlockingQueue<RfFrame>();
        var config = new KissTcpClient.Config("127.0.0.1", 8001, 12, Duration.ofMillis(20), 1700, true);
        try (var client = new KissTcpClient(config, received::add, () -> switch (opened.getAndIncrement()) {
            case 0 -> first;
            case 1 -> second;
            default -> throw new IOException("Unexpected additional socket");
        })) {
            client.connect();
            await(() -> client.connectedSession() == 1);
            assertEquals(1700, first.connectTimeout);

            byte[] raw = {(byte) 0xc0, (byte) 0xdb, 0x12};
            var frame = new KissCodec.Frame(12, KissCodec.DATA, raw);
            assertFalse(client.sendRawFrame(raw, () -> false));
            assertEquals(0, first.sent.size());
            assertTrue(client.sendRawFrame(raw, () -> true));
            assertArrayEquals(frame.encode(), first.sent.toByteArray());

            byte[] wire = frame.encode();
            first.feed(wire, 0, wire.length - 1);
            assertNull(received.poll(40, TimeUnit.MILLISECONDS));
            first.feed(wire, wire.length - 1, 1);
            var incoming = received.poll(2, TimeUnit.SECONDS);
            assertNotNull(incoming);
            assertEquals(12, incoming.port());
            assertArrayEquals(raw, incoming.ax25());
            assertArrayEquals(wire, incoming.envelope());

            first.end();
            await(() -> client.connectedSession() == 2);
            for (var ignored : List.of(new KissCodec.Frame(3, 0, raw), new KissCodec.Frame(12, 1, raw),
                    new KissCodec.Frame(12, 0, new byte[0]))) {
                var bytes = ignored.encode();
                second.feed(bytes, 0, bytes.length);
            }
            byte[] malformed = {(byte) 0xc0, (byte) 0xdb, 0x0c, (byte) 0xc0};
            second.feed(malformed, 0, malformed.length);
            second.feed(wire, 0, wire.length);
            assertArrayEquals(raw, received.poll(2, TimeUnit.SECONDS).ax25());
            assertNull(received.poll());
            assertEquals(Status.CONNECTED, client.status());
            assertEquals("", client.lastError());
        }
        assertTrue(first.isClosed());
        assertTrue(second.isClosed());
    }

    @Test
    public void sendsExistingBeaconMessageAndObjectFramesWithoutChangingTheirAx25Bytes() throws Exception {
        var socket = new StreamSocket();
        var config = new KissTcpClient.Config("127.0.0.1", 8001, 2, Duration.ofMillis(20), 1000, false);
        var route = new PositionBeacon.Content(
                PositionBeacon.parseAddress("N1OWN-15"),
                PositionBeacon.parseAddress("APZTKX"),
                List.of(PositionBeacon.parseAddress("WIDE1-1")),
                new AprsDecoder.Symbol('/', '>', null, '/'), "Test");
        var point = new PositionBeacon.Coordinates(49, -72);
        var object = new ObjectPacket("TRAIL", route, point);
        var instant = java.time.Instant.parse("2026-01-01T00:00:00Z");
        var originals = List.of(PositionBeacon.encode(route, point).frame(),
                AprsMessage.encodeText(route, new Ax25Decoder.Address("WXBOT", 0),
                        "Request", "1"), object.encode(instant, true), object.encode(instant, false));
        try (var client = new KissTcpClient(config, ignored -> {}, () -> socket)) {
            client.connect();
            await(() -> client.status() == Status.CONNECTED);
            for (byte[] raw : originals) {
                client.sendRawFrame(raw);
            }
            var reader = new KissCodec.Reader(new java.io.ByteArrayInputStream(socket.sent.toByteArray()));
            for (byte[] raw : originals) {
                var frame = reader.read();
                assertEquals(2, frame.port());
                assertEquals(0, frame.command());
                assertArrayEquals(raw, frame.data());
            }
            assertNull(reader.read());
        }
    }

    @Test
    public void displaysConnectionFailureWithReconnectDisabled() throws Exception {
        var config = new KissTcpClient.Config("localhost", 8001, 0, Duration.ofSeconds(1), 1000, false);
        try (var client = new KissTcpClient(config, ignored -> fail("Unexpected inbound packet"), () -> {
            throw new java.net.SocketTimeoutException("Simulated timeout");
        })) {
            client.connect();
            await(() -> client.status() == Status.DISCONNECTED && !client.lastError().isEmpty());
            assertEquals("Simulated timeout", client.lastError());
            assertEquals(0, client.connectedSession());
        }
    }

    @Test
    public void exchangesKissFramesThroughARealLoopbackTcpSocket() throws Exception {
        var received = new LinkedBlockingQueue<RfFrame>();
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(2000);
            var config = new KissTcpClient.Config(server.getInetAddress().getHostAddress(), server.getLocalPort(),
                    0, Duration.ofSeconds(1), 1000, false);
            try (var client = new KissTcpClient(config, received::add)) {
                client.connect();
                try (var remote = server.accept()) {
                    remote.setSoTimeout(2000);
                    await(() -> client.status() == Status.CONNECTED);
                    byte[] sample = {(byte) 0xc0, (byte) 0xdb, 3};
                    client.sendRawFrame(sample);
                    assertArrayEquals(sample, new KissCodec.Reader(remote.getInputStream()).read().data());
                    remote.getOutputStream().write(new KissCodec.Frame(0, 0, sample).encode());
                    assertArrayEquals(sample, received.poll(2, TimeUnit.SECONDS).ax25());
                }
                await(() -> client.status() == Status.DISCONNECTED);
            }
        }
    }

    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue("Timed out waiting for KISS connection state", condition.getAsBoolean());
    }

    private static final class StreamSocket extends Socket {
        private static final int EOF = 256;
        private final LinkedBlockingQueue<Integer> input = new LinkedBlockingQueue<>();
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        private volatile boolean closed;
        volatile int connectTimeout;

        @Override public void connect(SocketAddress endpoint, int timeout) { connectTimeout = timeout; }
        @Override public void setKeepAlive(boolean value) {}
        @Override public ByteArrayOutputStream getOutputStream() { return sent; }
        @Override public boolean isClosed() { return closed; }

        @Override public void close() {
            closed = true;
            end();
        }

        void feed(byte[] bytes, int start, int length) {
            for (int i = start; i < start + length; i++) {
                input.add(bytes[i] & 0xff);
            }
        }

        void end() { input.add(EOF); }

        @Override public InputStream getInputStream() {
            return new InputStream() {
                @Override public int read() throws IOException {
                    try {
                        int value = input.take();
                        return value == EOF ? -1 : value;
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new IOException(stopped);
                    }
                }

                @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                    if (length == 0) {
                        return 0;
                    }
                    int value = read();
                    if (value < 0) {
                        return -1;
                    }
                    bytes[offset] = (byte) value;
                    int count = 1;
                    while (count < length) {
                        var next = input.peek();
                        if (next == null || next == EOF) {
                            break;
                        }
                        bytes[offset + count++] = (byte) (int) input.remove();
                    }
                    return count;
                }
            };
        }
    }
}
