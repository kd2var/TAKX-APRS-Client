package org.takx.aprs.agwpe;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Consumer;

/** APRS TCP client with explicit station-beacon transmission. Packet handlers run on the connection worker. */
public final class AgwpeClient implements AutoCloseable {
    public static final int DEFAULT_PORT = 8000;
    private static final System.Logger LOG = System.getLogger(AgwpeClient.class.getName());

    public enum Status { DISCONNECTED, CONNECTING, CONNECTED, RETRY_WAIT }

    public record Config(String host, int port, Duration reconnectDelay, int connectTimeoutMillis,
                         boolean autoReconnect) {
        public Config {
            if (host == null || host.isBlank() || port < 1 || port > 65535 || reconnectDelay == null
                    || reconnectDelay.compareTo(Duration.ofMillis(1)) < 0
                    || reconnectDelay.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0
                    || connectTimeoutMillis < 1) {
                throw new IllegalArgumentException("Invalid AGWPE connection settings");
            }
        }

        public Config(String host, int port, Duration reconnectDelay, int connectTimeoutMillis) {
            this(host, port, reconnectDelay, connectTimeoutMillis, true);
        }

        public Config(String host) {
            this(host, DEFAULT_PORT, Duration.ofSeconds(5), 5000);
        }
    }

    private final Config config;
    private final Consumer<AgwpeFrame> receiver;
    private volatile String lastError = "";
    private volatile Status status = Status.DISCONNECTED;
    private Thread worker;
    public synchronized Thread readerThread() { return worker; }
    private Socket activeSocket;
    private long connectedSessions;

    public AgwpeClient(Config config, Consumer<AgwpeFrame> receiver) {
        this.config = Objects.requireNonNull(config);
        this.receiver = Objects.requireNonNull(receiver);
    }

    public Status status() {
        return status;
    }

    public String lastError() { return lastError; }

    /** Identifies the current subscribed TCP session, or zero while disconnected. */
    public synchronized long connectedSession() {
        return status == Status.CONNECTED ? connectedSessions : 0;
    }

    public synchronized void connect() {
        if (worker != null) {
            return;
        }
        lastError = "";
        worker = new Thread(this::run, "aprs-agwpe");
        worker.setDaemon(true);
        status = Status.CONNECTING;
        worker.start();
    }

    public synchronized void disconnect() {
        Thread previous = worker;
        worker = null;
        status = Status.DISCONNECTED;
        if (previous != null) {
            previous.interrupt();
        }
        if (activeSocket != null) {
            try {
                activeSocket.close();
            } catch (IOException exception) {
                LOG.log(System.Logger.Level.DEBUG, "Error closing AGWPE socket", exception);
            } finally {
                activeSocket = null;
            }
        }
    }

    /** Writes one explicit APRS beacon request. A TCP write is not an acknowledgement. */
    public void sendBeacon(org.takx.aprs.core.PositionBeacon beacon) throws IOException {
        sendRawFrame(beacon.frame());
    }

    /** Submit one APRS AX.25 UI frame to Direwolf on the current connection. */
    public void sendRawFrame(byte[] ax25) throws IOException {
        sendRawFrame(ax25, () -> true);
    }

    /** Check the operator's cancellation state after acquiring the connection's write lock. */
    public boolean sendRawFrame(byte[] ax25, java.util.function.BooleanSupplier maySubmit) throws IOException {
        byte[] bytes = AgwpeFrame.transmitRaw(ax25).encode();
        Socket socket;
        synchronized (this) {
            if (status != Status.CONNECTED || activeSocket == null || activeSocket.isClosed()) {
                throw new IOException("Direwolf is disconnected");
            }
            socket = activeSocket;
        }
        // Only serialize writes to this connection. Disconnect may still close a stalled socket.
        synchronized (socket) {
            if (!maySubmit.getAsBoolean()) {
                return false;
            }
            socket.getOutputStream().write(bytes);
            return true;
        }
    }

    @Override
    public void close() {
        disconnect();
    }

    private void run() {
        try {
            while (updateStatus(Status.CONNECTING)) {
                try (Socket socket = new Socket()) {
                    if (!publishSocket(socket)) {
                        return;
                    }
                    socket.connect(new InetSocketAddress(config.host(), config.port()), config.connectTimeoutMillis());
                    socket.setKeepAlive(true);
                    socket.getOutputStream().write(AgwpeFrame.rawSubscription().encode());
                    if (!updateStatus(Status.CONNECTED)) {
                        return;
                    }
                    LOG.log(System.Logger.Level.INFO, "AGWPE connected to {0}:{1}", config.host(), config.port());
                    receive(socket);
                } catch (IOException exception) {
                    if (!updateStatus(Status.RETRY_WAIT, Objects.toString(exception.getMessage(), exception.getClass().getSimpleName()))) {
                        return;
                    }
                    LOG.log(System.Logger.Level.WARNING, "AGWPE {0}:{1}: {2}. {3}",
                            config.host(), config.port(), exception.getMessage(), config.autoReconnect()
                                    ? "Retrying in " + config.reconnectDelay().toMillis() + " ms" : "Disconnected");
                    if (!config.autoReconnect()) {
                        return;
                    }
                    Thread.sleep(config.reconnectDelay().toMillis());
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        } finally {
            clearWorker();
        }
    }

    private void receive(Socket socket) throws IOException {
        var input = new BufferedInputStream(socket.getInputStream());
        AgwpeFrame frame;
        while (!Thread.currentThread().isInterrupted() && (frame = AgwpeFrame.read(input)) != null) {
            if (frame.kind() == AgwpeFrame.RAW_RECEIVED) {
                try {
                    receiver.accept(frame);
                } catch (RuntimeException exception) {
                    LOG.log(System.Logger.Level.WARNING, "AGWPE packet handler failed", exception);
                }
            }
        }
        throw new EOFException("AGWPE connection ended");
    }

    private synchronized boolean publishSocket(Socket socket) {
        if (worker != Thread.currentThread()) {
            return false;
        }
        activeSocket = socket;
        return true;
    }

    private boolean updateStatus(Status next) {
        return updateStatus(next, null);
    }

    private synchronized boolean updateStatus(Status next, String error) {
        if (worker != Thread.currentThread()) {
            return false;
        }
        if (next == Status.CONNECTED) {
            connectedSessions++;
            lastError = "";
        }
        if (error != null) {
            lastError = error;
        }
        status = next;
        return true;
    }

    private synchronized void clearWorker() {
        if (worker == Thread.currentThread()) {
            worker = null;
            activeSocket = null;
            status = Status.DISCONNECTED;
        }
    }
}
