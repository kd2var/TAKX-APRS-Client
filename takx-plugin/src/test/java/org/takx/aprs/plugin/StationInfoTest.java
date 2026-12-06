package org.takx.aprs.plugin;

import java.nio.file.Files;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.receive.PacketEvent.WeatherField;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.*;

public class StationInfoTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void weatherFieldsUnitsTimestampsAndMissingValuesSurviveRestart() throws Exception {
        var repository = repositoryAt(START.plusSeconds(4_000));
        repository.accept(packet(START, "!4903.50N707201.75W#090/008/A=000100Position"));
        var weather = packet(START.plusSeconds(1), "_01010000c220s005g010t-04r012p035P009h00b10132l012s001#456WX");
        assertEquals("WX", weather.comment());
        assertEquals("01010000", weather.weatherReportTime());
        assertEquals("1012", weather.weather().get(WeatherField.LUMINOSITY));
        repository.accept(weather);

        var newerWeather = packet(START.plusSeconds(3_900), "_01010105c...s...g...t032h..b.....r...");
        assertEquals(1, newerWeather.weather().size());
        repository.accept(newerWeather);
        repository.accept(packet(START.plusSeconds(3_901), ">At the trailhead"));
        var store = new StationStore(folder.getRoot().toPath().resolve("stations.bin"));
        store.save(repository);
        var restored = repositoryAt(START.plusSeconds(4_000));
        store.restore(restored);
        var station = restored.snapshots(true).get(0);

        assertEquals(START, station.lastPositionAt());
        assertEquals(START.plusSeconds(3_901), station.lastHeard());
        assertEquals(START.plusSeconds(3_900), station.weatherTiming().lastReceivedAt());
        assertEquals(START.plusSeconds(1), station.weatherTiming().fieldTimes().get(WeatherField.WIND_SPEED));
        assertEquals(START.plusSeconds(3_900), station.weatherTiming().fieldTimes().get(WeatherField.TEMPERATURE));
        assertEquals(PacketEvent.Type.STATUS, station.reception().type());

        String text = StationInfoPanel.format(station, START.plusSeconds(4_000), 1.2, StationSettings.Units.MILES);
        for (String line : new String[]{
                "Callsign: N0CALL", "SSID: 9", "Overlay: 7", "Latitude: 49.058333°", "Altitude: 30.5 m",
                "Speed: 9.2 mph", "Course: 90°", "Distance from self: 1.2 mi", "Destination: APRS",
                "Digipeater path: WIDE1-1*", "APRS comment: At the trailhead",
                "Last position received: " + LocalTimeDisplay.format(START), "Last heard: " + LocalTimeDisplay.format(START.plusSeconds(3_901)),
                "Last packet received: " + LocalTimeDisplay.format(START.plusSeconds(3_901)), "Last packet type: STATUS",
                "Transmitted timestamp: 01010105 (MMDDHHMM UTC)",
                "Temperature: 32 °F — " + START.plusSeconds(3_900),
                "Wind speed: 5.0 mph — " + START.plusSeconds(1) + " (stale)",
                "Wind direction: 220°", "Wind gust: 10 mph", "Humidity: 100%",
                "Barometric pressure: 1013.2 hPa", "0.12 in", "0.35 in", "0.09 in",
                "Luminosity: 1012 W/m²", "Snow in last 24 hours: 1 in", "Raw rain counter: 456 counts"
        }) {
            assertTrue(line, text.contains(line));
        }
    }

    @Test
    public void positionedWeatherKeepsWindSeparateFromMovementAndRejectsInvalidReports() {
        var repository = repositoryAt(START);
        var wx = packet(START, "@010000z4903.50N/07201.75W_220/025g030t-04L500");
        assertEquals("kn", wx.weather().get(WeatherField.WIND_SPEED_UNIT));
        assertEquals("-04", wx.weather().get(WeatherField.TEMPERATURE));
        repository.accept(wx);
        var station = repository.snapshots(true).get(0);
        assertNull(station.motion().speedKnots());
        assertNull(station.motion().courseDegrees());
        String text = StationInfoPanel.format(station, START, null, StationSettings.Units.KILOMETERS);
        assertTrue(text.contains("Speed: Not reported"));
        assertTrue(text.contains("Wind speed: 25.0 kn"));
        assertTrue(text.contains("Temperature: -4 °F"));
        assertTrue(text.contains("Humidity: Not reported"));
        assertTrue(text.contains("Transmitted timestamp: 010000z (DDHHMM UTC)"));
        assertEquals(PacketEvent.Type.WEATHER, packet(START, "=/5L!!<*e7_7P[g006t072").type());
        assertEquals("kn", packet(START, "=/5L!!<*e7_7P[g006t072").weather().get(WeatherField.WIND_SPEED_UNIT));
        assertNotNull(packet(START, "_nonsense").error());
        assertEquals(PacketEvent.Type.POSITION, packet(START, "!4903.50N/07201.75W>Regular t123").type());
    }

    @Test
    public void displaysReportedZeroSpeedInBothUnits() {
        var repository = repositoryAt(START);
        repository.accept(packet(START, "!4903.50N/07201.75W>000/000"));
        var station = repository.snapshots(true).get(0);
        assertEquals(0.0, station.motion().speedKnots(), 0.0);
        assertTrue(StationInfoPanel.format(station, START, null, StationSettings.Units.MILES)
                .contains("Speed: 0.0 mph"));
        assertTrue(StationInfoPanel.format(station, START, null, StationSettings.Units.KILOMETERS)
                .contains("Speed: 0.0 km/h"));
    }

    @Test
    public void readsVersionOneCacheWithoutInventingReceptionOrWeatherTimes() throws Exception {
        var file = folder.getRoot().toPath().resolve("stations.bin");
        try (var input = getClass().getResourceAsStream("/stations-v1.bin")) {
            assertNotNull(input);
            Files.copy(input, file);
        }
        var repository = repositoryAt(START.plusSeconds(10));
        assertEquals(1, new StationStore(file).restore(repository));
        var station = repository.snapshots(true).get(0);
        assertEquals("077", station.weather().get(WeatherField.TEMPERATURE));
        assertNull(station.weatherTiming().lastReceivedAt());
        assertNull(station.reception());
        assertTrue(StationInfoPanel.format(station, START, null, StationSettings.Units.KILOMETERS).contains("77 °F — reception time not recorded"));
    }
}
