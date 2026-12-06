package org.takx.aprs.core;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.Test;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.station.StationRepository;
import org.takx.aprs.station.StationRepository.Update;

import static org.junit.Assert.*;

public class StationRepositoryTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");
    private static final String POSITION = "!4903.50N/07201.75W>";
    private static final Ax25Decoder.Address STATION = new Ax25Decoder.Address("N0CALL", 9);

    private final TestClock clock = new TestClock();
    private final StationRepository stations = new StationRepository(clock, new StationRepository.Config(
            Duration.ofSeconds(60), Duration.ofSeconds(120), Duration.ofSeconds(10), 3, 2));

    @Test
    public void upsertsByCallsignAndSsidAndUpdatesOverlayCommentAndMotion() {
        assertEquals(Update.CREATED, submit(9, POSITION + "090/015first"));
        clock.at(5);
        assertEquals(Update.UPDATED, submit(9, "!4904.00N707201.75W#second"));
        assertEquals(Update.CREATED, submit(8, POSITION));
        assertEquals(2, stations.snapshots(false).size());
        var station = station();
        assertEquals(START, station.firstHeard());
        assertEquals(START.plusSeconds(5), station.lastPositionAt());
        assertEquals(49.06666667, station.position().latitude(), 0.000001);
        assertEquals(Character.valueOf('7'), station.position().symbol().overlay());
        assertEquals("second", station.comment());
        assertEquals(Integer.valueOf(90), station.motion().courseDegrees());
        assertEquals(15, station.motion().speedKnots(), 0);
        assertEquals(2, station.track().size());
    }

    @Test
    public void mergesPositionlessMetadataAndPreservesCoordinatesAndSymbol() {
        submit(9, POSITION + "first");
        clock.at(2);
        submit(9, "_10090556c220s004g005t077");
        clock.at(3);
        submit(9, ">Away");
        var station = station();
        assertEquals(START, station.lastPositionAt());
        assertEquals(START.plusSeconds(3), station.lastHeard());
        assertEquals(49.05833333, station.position().latitude(), 0.000001);
        assertEquals('>', station.position().symbol().code());
        assertEquals("Away", station.comment());
        assertEquals("077", station.weather().get(PacketEvent.WeatherField.TEMPERATURE));
        assertEquals(1, station.track().size());
    }

    @Test
    public void deduplicatesViaDifferentPathsButStillRecordsReceptionAndLatestPath() {
        submit(9, POSITION + "first", "WIDE1-1");
        clock.at(4);
        submit(9, ">Away");
        clock.at(5);
        assertEquals(Update.DUPLICATE, submit(9, POSITION + "first", "WIDE1-1*"));
        var station = station();
        assertTrue(station.path().get(0).repeated());
        assertEquals("Away", station.comment());
        assertEquals(START.plusSeconds(5), station.lastHeard());
        assertEquals(2, station.history().size());
        assertEquals(1, station.track().size());
        clock.at(11);
        assertEquals(Update.UPDATED, submit(9, POSITION + "first"));
        assertEquals(3, station().history().size());
        assertEquals(1, station().track().size());
    }

    @Test
    public void boundsHistoryAndIgnoresLateOrMalformedEvents() {
        for (int index = 0; index < 5; index++) {
            clock.at(index);
            submit(9, "!490" + index + ".50N/07201.75W>");
        }
        assertEquals(3, station().history().size());
        assertEquals(2, station().track().size());
        assertEquals(START.plusSeconds(3), station().track().get(0).receivedAt());
        clock.at(2);
        assertEquals(Update.IGNORED, submit(9, ">Late"));
        clock.at(5);
        assertEquals(Update.IGNORED, submit(9, "!Bad"));
        assertEquals(START.plusSeconds(4), station().lastHeard());
    }

    @Test
    public void separatesStaleVisibilityFromExpirationAndSupportsReconciliation() {
        submit(9, POSITION);
        clock.at(60);
        assertFalse(station().stale());
        clock.at(61);
        assertTrue(stations.snapshots(false).isEmpty());
        assertTrue(station().stale());
        stations.setStaleAfter(Duration.ofSeconds(90));
        assertEquals(1, stations.snapshots(false).size());
        clock.at(121);
        assertEquals(1, stations.expire());
        assertTrue(stations.snapshots(true).isEmpty());
    }

    @Test
    public void objectPositionsDoNotMoveSourceStationAndMicETelemetrySurvivesUpdates() {
        PacketEvent micE = AprsReceiver.decode(clock.instant(), 0,
                Ax25DecoderTest.wire("T2SP0W", 0, "N0CALL", 9, "'c_Vm6hk7`FE01"));
        stations.accept(micE);
        clock.at(1);
        submit(9, ";Aid Post *092345z" + POSITION.substring(1));
        assertEquals(42.501166667, station().position().latitude(), 0.000001);
        clock.at(2);
        stations.accept(AprsReceiver.decode(clock.instant(), 0,
                Ax25DecoderTest.wire("T2SP0W", 0, "N0CALL", 9, "`c_Vm6hk/")));
        assertEquals(java.util.List.of(254, 1), station().micETelemetry());
        assertEquals(AprsDecoder.MicEVariant.CURRENT, station().micE().variant());
        assertEquals(1, station().track().size());
    }

    @Test
    public void retainsRawDedicatedTelemetryBeyondThePacketHistoryWindow() {
        submit(9, POSITION);
        clock.at(1);
        String telemetry = "T#001,001,002,003,004,005,00000000";
        assertEquals(Update.UPDATED, submit(9, telemetry));
        for (int index = 2; index <= 4; index++) {
            clock.at(index);
            submit(9, ">Status " + index);
        }
        assertEquals(telemetry, station().rawTelemetryReport());
        assertTrue(station().history().stream().noneMatch(event -> event.type() == PacketEvent.Type.TELEMETRY));
        assertNotNull(station().position());
    }

    private Update submit(int ssid, String body, String... repeaters) {
        return stations.accept(AprsReceiver.decode(clock.instant(), 0,
                Ax25DecoderTest.wire("APRS", 0, "N0CALL", ssid, body, repeaters)));
    }

    private StationRepository.Station station() {
        return stations.find(STATION).orElseThrow();
    }

    private static final class TestClock extends Clock {
        private Instant now = START;
        void at(long seconds) { now = START.plusSeconds(seconds); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}
