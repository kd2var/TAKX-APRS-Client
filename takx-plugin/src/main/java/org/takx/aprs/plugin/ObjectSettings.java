package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

record ObjectSettings(boolean automatic, int intervalMinutes, boolean hideLocal) {
    ObjectSettings {
        if (intervalMinutes < 1 || intervalMinutes > 1440) {
            throw new IllegalArgumentException("Object interval must be 1–1440 minutes");
        }
    }

    static ObjectSettings defaults() { return new ObjectSettings(false, 10, false); }

    Duration interval() { return Duration.ofMinutes(intervalMinutes); }

    static ObjectSettings load(Path file) throws IOException {
        if (Files.notExists(file)) {
            return defaults();
        }
        var properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
            return new ObjectSettings(ConnectionSettings.flag(properties, "automatic", "false"),
                    Integer.parseInt(properties.getProperty("intervalMinutes", "10")),
                    ConnectionSettings.flag(properties, "hideLocal", "false"));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid APRS object settings", invalid);
        }
    }

    void save(Path file) throws IOException {
        var properties = new Properties();
        properties.setProperty("automatic", Boolean.toString(automatic));
        properties.setProperty("intervalMinutes", Integer.toString(intervalMinutes));
        properties.setProperty("hideLocal", Boolean.toString(hideLocal));
        AtomicFile.write(file, output -> properties.store(output, "TAK-X APRS object settings"));
    }
}
