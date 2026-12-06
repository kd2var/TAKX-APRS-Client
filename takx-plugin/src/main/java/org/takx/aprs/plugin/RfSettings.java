package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

import org.takx.aprs.agwpe.AgwpeTransport;
import org.takx.aprs.bluetooth.BluetoothKissClient;
import org.takx.aprs.kiss.KissTcpClient;

record RfSettings(Mode mode, String host, int port, int radioPort, boolean enabled, boolean reconnect,
                  int retrySeconds, int timeoutMillis) {
    enum Mode {
        AGWPE(AgwpeTransport.PROTOCOL), KISS_TCP(KissTcpClient.PROTOCOL), BLUETOOTH_KISS(BluetoothKissClient.PROTOCOL);

        private final String label;
        Mode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    RfSettings {
        host = host.strip();
        config(host, port, radioPort, reconnect, retrySeconds, timeoutMillis);
    }

    static RfSettings defaults() {
        return new RfSettings(Mode.AGWPE, "127.0.0.1", KissTcpClient.DEFAULT_PORT, 0, false, true, 5, 5000);
    }

    KissTcpClient.Config kissConfig() {
        return config(host, port, radioPort, reconnect, retrySeconds, timeoutMillis);
    }

    private static KissTcpClient.Config config(String host, int port, int radioPort, boolean reconnect,
                                              int retrySeconds, int timeoutMillis) {
        return new KissTcpClient.Config(host, port, radioPort, Duration.ofSeconds(retrySeconds), timeoutMillis, reconnect);
    }

    RfSettings withMode(Mode value) {
        return new RfSettings(value, host, port, radioPort, enabled, reconnect, retrySeconds, timeoutMillis);
    }

    RfSettings withEnabled(boolean value) {
        return new RfSettings(mode, host, port, radioPort, value, reconnect, retrySeconds, timeoutMillis);
    }

    static RfSettings load(Path file) throws IOException {
        if (Files.notExists(file)) {
            return defaults();
        }
        var properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
        }
        try {
            return new RfSettings(Mode.valueOf(properties.getProperty("mode", "AGWPE")),
                    properties.getProperty("host", "127.0.0.1"),
                    Integer.parseInt(properties.getProperty("port", "8001")),
                    Integer.parseInt(properties.getProperty("radioPort", "0")),
                    ConnectionSettings.flag(properties, "enabled", "false"),
                    ConnectionSettings.flag(properties, "reconnect", "true"),
                    Integer.parseInt(properties.getProperty("retrySeconds", "5")),
                    Integer.parseInt(properties.getProperty("timeoutMillis", "5000")));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid saved RF transport settings", invalid);
        }
    }

    void save(Path file) throws IOException {
        var properties = new Properties();
        properties.setProperty("mode", mode.name());
        properties.setProperty("host", host);
        properties.setProperty("port", Integer.toString(port));
        properties.setProperty("radioPort", Integer.toString(radioPort));
        properties.setProperty("enabled", Boolean.toString(enabled));
        properties.setProperty("reconnect", Boolean.toString(reconnect));
        properties.setProperty("retrySeconds", Integer.toString(retrySeconds));
        properties.setProperty("timeoutMillis", Integer.toString(timeoutMillis));
        AtomicFile.write(file, output -> properties.store(output, "TAK-X APRS RF transport and KISS TCP settings"));
    }
}
