package org.takx.aprs.is;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.PositionBeacon;

/** One independent filtered APRS-IS session. Only typed local publications can write packet data. */
public final class AprsIsClient implements AutoCloseable {
    public static final String PROTOCOL = "APRS-IS";
    private static final Pattern LOGRESP =
            Pattern.compile("^#\\s+logresp\\s+(\\S+)\\s+(verified|unverified)(?:[,\\s].*)?$",
                    Pattern.CASE_INSENSITIVE);
    public record Config(String host, int port, Address identity, boolean enabled, boolean transmit, String passcode) {
        public Config {
            if (!host.matches("[A-Za-z0-9.:_-]+") || port < 1 || port > 65535 || port == 10152
                    || port == 23 || port == 10151 || identity == null
                    || !identity.toString().matches("[A-Z0-9]{1,6}(?:-[0-9]{1,2})?")
                    || !passcode.matches("[0-9]{0,5}")) {
                throw new IllegalArgumentException("Use a filtered APRS-IS endpoint and valid station settings");
            }
        }

        @Override public String toString() { return host + ":" + port + " (" + identity + ")"; }
    }

    public record State(String status, boolean authorized, long session, long packets, Instant lastReceived) {}
    private final Config config;
    private final Consumer<String> receiver;
    private final SocketOpener sockets;
    private volatile boolean transmitSuppressed;

    @FunctionalInterface
    interface SocketOpener { Socket open() throws IOException; }
    private volatile RangeFilter desired;
    private volatile RangeFilter applied;
    private volatile State state = new State("Disconnected", false, 0, 0, null);
    private Socket socket;
    private Thread worker;
    public synchronized Thread readerThread() { return worker; }
    private long sequence;
    private boolean closed;

    public AprsIsClient(Config config, RangeFilter filter, Consumer<String> receiver) {
        this(config, filter, receiver, Socket::new);
    }

    AprsIsClient(Config config, RangeFilter filter, Consumer<String> receiver, SocketOpener sockets) {
        this.config = config;
        this.sockets = sockets;
        this.desired = java.util.Objects.requireNonNull(filter);
        this.receiver = receiver;
    }

    public State state() { return state; }
    public RangeFilter appliedFilter() { return applied; }
    public boolean authorized() { return state.authorized(); }

    public synchronized void connect() {
        if (!config.enabled() || closed || worker != null) {
            return;
        }
        status("Connecting", false, 0);
        worker = new Thread(this::run, "aprs-is");
        worker.setDaemon(true);
        worker.start();
    }

    private void run() {
        boolean receiveOnlyFallback = false;
        while (!Thread.currentThread().isInterrupted()) {
            try (var connection = sockets.open()) {
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    socket = connection;
                    status("Connecting", false, 0);
                }
                connection.connect(new InetSocketAddress(config.host(), config.port()), 5000);
                connection.setSoTimeout(5000);
                var in = new BufferedInputStream(connection.getInputStream());
                String greeting = readLine(in);
                if (greeting == null || !greeting.startsWith("#")) {
                    throw new IOException("Invalid APRS-IS greeting");
                }
                var filter = desired;
                boolean requestVerification = !receiveOnlyFallback && !transmitSuppressed
                        && config.transmit() && !config.passcode().isEmpty();
                writeLine(connection, login(config, filter, requestVerification));
                String response;
                int remaining = 32;
                do {
                    response = readLine(in);
                } while (response != null && !response.regionMatches(true, 0, "# logresp", 0, 9) && --remaining > 0);
                boolean verified = verified(response, config.identity());
                if (!loginResponse(response, config.identity())) {
                    receiveOnlyFallback |= requestVerification;
                    throw new IOException("Missing or invalid APRS-IS login response");
                }
                synchronized (this) {
                    boolean allowed = requestVerification && !transmitSuppressed && verified;
                    if (closed) {
                        return;
                    }
                    applied = filter;
                    status(allowed ? "Connected · transmit authorized"
                            : config.transmit() ? "Connected · receive-only, authentication unavailable or rejected"
                            : "Connected · receive-only", allowed, ++sequence);
                }
                connection.setSoTimeout(120000);
                String line;
                while ((line = readLine(in)) != null) {
                    if (!line.isEmpty() && !line.startsWith("#") && !line.regionMatches(true, 0, "user ", 0, 5)) {
                        synchronized (this) {
                            if (closed) {
                                return;
                            }
                            var previous = state;
                            state = new State(previous.status(), previous.authorized(), previous.session(),
                                    previous.packets() + 1, Instant.now());
                        }
                        receiver.accept(line);
                    }
                }
                throw new EOFException();
            } catch (IOException | RuntimeException failure) {
                synchronized (this) {
                    if (closed) {
                        return;
                    }
                    socket = null;
                    applied = null;
                    // Never display server lines or outgoing login text.
                    status("Reconnecting · " + (failure instanceof EOFException ? "connection ended"
                            : failure.getClass().getSimpleName()), false, 0);
                }
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    static String login(Config config, RangeFilter filter) {
        return login(config, filter, config.transmit() && !config.passcode().isEmpty());
    }

    private static String login(Config config, RangeFilter filter, boolean requestVerification) {
        return "user " + config.identity() + " pass "
                + (requestVerification ? config.passcode() : "-1")
                + " vers TAKX-APRS 0.8.2 filter " + filter.command();
    }

    static boolean verified(String line, Address identity) {
        var match = LOGRESP.matcher(line == null ? "" : line);
        return match.matches() && match.group(1).equalsIgnoreCase(identity.toString())
                && match.group(2).equalsIgnoreCase("verified");
    }

    private static boolean loginResponse(String line, Address identity) {
        var match = LOGRESP.matcher(line == null ? "" : line);
        return match.matches() && match.group(1).equalsIgnoreCase(identity.toString());
    }

    public void updateFilter(RangeFilter filter) throws IOException {
        desired = filter;
        Socket connection;
        synchronized (this) {
            if (closed || state.session() == 0 || applied == null || !filter.movedFrom(applied)) {
                return;
            }
            connection = socket;
        }
        synchronized (connection) {
            try {
                writeLine(connection, "#filter " + filter.command());
                synchronized (this) {
                    if (!closed && socket == connection) {
                        applied = filter;
                    }
                }
            } catch (IOException failure) {
                connection.close();
                throw failure;
            }
        }
    }

    public boolean sendBeacon(PositionBeacon beacon, BooleanSupplier permit) throws IOException {
        return send(beacon.content(), beacon.information(), permit);
    }

    public boolean sendPublishedObject(ObjectPacket object, Instant when, boolean live, BooleanSupplier permit)
            throws IOException {
        return send(object.route(), object.information(when, live), permit);
    }

    private boolean send(PositionBeacon.Content route, String payload, BooleanSupplier permit) throws IOException {
        Socket connection;
        synchronized (this) {
            if (!canSend(route)) {
                return false;
            }
            connection = socket;
        }
        synchronized (connection) {
            if (!permit.getAsBoolean()) {
                return false;
            }
            synchronized (this) {
                if (socket != connection || !canSend(route)) {
                    return false;
                }
            }
            try {
                writeLine(connection, route.source() + ">" + route.destination() + ",TCPIP*:" + payload);
                return true;
            } catch (IOException failure) {
                connection.close();
                throw failure;
            }
        }
    }

    public synchronized void suppressTransmission() {
        transmitSuppressed = true;
        if (state.session() != 0) {
            status("Connected · receive-only", false, state.session());
        }
    }

    public synchronized void abortWrite() {
        if (!closed && socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // The reader reports connection loss and reconnects.
            }
        }
    }

    private boolean canSend(PositionBeacon.Content route) {
        return !closed && !transmitSuppressed && config.enabled() && config.transmit() && state.authorized() && state.session() != 0
                && socket != null && route.source().equals(config.identity());
    }

    private static void writeLine(Socket socket, String line) throws IOException {
        socket.getOutputStream().write((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    static String readLine(BufferedInputStream input) throws IOException {
        var bytes = new java.io.ByteArrayOutputStream();
        boolean oversized = false;
        int value;
        while ((value = input.read()) >= 0) {
            if (value == '\n') {
                if (oversized) {
                    return "";
                }
                String line = bytes.toString(StandardCharsets.ISO_8859_1);
                if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
                return line.length() > 510 ? "" : line;
            }
            if (bytes.size() < 511) {
                bytes.write(value);
            } else {
                oversized = true;
            }
        }
        return null;
    }

    private void status(String message, boolean authorized, long session) {
        state = new State(message, authorized, session, state.packets(), state.lastReceived());
    }

    @Override public synchronized void close() {
        closed = true;
        status("Disconnected", false, 0);
        if (worker != null) {
            worker.interrupt();
        }
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Connection is already unusable.
            }
        }
    }
}
