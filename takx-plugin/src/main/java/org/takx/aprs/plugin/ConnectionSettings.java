package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

import org.takx.aprs.agwpe.AgwpeClient;

record ConnectionSettings(String host, int port, boolean enabled, boolean reconnect, int retrySeconds) {
    ConnectionSettings {
        host = host.strip();
        config(host, port, reconnect, retrySeconds);
    }

    static ConnectionSettings defaults() {
        return new ConnectionSettings("127.0.0.1", AgwpeClient.DEFAULT_PORT, false, true, 5);
    }

    AgwpeClient.Config config() {
        return config(host, port, reconnect, retrySeconds);
    }

    private static AgwpeClient.Config config(String host, int port, boolean reconnect, int retrySeconds) {
        return new AgwpeClient.Config(host, port, Duration.ofSeconds(retrySeconds), 5000, reconnect);
    }

    static ConnectionSettings load(Path file) throws IOException {
        if (Files.notExists(file)) {
            return defaults();
        }
        var properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
        }
        try {
            return new ConnectionSettings(properties.getProperty("host", "127.0.0.1"),
                    Integer.parseInt(properties.getProperty("port", "8000")),
                    flag(properties, "enabled", "false"), flag(properties, "reconnect", "true"),
                    Integer.parseInt(properties.getProperty("retrySeconds", "5")));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid saved AGWPE connection settings", invalid);
        }
    }

    static boolean flag(Properties properties, String name, String fallback) {
        String value = properties.getProperty(name, fallback);
        if (!value.equals("true") && !value.equals("false")) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        return Boolean.parseBoolean(value);
    }

    void save(Path file) throws IOException {
        save(file, loadDiagnostics(file));
    }

    static boolean loadDiagnostics(Path file) throws IOException {
        if (Files.notExists(file)) {
            return false;
        }
        var properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
            return flag(properties, "receiveDiagnostics", "false");
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid receive diagnostic setting", invalid);
        }
    }

    void save(Path file, boolean diagnostics) throws IOException {
        var properties = new Properties();
        properties.setProperty("receiveDiagnostics", Boolean.toString(diagnostics));
        properties.setProperty("host", host);
        properties.setProperty("port", Integer.toString(port));
        properties.setProperty("enabled", Boolean.toString(enabled));
        properties.setProperty("reconnect", Boolean.toString(reconnect));
        properties.setProperty("retrySeconds", Integer.toString(retrySeconds));
        AtomicFile.write(file, output -> properties.store(output, "TAK-X APRS connection"));
    }
}
