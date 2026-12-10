package org.takx.aprs.plugin;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.ImageIO;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.station.StationRepository;

import static org.junit.Assert.*;

public class Phase4DataTest {
    static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void persistsPositionTimeSeparatelyFromLastHeardAndPreservesState() throws Exception {
        var repository = repositoryAt(START.plusSeconds(60));
        repository.accept(packet(START, "!4903.50N707201.75W#090/007First"));
        repository.accept(packet(START.plusSeconds(10), "!4904.50N707201.75W#Second"));
        repository.accept(packet(START.plusSeconds(20), "_10090556c220s004g005t077"));
        repository.accept(packet(START.plusSeconds(25), "T#001,001,002,003,004,005,00000000"));
        repository.accept(packet(START.plusSeconds(30), ">At base"));
        var store = new StationStore(folder.getRoot().toPath().resolve("stations.bin"));
        store.save(repository);
        var restored = repositoryAt(START.plusSeconds(120));
        assertEquals(1, store.restore(restored));
        assertEquals(1, store.restore(restored));
        var station = restored.find(new Address("N0CALL", 9)).orElseThrow();
        assertEquals(START.plusSeconds(30), station.lastHeard());
        assertEquals(START.plusSeconds(10), station.lastPositionAt());
        assertEquals(Character.valueOf('7'), station.position().symbol().overlay());
        assertEquals("At base", station.comment());
        assertEquals(2, station.track().size());
        assertEquals("077", station.weather().get(PacketEvent.WeatherField.TEMPERATURE));
        assertTrue(station.rawTelemetryReport().startsWith("T#001"));
        assertEquals(7, station.motion().speedKnots(), 0);
        assertTrue(station.path().get(0).repeated());
        assertEquals(StationRepository.Update.UPDATED, restored.accept(packet(START.plusSeconds(121), ":BLN1     :Hi")));
        assertEquals(station.position(), restored.snapshots(true).get(0).position());
    }

    @Test
    public void expiresBasedOnLastHeardAfterTwentyFourHours() throws Exception {
        var repository = repositoryAt(START.plusSeconds(60));
        repository.accept(packet(START, "!4903.50N/07201.75W>"));
        repository.accept(packet(START.plusSeconds(60), ">Recently heard"));
        var store = new StationStore(folder.getRoot().toPath().resolve("stations.bin"));
        store.save(repository);
        assertEquals(1, store.restore(repositoryAt(START.plus(Duration.ofHours(24)).plusSeconds(60))));
        assertEquals(0, store.restore(repositoryAt(START.plus(Duration.ofHours(24)).plusSeconds(61))));
    }

    @Test
    public void rejectsTruncatedSnapshotWithoutPartiallyRestoring() throws Exception {
        var file = folder.getRoot().toPath().resolve("stations.bin");
        var store = new StationStore(file);
        var source = repositoryAt(START);
        source.accept(packet(START, "!4903.50N/07201.75W>"));
        store.save(source);
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(bytes, bytes.length - 2));
        var destination = repositoryAt(START);
        assertThrows(java.io.IOException.class, () -> store.restore(destination));
        assertTrue(destination.snapshots(true).isEmpty());
    }

    @Test
    public void loadsOriginalArtworkAndRendersDistinctOverlayGlyphs() throws Exception {
        for (int table = 0; table <= 1; table++) {
            for (int index = 0; index < 96; index++) {
                String path = String.format(java.util.Locale.ROOT, "/aprs/table%d/symbol_%02d.png", table, index);
                try (var input = AprsIcons.class.getResourceAsStream(path)) {
                    assertNotNull(path, input);
                    var image = ImageIO.read(input);
                    assertNotNull(path, image);
                    assertEquals(64, image.getWidth());
                    assertEquals(64, image.getHeight());
                }
            }
        }
        var icons = new AprsIcons();
        var primary = icons.image(new Symbol('/', '>', null, '/'));
        var alternate = icons.image(new Symbol('\\', '>', null, '\\'));
        assertSame(primary, icons.image(null));
        assertFalse(Arrays.equals(pixels(primary), pixels(alternate)));
        var alpha = icons.image(new Symbol('\\', '#', 'A', 'A'));
        var numeric = icons.image(new Symbol('\\', '#', '7', '7'));
        assertFalse(Arrays.equals(pixels(alpha), pixels(numeric)));
        assertFalse(Arrays.equals(pixels(alpha), pixels(icons.image(new Symbol('\\', '#', null, '\\')))));
        assertSame(numeric, icons.image(new Symbol('\\', '#', '7', 'h')));
    }

    @Test
    public void keepsAndFiltersMalformedAndUnsupportedMonitorEvents() {
        var monitor = new PacketMonitor(2);
        var first = packet(START, ">First");
        var unsupported = packet(START, ":BLNAWX   :Hi");
        var malformed = AprsReceiver.decode(START, 1, new byte[]{0x01, 0x02});
        for (PacketEvent event : List.of(first, unsupported, malformed)) {
            monitor.receive(event);
        }
        assertEquals(List.of(unsupported, malformed), monitor.snapshot());
        assertEquals(3, monitor.revision());
        assertEquals("N0CALL-9>APRS,WIDE1-1*::BLNAWX   :Hi", PacketMonitor.raw(unsupported));
        assertEquals("0102", PacketMonitor.raw(malformed));
        assertTrue(PacketMonitor.matches(malformed, "malformed"));
        assertTrue(PacketMonitor.matches(unsupported, "N0call"));
        assertFalse(PacketMonitor.matches(unsupported, "malformed"));
    }

    @Test
    public void roundTripsConnectionSettingsAndValidatesInputs() throws Exception {
        var file = folder.getRoot().toPath().resolve("connection.properties");
        assertEquals(8000, ConnectionSettings.load(file).port());
        assertFalse(ConnectionSettings.load(file).enabled());
        var settings = new ConnectionSettings(" raspberrypi.local ", 8012, true, false, 7);
        settings.save(file);
        assertEquals(settings, ConnectionSettings.load(file));
        assertFalse(settings.config().autoReconnect());
        assertEquals(Duration.ofSeconds(7), settings.config().reconnectDelay());
        assertThrows(IllegalArgumentException.class, () -> new ConnectionSettings("", 8000, true, true, 5));
        assertThrows(IllegalArgumentException.class, () -> new ConnectionSettings("pi", 65536, true, true, 5));
    }

    static StationRepository repositoryAt(Instant time) {
        return new StationRepository(Clock.fixed(time, ZoneOffset.UTC), StationRepository.Config.defaults());
    }

    static PacketEvent packet(Instant time, String information) {
        byte[] header = HexFormat.of().parseHex("82a0a4a64040e09c608682989872ae92888a6240e303f0");
        byte[] body = information.getBytes(StandardCharsets.ISO_8859_1);
        byte[] raw = Arrays.copyOf(header, header.length + body.length);
        System.arraycopy(body, 0, raw, header.length, body.length);
        return AprsReceiver.decode(time, 0, raw);
    }

    private static int[] pixels(java.awt.image.BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }
}
