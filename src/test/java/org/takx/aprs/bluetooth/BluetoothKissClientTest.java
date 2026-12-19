package org.takx.aprs.bluetooth;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.Test;
import org.takx.aprs.kiss.KissCodec;
import org.takx.aprs.kiss.KissStreamClient.Channel;
import org.takx.aprs.transport.RfFrame;
import org.takx.aprs.transport.RfTransport.Status;

import static org.junit.Assert.*;

public class BluetoothKissClientTest {
    private static final BluetoothKissClient.Config CONFIG = new BluetoothKissClient.Config(
            "aa:bb:cc:dd:ee:ff", 4, 2, Duration.ofMillis(10), 700, true);

    @Test
    public void connectsAndUsesKissAcrossFragmentedAndConcatenatedRfcommBytes() throws Exception {
        var first = new SerialChannel();
        var second = new SerialChannel();
        var attempts = new AtomicInteger();
        var received = new LinkedBlockingQueue<RfFrame>();
        try (var client = new BluetoothKissClient(CONFIG, received::add, config -> {
            assertEquals("AA:BB:CC:DD:EE:FF", config.address());
            assertEquals(4, config.channel());
            assertEquals(700, config.connectTimeoutMillis());
            return switch (attempts.getAndIncrement()) {
                case 0 -> first;
                case 1 -> second;
                default -> throw new IOException("Unexpected connection");
            };
        })) {
            client.connect();
            await(() -> client.connectedSession() == 1);
            assertTrue(first.connected);
            byte[] ax25 = {(byte) 0xc0, (byte) 0xdb, 0x33};
            var frame = new KissCodec.Frame(2, 0, ax25);
            byte[] wire = frame.encode();
            assertFalse(client.sendRawFrame(ax25, () -> false));
            assertEquals(0, first.sent.size());
            client.sendRawFrame(ax25);
            assertArrayEquals(wire, first.sent.toByteArray());

            first.remote.write(wire, 0, wire.length - 1);
            assertNull(received.poll(30, TimeUnit.MILLISECONDS));
            first.remote.write(wire, wire.length - 1, 1);
            var firstFrame = received.poll(2, TimeUnit.SECONDS);
            assertNotNull(firstFrame);
            assertEquals(BluetoothKissClient.PROTOCOL, firstFrame.protocol());
            assertEquals(2, firstFrame.port());
            assertArrayEquals(ax25, firstFrame.ax25());
            assertArrayEquals(wire, firstFrame.envelope());

            first.remote.close();
            await(() -> client.connectedSession() == 2);
            var burst = new ByteArrayOutputStream();
            burst.write(new KissCodec.Frame(1, 0, ax25).encode());
            burst.write(new KissCodec.Frame(2, 1, new byte[]{12}).encode());
            burst.writeBytes(wire);
            burst.writeBytes(wire);
            second.remote.write(burst.toByteArray());
            for (int i = 0; i < 2; i++) {
                var packet = received.poll(2, TimeUnit.SECONDS);
                assertNotNull(packet);
                assertArrayEquals(ax25, packet.ax25());
            }
            assertNull(received.poll());
            assertEquals(2, attempts.get());
            assertTrue(first.closed);
            assertEquals("", client.lastError());
        }
        assertTrue(second.closed);
    }

    @Test
    public void reportsTimeoutAndDoesNotRetryWhenReconnectIsOff() throws Exception {
        var attempts = new AtomicInteger();
        var settings = new BluetoothKissClient.Config(CONFIG.address(), 1, 0, Duration.ofMillis(10), 3, false);
        try (var client = new BluetoothKissClient(settings, ignored -> fail(), config -> {
            attempts.incrementAndGet();
            throw new SocketTimeoutException("RFCOMM connect timed out");
        })) {
            client.connect();
            await(() -> client.status() == Status.DISCONNECTED && !client.lastError().isEmpty());
            assertEquals("RFCOMM connect timed out", client.lastError());
            assertEquals(1, attempts.get());
            assertThrows(IOException.class, () -> client.sendRawFrame(new byte[]{1}));
        }
    }

    @Test
    public void disconnectClosesConnectionInProgressAndPreventsRetry() throws Exception {
        var entered = new CountDownLatch(1);
        var canceled = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        try (var client = new BluetoothKissClient(CONFIG, ignored -> fail(), config -> {
            attempts.incrementAndGet();
            return new SerialChannel() {
                @Override public void connect() throws IOException {
                    entered.countDown();
                    try {
                        canceled.await();
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    }
                    throw new IOException("Canceled");
                }

                @Override public void close() throws IOException {
                    canceled.countDown();
                    super.close();
                }
            };
        })) {
            client.connect();
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            client.close();
            assertTrue(canceled.await(2, TimeUnit.SECONDS));
            assertEquals(Status.DISCONNECTED, client.status());
            assertEquals(0, client.connectedSession());
            assertEquals(1, attempts.get());
        }
    }

    @Test(timeout = 10000)
    public void closeCanCancelWriterWithoutTakingItsSerializationLock() throws Exception {
        for (int cycle = 0; cycle < 8; cycle++) {
            var entered = new CountDownLatch(1);
            var released = new CountDownLatch(1);
            var channel = new Channel() {
                final PipedInputStream input = new PipedInputStream();
                final PipedOutputStream remote = new PipedOutputStream(input);
                public void connect() {}
                public InputStream input() { return input; }
                public java.io.OutputStream output() {
                    return new java.io.OutputStream() {
                        public void write(int b) throws IOException {
                            entered.countDown();
                            try {
                                if (!released.await(2, TimeUnit.SECONDS)) throw new AssertionError("writer not canceled");
                            } catch (InterruptedException e) { throw new IOException(e); }
                            throw new IOException("closed");
                        }
                    };
                }
                public synchronized void close() throws IOException {
                    released.countDown();
                    remote.close();
                }
            };
            var client = new BluetoothKissClient(CONFIG, frame -> fail(), config -> channel);
            client.connect();
            await(() -> client.connectedSession() == 1);
            var reader = client.readerThread();
            var write = java.util.concurrent.CompletableFuture.runAsync(() ->
                    assertThrows(IOException.class, () -> client.sendRawFrame(new byte[]{1})));
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                client.close();
                write.get(2, TimeUnit.SECONDS);
                reader.join(1000);
                assertFalse(reader.isAlive());
                assertEquals(Status.DISCONNECTED, client.status());
            } finally {
                released.countDown();
                client.close();
            }
        }
    }

    @Test
    public void discoversClassicOutputAndDeduplicatesAddresses() {
        var devices = BluezDiscovery.parse(List.of(
                "Discovery started", "\u001b[0;92m[NEW]\u001b[0m Device 01:23:45:67:89:ab Packet Radio",
                "Device 01:23:45:67:89:AB", "[CHG] Device 01:23:45:67:89:AB RSSI: -45",
                "Device 11:22:33:44:55:66 Paired TNC", "Controller 00:11:22:33:44:55"));
        assertEquals(List.of(new BluezDiscovery.Device("01:23:45:67:89:AB", "Packet Radio"),
                new BluezDiscovery.Device("11:22:33:44:55:66", "Paired TNC")), devices);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertTrue("Timed out waiting for Bluetooth state", condition.getAsBoolean());
    }

    private static class SerialChannel implements Channel {
        final PipedOutputStream remote = new PipedOutputStream();
        final PipedInputStream input = new PipedInputStream(remote, 4096);
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        volatile boolean connected;
        volatile boolean closed;

        SerialChannel() throws IOException {}

        @Override public void connect() throws IOException { connected = true; }
        @Override public InputStream input() { return input; }
        @Override public ByteArrayOutputStream output() { return sent; }

        @Override public void close() throws IOException {
            closed = true;
            input.close();
            remote.close();
        }
    }
}
