package org.takx.aprs.plugin;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.station.StationRepository;
import org.takx.aprs.station.StationRepository.Station;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.*;

public class Phase42Test {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void reloadsStationSettingsAndBeaconSettingsInFreshSession() throws Exception {
        var data = folder.getRoot().toPath();
        var stationSettings = new StationSettings(12, 80, true, false, StationSettings.Sort.DISTANCE,
                StationSettings.Units.KILOMETERS);
        var beacon = configured(false);
        try (var session = new PluginSession(data, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            session.configureStations(stationSettings);
            session.configureBeacon(beacon);
        }
        try (var restarted = new PluginSession(data, Clock.fixed(START, ZoneOffset.UTC))) {
            restarted.start();
            assertEquals(stationSettings, restarted.stationSettings());
            assertEquals(beacon, restarted.beaconSettings());
            assertNull(restarted.beaconState().next());
        }
        assertEquals(30, StationSettings.defaults().staleMinutes());
        assertEquals(1440, StationSettings.defaults().retentionMinutes());
        assertEquals("WIDE1-1,WIDE2-1", BeaconSettings.defaults().path());
    }

    @Test
    public void appliesStaleVisibilityWithoutDeletingAndExpiresUsingLastHeard() {
        var clock = new TestClock();
        var repo = new StationRepository(clock, StationRepository.Config.defaults());
        var settings = new StationSettings(1, 3, true, false, StationSettings.Sort.DISTANCE, StationSettings.Units.MILES);
        repo.setRetention(settings.staleAfter(), settings.expireAfter());
        repo.accept(packet(START, "!4903.50N/07201.75W>Here"));
        clock.time(40);
        repo.accept(packet(clock.instant(), ">Latest"));
        clock.time(101);
        assertTrue(repo.snapshots(true).get(0).stale());
        assertTrue(settings.onMap(repo.snapshots(true)).isEmpty());
        assertTrue(settings.rows(repo.snapshots(true), null).isEmpty());
        assertEquals(1, StationSettings.defaults().onMap(repo.snapshots(true)).size());
        assertEquals(1, StationSettings.defaults().rows(repo.snapshots(true), null).size());
        assertEquals("Latest", repo.snapshots(true).get(0).comment());
        clock.time(220);
        assertEquals(1, repo.snapshots(true).size());
        clock.time(221);
        assertEquals(1, repo.expire());
        assertTrue(repo.snapshots(true).isEmpty());
    }

    @Test
    public void sortsByAllFourFieldsAndHandlesMissingDistanceReference() {
        var a = station("Z9AAA", 4, 40, 1);
        var b = station("A1BBB", 10, 20, 8);
        var c = station("M3CCC", 6, 30, 4);
        var list = List.of(a, b, c);
        var self = new Coordinates(0, 0);
        assertEquals(List.of(a, c, b), order(list, StationSettings.Sort.LAST_HEARD, self));
        assertEquals(List.of(a, c, b), order(list, StationSettings.Sort.DISTANCE, self));
        assertEquals(List.of(b, c, a), order(list, StationSettings.Sort.CALLSIGN, self));
        assertEquals(List.of(b, c, a), order(list, StationSettings.Sort.LAST_POSITION, self));
        assertEquals(List.of(a, c, b), order(list, StationSettings.Sort.DISTANCE, null));
        assertEquals(List.of(b, c, a), order(list, StationSettings.Sort.DISTANCE, new Coordinates(0, 9)));
        var miles = preferences(StationSettings.Sort.DISTANCE, StationSettings.Units.MILES);
        var km = preferences(StationSettings.Sort.DISTANCE, StationSettings.Units.KILOMETERS);
        assertNull(km.rows(list, null).get(0).distance());
        assertEquals(miles.rows(list, self).get(0).distance() * 1.609344, km.rows(list, self).get(0).distance(), 1e-9);
    }

    @Test
    public void validatesManualIdentityIntervalSsidAndPath() {
        assertThrows(IllegalArgumentException.class, () -> BeaconSettings.defaults().content());
        assertThrows(IllegalArgumentException.class, () -> settings("BAD", 0, 30, "APRS", "", null));
        assertThrows(IllegalArgumentException.class, () -> settings("N0CALL", 16, 30, "APRS", "", null));
        assertThrows(IllegalArgumentException.class, () -> settings("N0CALL", 0, 29, "APRS", "", null));
        assertThrows(IllegalArgumentException.class, () -> settings("N0CALL", 0, 30, "TOOLONG", "", null));
        assertThrows(IllegalArgumentException.class, () -> settings("N0CALL", 0, 30, "APRS", "WIDE2-16", null));
        assertThrows(IllegalArgumentException.class, () -> settings("N0CALL", 0, 30, "APRS", "", '!'));
        assertEquals(Character.valueOf('7'), settings("n0call", 3, 30, "aprs", "", '7').content().symbol().overlay());
    }

    @Test
    public void manualSendWorksWhileDisabledAndSuppressesOverlapsAndFastClicks() {
        var clock = new TestClock();
        var tasks = new ArrayDeque<Runnable>();
        var scheduler = new BeaconScheduler(clock, tasks::addLast);
        var link = new MockLink();
        scheduler.configure(configured(false));
        var position = new Coordinates(0, 1);
        scheduler.tick(position, link);
        assertTrue(tasks.isEmpty());
        scheduler.sendNow(position, link);
        scheduler.sendNow(position, link);
        assertEquals(1, tasks.size());
        assertEquals(BeaconScheduler.Stage.GENERATED, scheduler.state().stage());
        tasks.remove().run();
        scheduler.sendNow(position, link);
        assertTrue(tasks.isEmpty());
        assertEquals(1, link.frames.size());
        assertEquals(START, scheduler.state().lastSubmitted());
        assertEquals(BeaconScheduler.Stage.SUBMITTED_UNCONFIRMED, scheduler.state().stage());
        assertTrue(scheduler.state().message().contains("queue acceptance and RF unconfirmed"));
        assertNull(scheduler.state().next());
        assertEquals("!0000.00N700100.00E#Testing", link.frames.get(0).information());
    }

    @Test
    public void automaticScheduleWaitsForPositionAndReconnectAndCancelsOnDisable() {
        var clock = new TestClock();
        var tasks = new ArrayDeque<Runnable>();
        var scheduler = new BeaconScheduler(clock, tasks::addLast);
        var link = new MockLink();
        var own = new Coordinates(10, 20);
        scheduler.configure(configured(true));
        assertEquals(START.plusSeconds(60), scheduler.state().next());
        clock.time(59);
        scheduler.tick(own, link);
        assertTrue(tasks.isEmpty());
        clock.time(60);
        scheduler.tick(null, link);
        assertEquals(BeaconScheduler.Stage.WAITING, scheduler.state().stage());
        assertTrue(tasks.isEmpty());
        link.connected = false;
        scheduler.tick(own, link);
        assertTrue(tasks.isEmpty());
        clock.time(80);
        link.connected = true;
        scheduler.tick(own, link);
        assertEquals(1, tasks.size());
        tasks.remove().run();
        assertEquals(1, link.frames.size());
        assertEquals(START.plusSeconds(140), scheduler.state().next());
        clock.time(140);
        scheduler.tick(own, link);
        scheduler.configure(configured(false));
        tasks.remove().run();
        assertEquals(1, link.frames.size());
        assertNull(scheduler.state().next());
    }

    @Test
    public void handlesPositionAndConnectionErrorsWithoutClaimingAcceptanceOrRf() {
        var clock = new TestClock();
        var link = new MockLink();
        var scheduler = new BeaconScheduler(clock, Runnable::run);
        scheduler.configure(configured(false));
        scheduler.sendNow(null, link);
        assertTrue(scheduler.state().message().contains("position unavailable"));
        link.connected = false;
        scheduler.sendNow(new Coordinates(10, 20), link);
        assertTrue(scheduler.state().message().contains("disconnected"));
        link.connected = true;
        link.fail = true;
        scheduler.sendNow(new Coordinates(10, 20), link);
        assertEquals(BeaconScheduler.Stage.FAILED, scheduler.state().stage());
        assertNull(scheduler.state().lastSubmitted());
        assertTrue(link.frames.isEmpty());
    }

    private static BeaconSettings configured(boolean enabled) {
        return new BeaconSettings("N0CALL", 9, enabled, 60, '\\', '#', '7', "Testing", "APRS", "WIDE1-1");
    }

    private static BeaconSettings settings(String call, int ssid, int interval, String dest, String path, Character overlay) {
        return new BeaconSettings(call, ssid, false, interval, '\\', '#', overlay, "", dest, path);
    }

    private static StationSettings preferences(StationSettings.Sort sort, StationSettings.Units units) {
        return new StationSettings(30, 1440, false, true, sort, units);
    }

    private static List<Station> order(List<Station> stations, StationSettings.Sort sort, Coordinates own) {
        return preferences(sort, StationSettings.Units.MILES).rows(stations, own).stream()
                .map(StationSettings.Row::station).toList();
    }

    private static Station station(String callsign, int positionAt, int heard, int longitude) {
        var start = repositoryAt(START);
        start.accept(packet(START, "!4903.50N/07201.75W>"));
        var seed = start.snapshots(true).get(0);
        var position = new AprsDecoder.Position(0, longitude, 0, seed.position().symbol(), null, null, null, null);
        return new Station(new Ax25Decoder.Address(callsign, 0), START, START.plusSeconds(heard),
                START.plusSeconds(positionAt), position, seed.motion(), seed.comment(), seed.path(), seed.weather(),
                null, List.of(), null, false, List.of(), List.of(), null, seed.weatherTiming());
    }

    private static final class TestClock extends Clock {
        private Instant now = START;
        void time(long seconds) { now = START.plusSeconds(seconds); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }

    private static final class MockLink implements BeaconScheduler.Link {
        boolean connected = true;
        boolean fail;
        final List<PositionBeacon> frames = new ArrayList<>();
        @Override public boolean ready() { return connected; }
        @Override public void submit(PositionBeacon beacon) throws IOException {
            if (fail) {
                throw new IOException("socket closed during write");
            }
            frames.add(beacon);
        }
    }
}
