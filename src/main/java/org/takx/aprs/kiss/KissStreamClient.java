package org.takx.aprs.kiss;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.takx.aprs.transport.RfFrame;
import org.takx.aprs.transport.RfTransport;

/** Common KISS connection lifecycle for independent, full-duplex byte streams. */
public abstract class KissStreamClient implements RfTransport {
    private static final System.Logger LOG = System.getLogger(KissStreamClient.class.getName());

    public interface Channel extends AutoCloseable {
        void connect() throws IOException;
        InputStream input() throws IOException;
        OutputStream output() throws IOException;
        @Override void close() throws IOException;
    }

    @FunctionalInterface
    protected interface ChannelOpener { Channel open() throws IOException; }

    private final String protocol;
    private final int radioPort;
    private final Duration retryDelay;
    private final boolean reconnect;
    private final Consumer<RfFrame> receiver;
    private final ChannelOpener channels;
    private volatile Status status = Status.DISCONNECTED;
    private volatile String error = "";
    private Thread worker;
    public synchronized Thread readerThread() { return worker; }
    private Channel channel;
    private final Object writes = new Object();
    private long session;

    protected KissStreamClient(String protocol, int radioPort, Duration retryDelay, boolean reconnect,
                               Consumer<RfFrame> receiver, ChannelOpener channels) {
        this.protocol = protocol;
        this.radioPort = radioPort;
        this.retryDelay = retryDelay;
        this.reconnect = reconnect;
        this.receiver = Objects.requireNonNull(receiver);
        this.channels = Objects.requireNonNull(channels);
    }

    @Override public String protocol() { return protocol; }
    @Override public Status status() { return status; }
    @Override public int transmitPort() { return radioPort; }
    @Override public String lastError() { return error; }

    @Override public synchronized long connectedSession() {
        return status == Status.CONNECTED ? session : 0;
    }

    @Override public synchronized void connect() {
        if (worker == null) {
            error = "";
            status = Status.CONNECTING;
            worker = new Thread(this::run, "aprs-" + protocol.toLowerCase(java.util.Locale.ROOT).replace(' ', '-'));
            worker.setDaemon(true);
            worker.start();
        }
    }

    @Override public synchronized void close() {
        var prior = worker;
        worker = null;
        status = Status.DISCONNECTED;
        if (prior != null) {
            prior.interrupt();
        }
        if (channel != null) {
            closeChannel(channel);
            channel = null;
        }
    }

    @Override public boolean sendRawFrame(byte[] ax25, BooleanSupplier maySubmit) throws IOException {
        byte[] wire = new KissCodec.Frame(radioPort, KissCodec.DATA, ax25).encode();
        Channel active;
        synchronized (this) {
            if (status != Status.CONNECTED || channel == null) {
                throw new IOException(protocol + " is disconnected");
            }
            active = channel;
        }
        // Cancellation must never need the lock held by a blocked writer.
        synchronized (writes) {
            synchronized (this) {
                if (active != channel || status != Status.CONNECTED) return false;
            }
            if (!maySubmit.getAsBoolean()) {
                return false;
            }
            try {
                var output = active.output();
                output.write(wire);
                output.flush();
                return true;
            } catch (IOException failure) {
                closeChannel(active);
                throw failure;
            }
        }
    }

    private void run() {
        try {
            while (update(Status.CONNECTING, null)) {
                try (var next = channels.open()) {
                    synchronized (this) {
                        if (worker != Thread.currentThread()) {
                            return;
                        }
                        channel = next;
                    }
                    next.connect();
                    if (!update(Status.CONNECTED, "")) {
                        return;
                    }
                    receive(next);
                    throw new EOFException(protocol + " connection ended");
                } catch (IOException failure) {
                    String reason = Objects.toString(failure.getMessage(), failure.getClass().getSimpleName());
                    if (!update(reconnect ? Status.RETRY_WAIT : Status.DISCONNECTED, reason)
                            || !reconnect) {
                        return;
                    }
                    Thread.sleep(retryDelay.toMillis());
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                if (worker == Thread.currentThread()) {
                    worker = null;
                    channel = null;
                    status = Status.DISCONNECTED;
                }
            }
        }
    }

    private void receive(Channel active) throws IOException {
        var decoder = new KissCodec.Reader(new BufferedInputStream(active.input()));
        KissCodec.Frame frame;
        while (!Thread.currentThread().isInterrupted() && (frame = decoder.read()) != null) {
            if (frame.command() == KissCodec.DATA && frame.port() == radioPort) {
                byte[] payload = frame.data();
                if (payload.length == 0) {
                    continue;
                }
                try {
                    receiver.accept(new RfFrame(protocol, frame.port(), payload, frame.encode()));
                } catch (RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "KISS packet handler failed", failure);
                }
            }
        }
    }

    private synchronized boolean update(Status next, String reason) {
        if (worker != Thread.currentThread()) {
            return false;
        }
        if (next == Status.CONNECTED) {
            session++;
        }
        if (reason != null) {
            error = reason;
        }
        status = next;
        return true;
    }

    private static void closeChannel(Channel channel) {
        try {
            channel.close();
        } catch (IOException failure) {
            LOG.log(System.Logger.Level.DEBUG, "Could not close KISS stream", failure);
        }
    }
}
