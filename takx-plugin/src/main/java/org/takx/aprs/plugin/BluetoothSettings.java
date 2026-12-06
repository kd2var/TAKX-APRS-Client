package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Properties;

import org.takx.aprs.bluetooth.BluetoothKissClient;

record BluetoothSettings(String address, int channel, int radioPort, boolean enabled, boolean reconnect,
                         int retrySeconds, int timeoutMillis) {
    BluetoothSettings {
        address = address.strip().toUpperCase(Locale.ROOT);
        if (address.isEmpty() && enabled) {
            throw new IllegalArgumentException("Select a Bluetooth device before connecting");
        }
        // Isolate optional endpoint entry from validation of the channel and timers.
        config(address.isEmpty() ? "00:00:00:00:00:00" : address, channel, radioPort, reconnect,
                retrySeconds, timeoutMillis);
    }

    static BluetoothSettings defaults() {
        return new BluetoothSettings("", 1, 0, false, true, 5, 15000);
    }

    BluetoothKissClient.Config config() {
        return config(address, channel, radioPort, reconnect, retrySeconds, timeoutMillis);
    }

    BluetoothSettings disabled() {
        return new BluetoothSettings(address, channel, radioPort, false, reconnect, retrySeconds, timeoutMillis);
    }

    private static BluetoothKissClient.Config config(String address, int channel, int radioPort,
                                                    boolean reconnect, int retrySeconds, int timeoutMillis) {
        return new BluetoothKissClient.Config(address, channel, radioPort, Duration.ofSeconds(retrySeconds),
                timeoutMillis, reconnect);
    }

    static BluetoothSettings load(Path file) throws IOException {
        if (Files.notExists(file)) {
            return defaults();
        }
        var values = new Properties();
        try (var input = Files.newInputStream(file)) {
            values.load(input);
        }
        try {
            return new BluetoothSettings(values.getProperty("address", ""),
                    Integer.parseInt(values.getProperty("channel", "1")),
                    Integer.parseInt(values.getProperty("radioPort", "0")),
                    ConnectionSettings.flag(values, "enabled", "false"),
                    ConnectionSettings.flag(values, "reconnect", "true"),
                    Integer.parseInt(values.getProperty("retrySeconds", "5")),
                    Integer.parseInt(values.getProperty("timeoutMillis", "15000")));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid saved Bluetooth KISS settings", invalid);
        }
    }

    void save(Path file) throws IOException {
        var values = new Properties();
        values.setProperty("address", address);
        values.setProperty("channel", Integer.toString(channel));
        values.setProperty("radioPort", Integer.toString(radioPort));
        values.setProperty("enabled", Boolean.toString(enabled));
        values.setProperty("reconnect", Boolean.toString(reconnect));
        values.setProperty("retrySeconds", Integer.toString(retrySeconds));
        values.setProperty("timeoutMillis", Integer.toString(timeoutMillis));
        AtomicFile.write(file, output -> values.store(output, "TAK-X APRS Classic Bluetooth KISS settings"));
    }
}
