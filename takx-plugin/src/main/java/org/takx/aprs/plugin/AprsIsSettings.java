package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.is.AprsIsClient;
import org.takx.aprs.is.RangeFilter;

record AprsIsSettings(boolean enabled, boolean automatic, boolean transmit, String host, int port,
                      String passcode, double radiusKm, Coordinates fallback) {
    AprsIsSettings {
        host = host.strip();
        new AprsIsClient.Config(host, port, new Address("N0CALL", 0), enabled, transmit, passcode);
        new RangeFilter(new Coordinates(0, 0), radiusKm);
    }

    static AprsIsSettings defaults() {
        return new AprsIsSettings(false, false, false, "noam.aprs2.net", 14580, "", 100, null);
    }

    AprsIsClient.Config config(Address identity) {
        return new AprsIsClient.Config(host, port, identity, enabled, transmit, passcode);
    }

    AprsIsSettings permissions(boolean receive, boolean send) {
        return new AprsIsSettings(receive, automatic, send, host, port, passcode, radiusKm, fallback);
    }

    static AprsIsSettings load(Path file) throws IOException {
        if (Files.notExists(file)) {
            return defaults();
        }
        var values = new Properties();
        try (var in = Files.newInputStream(file)) {
            values.load(in);
            String lat = values.getProperty("latitude", "");
            String lon = values.getProperty("longitude", "");
            var fallback = lat.isEmpty() && lon.isEmpty() ? null
                    : new Coordinates(Double.parseDouble(lat), Double.parseDouble(lon));
            return new AprsIsSettings(ConnectionSettings.flag(values, "enabled", "false"),
                    ConnectionSettings.flag(values, "automatic", "false"),
                    ConnectionSettings.flag(values, "transmit", "false"), values.getProperty("host", "noam.aprs2.net"),
                    Integer.parseInt(values.getProperty("port", "14580")), values.getProperty("passcode", ""),
                    Double.parseDouble(values.getProperty("radiusKm", "100")), fallback);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid saved APRS-IS settings");
        }
    }

    void save(Path file) throws IOException {
        var values = new Properties();
        values.setProperty("enabled", Boolean.toString(enabled));
        values.setProperty("automatic", Boolean.toString(automatic));
        values.setProperty("transmit", Boolean.toString(transmit));
        values.setProperty("host", host);
        values.setProperty("port", Integer.toString(port));
        values.setProperty("passcode", passcode);
        values.setProperty("radiusKm", Double.toString(radiusKm));
        if (fallback != null) {
            values.setProperty("latitude", Double.toString(fallback.latitude()));
            values.setProperty("longitude", Double.toString(fallback.longitude()));
        }
        AtomicFile.write(file, out -> values.store(out, "TAK-X APRS-IS settings"));
    }

    @Override public String toString() { return "APRS-IS " + host + ":" + port; }
}
