package org.takx.aprs.bluetooth;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.takx.aprs.kiss.KissStreamClient;
import org.takx.aprs.transport.RfFrame;

/** Classic Bluetooth KISS over a Linux RFCOMM socket. */
public final class BluetoothKissClient extends KissStreamClient {
    public static final String PROTOCOL = "Bluetooth KISS";
    private static final Pattern ADDRESS = Pattern.compile("(?i)([0-9a-f]{2}:){5}[0-9a-f]{2}");

    public record Config(String address, int channel, int radioPort, Duration retryDelay,
                         int connectTimeoutMillis, boolean reconnect) {
        public Config {
            address = address.strip().toUpperCase(Locale.ROOT);
            if (!ADDRESS.matcher(address).matches() || channel < 1 || channel > 30
                    || radioPort < 0 || radioPort > 15 || retryDelay == null
                    || retryDelay.compareTo(Duration.ofMillis(1)) < 0
                    || retryDelay.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0 || connectTimeoutMillis < 1) {
                throw new IllegalArgumentException("Use a Bluetooth address, RFCOMM channel 1–30, "
                        + "KISS port 0–15 and positive timeouts");
            }
        }
    }

    @FunctionalInterface
    interface BridgeOpener { Channel open(Config config) throws IOException; }

    public BluetoothKissClient(Config config, Consumer<RfFrame> receiver) {
        this(config, receiver, ProcessChannel::new);
    }

    BluetoothKissClient(Config config, Consumer<RfFrame> receiver, BridgeOpener bridge) {
        super(PROTOCOL, config.radioPort(), config.retryDelay(), config.reconnect(), receiver, () -> bridge.open(config));
    }

    private static final class ProcessChannel implements Channel {
        private final Config config;
        private volatile Process process;
        private volatile boolean closed;

        ProcessChannel(Config config) { this.config = config; }

        @Override public void connect() throws IOException {
            if (!"Linux".equals(System.getProperty("os.name"))) {
                throw new IOException("Classic Bluetooth KISS requires Linux RFCOMM");
            }
            var child = start(config);
            var output = child.getInputStream();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.connectTimeoutMillis());
            try {
                while (output.available() == 0 && child.isAlive() && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Bluetooth connection canceled", interrupted);
            }
            if (output.available() > 0 && output.read() == 0) {
                return;
            }
            if (!child.isAlive()) {
                throw failure(child);
            }
            throw new SocketTimeoutException("Bluetooth RFCOMM connection timed out");
        }

        private Process start(Config value) throws IOException {
            if (closed) {
                throw new IOException("Bluetooth connection canceled");
            }
            try (var resource = BluetoothKissClient.class.getResourceAsStream("rfcomm.py")) {
                if (resource == null) {
                    throw new IOException("Bluetooth RFCOMM helper is unavailable");
                }
                String script = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
                try {
                    process = new ProcessBuilder("python3", "-I", "-c", script, value.address(),
                            Integer.toString(value.channel()), Integer.toString(value.connectTimeoutMillis())).start();
                } catch (IOException failure) {
                    throw new IOException("Could not start the Linux Bluetooth helper. Check that python3 is installed.", failure);
                }
                if (closed) {
                    close();
                    throw new IOException("Bluetooth connection canceled");
                }
                return process;
            }
        }

        @Override public InputStream input() {
            Process child = process;
            return new java.io.FilterInputStream(child.getInputStream()) {
                @Override public int read(byte[] bytes, int start, int length) throws IOException {
                    int count = in.read(bytes, start, length);
                    if (count < 0 && !child.isAlive() && child.exitValue() != 0) {
                        throw failure(child);
                    }
                    return count;
                }
            };
        }

        @Override public OutputStream output() { return process.getOutputStream(); }

        @Override public void close() {
            closed = true;
            Process child = process;
            if (child == null) return;
            // Process.destroy() can itself wait for a blocked stdin stream lock.
            // Signal the owned helper first, then close pipes only after exit.
            var handle = child.toHandle();
            boolean interrupted = Thread.interrupted();
            try {
                if (child.isAlive()) handle.destroy();
                if (!child.waitFor(100, TimeUnit.MILLISECONDS)) {
                    handle.destroyForcibly();
                    if (!child.waitFor(500, TimeUnit.MILLISECONDS)) {
                        System.getLogger(PROTOCOL).log(System.Logger.Level.WARNING, "RFCOMM helper did not exit");
                    }
                }
            } catch (InterruptedException stop) {
                interrupted = true;
                handle.destroyForcibly();
            } finally {
                if (!child.isAlive()) {
                    try (var in = child.getInputStream(); var err = child.getErrorStream();
                         var out = child.getOutputStream()) { /* release pipes */ }
                    catch (IOException ignored) { /* peer already closed */ }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        }

        private static IOException failure(Process child) throws IOException {
            String reason = new String(child.getErrorStream().readNBytes(1024), StandardCharsets.UTF_8).strip();
            return new IOException("Bluetooth RFCOMM failed"
                    + (reason.isEmpty() ? ". Check the device pairing and channel." : ": " + reason));
        }
    }
}
