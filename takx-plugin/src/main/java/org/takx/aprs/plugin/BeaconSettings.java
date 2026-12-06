package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Properties;

import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.core.PositionBeacon.Content;

record BeaconSettings(String callsign, int ssid, boolean automatic, int intervalSeconds, char table, char code,
                      Character overlay, String comment, String destination, String path) {
    private static final String DEFAULT_DESTINATION = "APZTKX";
    private static final String DEFAULT_PATH = "WIDE1-1,WIDE2-1";

    BeaconSettings {
        callsign = callsign.strip().toUpperCase(Locale.ROOT);
        destination = destination.strip().toUpperCase(Locale.ROOT);
        path = path.strip().toUpperCase(Locale.ROOT);
        if (intervalSeconds < 30 || intervalSeconds > 86_400) {
            throw new IllegalArgumentException("Beacon interval must be 30–86400 seconds");
        }
        // A blank identity can be saved only while disabled. Validate the other fields even then.
        validate(callsign.isEmpty() && !automatic ? "N0CALL" : callsign, ssid, destination, path,
                symbol(table, code, overlay), comment);
    }

    static BeaconSettings defaults() {
        return new BeaconSettings("", 0, false, 600, '/', '-', null, "", DEFAULT_DESTINATION, DEFAULT_PATH);
    }

    Symbol symbol() { return symbol(table, code, overlay); }
    Duration interval() { return Duration.ofSeconds(intervalSeconds); }

    Content content() {
        return validate(callsign, ssid, destination, path, symbol(), comment);
    }

    private static Symbol symbol(char table, char code, Character overlay) {
        return new Symbol(table, code, overlay, overlay == null ? table : overlay);
    }

    private static Content validate(String callsign, int ssid, String destination, String path,
                                    Symbol symbol, String comment) {
        if (callsign.isBlank()) {
            throw new IllegalArgumentException("Enter your APRS callsign before transmitting");
        }
        return new Content(new Address(callsign, ssid), PositionBeacon.parseAddress(destination),
                PositionBeacon.parsePath(path), symbol, comment);
    }

    static BeaconSettings load(Path file) throws IOException {
        if (Files.notExists(file)) {
            return defaults();
        }
        var props = new Properties();
        try (var input = Files.newInputStream(file)) {
            props.load(input);
            String overlay = props.getProperty("overlay", "");
            String destination = props.getProperty("destination", DEFAULT_DESTINATION);
            return new BeaconSettings(props.getProperty("callsign", ""),
                    Integer.parseInt(props.getProperty("ssid", "0")),
                    ConnectionSettings.flag(props, "automatic", "false"),
                    Integer.parseInt(props.getProperty("intervalSeconds", "600")),
                    character(props.getProperty("table", "/")), character(props.getProperty("code", "-")),
                    overlay.isEmpty() ? null : character(overlay), props.getProperty("comment", ""),
                    destination.isBlank() ? DEFAULT_DESTINATION : destination,
                    props.getProperty("path", DEFAULT_PATH));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid saved beacon settings", invalid);
        }
    }

    private static char character(String value) {
        if (value.length() != 1) {
            throw new IllegalArgumentException("Expected a single symbol or overlay character");
        }
        return value.charAt(0);
    }

    void save(Path file) throws IOException {
        var props = new Properties();
        props.setProperty("callsign", callsign);
        props.setProperty("ssid", Integer.toString(ssid));
        props.setProperty("automatic", Boolean.toString(automatic));
        props.setProperty("intervalSeconds", Integer.toString(intervalSeconds));
        props.setProperty("table", Character.toString(table));
        props.setProperty("code", Character.toString(code));
        props.setProperty("overlay", overlay == null ? "" : overlay.toString());
        props.setProperty("comment", comment);
        props.setProperty("destination", destination);
        props.setProperty("path", path);
        AtomicFile.write(file, output -> props.store(output, "TAK-X APRS beacon"));
    }
}
