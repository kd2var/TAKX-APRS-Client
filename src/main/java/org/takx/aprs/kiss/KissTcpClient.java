package org.takx.aprs.kiss;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.function.Consumer;

import org.takx.aprs.transport.RfFrame;

public final class KissTcpClient extends KissStreamClient {
    public static final int DEFAULT_PORT = 8001;
    public static final String PROTOCOL = "KISS TCP";

    public record Config(String host, int port, int radioPort, Duration retryDelay,
                         int connectTimeoutMillis, boolean reconnect) {
        public Config {
            if (host == null || host.isBlank() || port < 1 || port > 65535 || radioPort < 0 || radioPort > 15
                    || retryDelay == null || retryDelay.compareTo(Duration.ofMillis(1)) < 0
                    || retryDelay.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0 || connectTimeoutMillis < 1) {
                throw new IllegalArgumentException("Invalid KISS TCP endpoint, radio port, or timeout");
            }
        }
    }

    @FunctionalInterface
    interface SocketOpener { Socket open() throws IOException; }

    public KissTcpClient(Config config, Consumer<RfFrame> receiver) {
        this(config, receiver, Socket::new);
    }

    KissTcpClient(Config config, Consumer<RfFrame> receiver, SocketOpener sockets) {
        super(PROTOCOL, config.radioPort(), config.retryDelay(), config.reconnect(), receiver,
                () -> new TcpChannel(config, sockets.open()));
    }

    private record TcpChannel(Config config, Socket socket) implements Channel {
        @Override public void connect() throws IOException {
            socket.connect(new InetSocketAddress(config.host(), config.port()), config.connectTimeoutMillis());
            socket.setKeepAlive(true);
        }

        @Override public InputStream input() throws IOException { return socket.getInputStream(); }
        @Override public OutputStream output() throws IOException { return socket.getOutputStream(); }
        @Override public void close() throws IOException { socket.close(); }
    }
}
