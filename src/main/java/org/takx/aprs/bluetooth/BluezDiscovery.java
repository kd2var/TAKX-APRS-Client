package org.takx.aprs.bluetooth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Linux Bluetooth discovery through BlueZ. Pairing remains under desktop control. */
public final class BluezDiscovery {
    private static final Pattern DEVICE = Pattern.compile(
            "^(?:\\[NEW]\\s+)?Device\\s+((?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2})(?:\\s+(.*))?$");
    private static final Pattern ESCAPE = Pattern.compile("\\x1b\\[[0-?]*[ -/]*[@-~]");

    private BluezDiscovery() {}

    public record Device(String address, String name) {
        @Override public String toString() { return address + (name.isBlank() ? "" : "  " + name); }
    }

    public static List<Device> scan() throws IOException, InterruptedException {
        if (!"Linux".equals(System.getProperty("os.name"))) {
            throw new IOException("Bluetooth discovery requires Linux and BlueZ");
        }
        var seen = new LinkedHashMap<String, Device>();
        for (var device : parse(run("scan", "bredr"))) {
            seen.put(device.address(), device);
        }
        for (var device : parse(run("devices", "Paired"))) {
            seen.put(device.address(), device);
        }
        return List.copyOf(seen.values());
    }

    static List<Device> parse(List<String> lines) {
        var devices = new LinkedHashMap<String, Device>();
        for (String line : lines) {
            var match = DEVICE.matcher(ESCAPE.matcher(line).replaceAll("").strip());
            if (match.matches()) {
                String address = match.group(1).toUpperCase(Locale.ROOT);
                String name = match.group(2) == null ? "" : match.group(2).strip();
                devices.compute(address, (key, previous) -> previous != null && name.isBlank()
                        ? previous : new Device(key, name));
            }
        }
        return List.copyOf(devices.values());
    }

    private static List<String> run(String... operation) throws IOException, InterruptedException {
        Path capture = Files.createTempFile("takx-aprs-bluez-", ".log");
        Process process = null;
        try {
            var args = new ArrayList<>(List.of("bluetoothctl", "--timeout", "6"));
            args.addAll(List.of(operation));
            try {
                process = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(capture.toFile()).start();
            } catch (IOException failure) {
                throw new IOException("Could not start bluetoothctl. Check that BlueZ is installed.", failure);
            }
            if (!process.waitFor(9, TimeUnit.SECONDS)) {
                throw new IOException("BlueZ discovery timed out");
            }
            List<String> lines;
            try (var input = Files.newBufferedReader(capture)) {
                lines = input.lines().limit(2048).toList();
            }
            var error = lines.stream().map(line -> ESCAPE.matcher(line).replaceAll("").strip())
                    .filter(line -> line.contains("No default controller") || line.startsWith("Failed")
                            || line.contains("Waiting to connect to bluetoothd")).findFirst();
            boolean scanStarted = "scan".equals(operation[0])
                    && lines.stream().anyMatch(line -> line.contains("Discovery started"));
            if (error.isPresent() || process.exitValue() != 0 && !scanStarted) {
                throw new IOException(error.orElse("BlueZ discovery unavailable. Check the Bluetooth service and adapter."));
            }
            return lines;
        } finally {
            try {
                if (process != null) {
                    if (process.isAlive()) process.destroyForcibly();
                    try (var stdin = process.getOutputStream()) {
                        if (!process.waitFor(500, TimeUnit.MILLISECONDS))
                            System.getLogger(BluezDiscovery.class.getName()).log(System.Logger.Level.WARNING,
                                    "Bluetooth discovery helper did not terminate");
                    }
                }
            } finally {
                Files.deleteIfExists(capture);
            }
        }
    }
}
