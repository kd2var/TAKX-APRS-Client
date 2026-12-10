package org.takx.aprs.plugin;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsBroadcast.Bulletin;
import org.takx.aprs.core.AprsBroadcast.Kind;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.kiss.KissCodec;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.transport.RfFrame;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class BroadcastTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static final BeaconSettings BEACON = new BeaconSettings("N1OWN", 15, false, 600,
            '/', '>', null, "", "APZTKX", "WIDE1-1,WIDE2-1");
    private static final Bulletin GENERAL = new Bulletin(Kind.GENERAL, "1", "", "Net opens at 8");
    private static final Bulletin UPDATE = new Bulletin(Kind.GENERAL, "1", "", "Net opens at 9");
    private final MutableClock clock = new MutableClock();

    @Test
    public void coalescesReplacesPersistsAndLocallyDeletesBulletins() throws Exception {
        var file = folder.getRoot().toPath().resolve("broadcasts.properties");
        var store = new BroadcastStore(file, clock);
        store.receive(GENERAL, "N0CALL-9", START, "AGWPE");
        store.receive(GENERAL, "N0CALL-9", START.plusSeconds(1), "APRS-IS");
        store.receive(GENERAL, "N0CALL-9", START.plusSeconds(2), "KISS TCP");
        store.receive(UPDATE, "N0CALL-9", START.plusSeconds(3), "Bluetooth KISS");
        store.receive(GENERAL, "N0CALL-10", START, "APRS-IS");
        store.receive(GENERAL, "N2CALL", START, "APRS-IS");
        assertEquals(3, store.snapshot().received().size());
        var row = store.snapshot().received().get(0);
        assertEquals(UPDATE, row.bulletin());
        assertEquals("N0CALL-9", row.key().sender());
        assertEquals(START, row.first());
        assertEquals(START.plusSeconds(3), row.recent());
        assertEquals(Set.of("AGWPE", "APRS-IS", "KISS TCP", "Bluetooth KISS"), row.transports());
        store.configureBulletins(2, "ares, WX");
        var reopened = new BroadcastStore(file, clock);
        reopened.restore();
        assertEquals(store.snapshot(), reopened.snapshot());
        assertEquals(Set.of("ARES", "WX"), reopened.snapshot().bulletinGroups());
        reopened.delete(Set.of(row.key()));
        assertEquals(2, reopened.snapshot().received().size());
        reopened.delete(null);
        assertTrue(reopened.snapshot().received().isEmpty());
    }

    @Test
    public void expirationUsesLatestReceiptAndSurvivesRestart() throws Exception {
        var file = folder.getRoot().toPath().resolve("broadcasts.properties");
        var store = new BroadcastStore(file, clock);
        assertEquals(30, store.snapshot().retention());
        store.configureBulletins(1, "");
        store.receive(GENERAL, "N0CALL", START, "AGWPE");
        store.receive(GENERAL, "N1CALL", START.plusSeconds(60), "AGWPE");
        clock.now = START.plus(Duration.ofDays(1)).plusSeconds(1);
        store.expire();
        assertEquals(List.of("N1CALL"), store.snapshot().received().stream().map(row -> row.key().sender()).toList());
        clock.now = clock.now.plusSeconds(100);
        var restored = new BroadcastStore(file, clock);
        restored.restore();
        assertTrue(restored.snapshot().received().isEmpty());
    }

    @Test
    public void groupFilteringDuplicateHandlingAndPersistenceUseExplicitSubscriptions() throws Exception {
        var file = folder.getRoot().toPath().resolve("broadcasts.properties");
        var store = new BroadcastStore(file, clock);
        store.configureGroup(null, "Skywarn", true);
        store.configureGroup(null, "ARES", false);
        store.receiveGroup(message("N0CALL-9>APRS::ARES     :Disabled"), START);
        store.receiveGroup(message("N0CALL-9>APRS::WX       :Unconfigured"), START);
        store.receiveGroup(message("N0CALL-9>APRS::SKYWARN  :ack12"), START);
        store.receiveGroup(message("N0CALL-9>APRS::SKYWARN  :rej12"), START);
        store.receiveGroup(message("N0CALL-9>APRS::SKYWARN  :Report{12"), START);
        store.receiveGroup(message("IGATE>APRS:}N0CALL-9>APRS,TCPIP,IGATE*::SKYWARN  :Report{12}34"), START.plusSeconds(5));
        assertEquals(List.of(new BroadcastStore.GroupMessage("SKYWARN", "N0CALL-9", "Report", "12", START, false)),
                store.snapshot().history());
        assertThrows(IllegalArgumentException.class, () -> store.configureGroup(null, "WXBOT", true));
        store.configureGroup("ARES", "ARES-WEST", true);
        var restored = new BroadcastStore(file, clock);
        restored.restore();
        assertEquals(store.snapshot(), restored.snapshot());
        restored.configureGroup("SKYWARN", null, false);
        assertEquals(1, restored.snapshot().history().size());
        assertFalse(restored.snapshot().groups().containsKey("SKYWARN"));
    }

    @Test
    public void scheduleOnlyRunsWhenStartedAndSkipsReconnectBacklog() {
        var schedule = new BulletinSchedule();
        Object link = new Object();
        var outgoing = Map.of("general", new BroadcastStore.Outgoing(GENERAL, 20, null, "Saved"),
                "second", new BroadcastStore.Outgoing(new Bulletin(Kind.GENERAL, "2", "", "Second"), 20, null, "Saved"));
        assertNull(schedule.next(link, 1, outgoing, START));
        schedule.start("general", 20, START);
        schedule.start("second", 20, START);
        Instant due = START.plus(Duration.ofMinutes(20));
        assertNull(schedule.next(link, 1, outgoing, due.minusSeconds(1)));
        assertEquals("general", schedule.next(link, 1, outgoing, due));
        assertNull(schedule.next(link, 1, outgoing, due.plusSeconds(59)));
        assertEquals("second", schedule.next(link, 1, outgoing, due.plusSeconds(60)));
        Instant reconnect = due.plus(Duration.ofHours(1));
        assertNull(schedule.next(null, 0, outgoing, reconnect.minusSeconds(1)));
        assertNull(schedule.next(link, 2, outgoing, reconnect));
        assertNull(schedule.next(link, 2, outgoing, reconnect.plus(Duration.ofMinutes(19))));
        schedule.stop("second");
        var edited = Map.of("general", new BroadcastStore.Outgoing(UPDATE, 10, null, "Saved"));
        schedule.start("general", 10, reconnect);
        schedule.sent("general", 10, reconnect.plusSeconds(30));
        assertNull(schedule.next(link, 2, edited, reconnect.plusSeconds(629)));
        assertEquals("general", schedule.next(link, 2, edited, reconnect.plusSeconds(630)));
        schedule.stopAll();
        assertTrue(schedule.active().isEmpty());
        assertNull(schedule.next(link, 2, edited, reconnect.plus(Duration.ofHours(5))));
    }

    @Test
    public void sessionRoutesBroadcastsBeforePersonalMessagesAndRestoresWithRepeatsOff() throws Exception {
        var directory = folder.getRoot().toPath();
        BEACON.save(directory.resolve("beacon.properties"));
        try (var session = new PluginSession(directory, clock)) {
            session.start();
            await(session.groupSettings(null, "ARES", true));
            await(session.groupSettings(null, "SKYWARN", true));
            receive(session, ":BLN1     :On the board", "AGWPE");
            receive(session, "}N0CALL-9>APRS,TCPIP,IGATE*::BLN1     :On the board", "KISS TCP");
            receive(session, ":ARES     :Group traffic{1", "Bluetooth KISS");
            receive(session, "}N0CALL-9>APRS,TCPIP,IGATE*::SKYWARN  :Group two{2", "AGWPE");
            receive(session, ":N1OWN    :Existing base-call delivery", "AGWPE");
            receive(session, "}WXBOT>APRS,TCPIP,IGATE*::N1OWN-15 :Weather reply", "AGWPE");
            await(session.saveBulletin(null, GENERAL, 20, false));
            String key = session.broadcasts().outgoing().keySet().iterator().next();
            assertEquals(1, session.broadcasts().received().size());
            assertEquals(Set.of("AGWPE", "KISS TCP"), session.broadcasts().received().get(0).transports());
            assertEquals(2, session.broadcasts().history().size());
            assertEquals(List.of("Existing base-call delivery", "Weather reply"),
                    session.messages().history().stream().map(MessageService.Entry::text).toList());
            assertTrue(session.messages().history().stream().allMatch(row -> row.status() == MessageService.Status.RECEIVED));
            assertTrue(await(session.manageBulletin(key, PluginSession.BulletinAction.SEND)).contains("Connect"));
            assertNull(session.broadcasts().outgoing().get(key).last());
            await(session.manageBulletin(key, PluginSession.BulletinAction.START));
            assertEquals(Set.of(key), session.activeBulletins());
        }
        try (var reopened = new PluginSession(directory, clock)) {
            reopened.start();
            await(reopened.broadcastAction(() -> ""));
            assertEquals(1, reopened.broadcasts().received().size());
            assertEquals(2, reopened.broadcasts().history().size());
            assertEquals(1, reopened.broadcasts().outgoing().size());
            assertTrue(reopened.activeBulletins().isEmpty());
            String key = reopened.broadcasts().outgoing().keySet().iterator().next();
            await(reopened.manageBulletin(key, PluginSession.BulletinAction.START));
            await(reopened.manageBulletin(key, PluginSession.BulletinAction.STOP));
            assertTrue(reopened.activeBulletins().isEmpty());
            await(reopened.manageBulletin(key, PluginSession.BulletinAction.START));
            await(reopened.manageBulletin(key, PluginSession.BulletinAction.REMOVE));
            assertTrue(reopened.activeBulletins().isEmpty());
            assertTrue(reopened.broadcasts().outgoing().isEmpty());
        }
    }

    @Test
    public void loopbackKissTransmitsOnlyExplicitUnnumberedBroadcastsWithConfiguredRoute() throws Exception {
        var directory = folder.getRoot().toPath();
        BEACON.save(directory.resolve("beacon.properties"));
        try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            listener.setSoTimeout(5000);
            new RfSettings(RfSettings.Mode.KISS_TCP, listener.getInetAddress().getHostAddress(), listener.getLocalPort(),
                    3, true, false, 5, 2000).save(directory.resolve("rf-transport.properties"));
            try (var session = new PluginSession(directory, clock)) {
                session.start();
                try (var socket = listener.accept()) {
                    socket.setSoTimeout(5000);
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (!session.status().equals("Connected")
                            && System.nanoTime() < deadline) Thread.sleep(10);
                    assertEquals("Connected", session.status());
                    var input = new KissCodec.Reader(socket.getInputStream());
                    await(session.groupSettings(null, "SKYWARN", true));
                    await(session.sendGroup("SKYWARN", "Net check-in"));
                    assertFrame(input.read(), ":SKYWARN  :Net check-in");
                    await(session.saveBulletin(null, GENERAL, 20, true));
                    assertFrame(input.read(), ":BLN1     :Net opens at 8");
                    String key = session.broadcasts().outgoing().keySet().iterator().next();
                    assertEquals(START, session.broadcasts().outgoing().get(key).last());
                    await(session.manageBulletin(key, PluginSession.BulletinAction.SEND));
                    assertFrame(input.read(), ":BLN1     :Net opens at 8");
                    await(session.manageBulletin(key, PluginSession.BulletinAction.START));
                    await(session.saveBulletin(key, UPDATE, 10, false));
                    clock.now = START.plus(Duration.ofMinutes(10));
                    assertFrame(input.read(), ":BLN1     :Net opens at 9");
                    receive(session, ":SKYWARN  :Numbered from another client{12", "KISS TCP");
                    receive(session, ":BLNA     :Announcement", "KISS TCP");
                    await(session.deleteBulletins(null));
                    await(session.manageBulletin(key, PluginSession.BulletinAction.STOP));
                    clock.now = clock.now.plus(Duration.ofMinutes(30));
                    assertTrue(session.messages().history().isEmpty());
                    socket.setSoTimeout(1300);
                    assertThrows(SocketTimeoutException.class, input::read);
                }
            }
        }
    }

    @Test
    public void verifiedAprsIsReceivesBroadcastsAndSendsNoneWithoutRf() throws Exception {
        var directory = folder.getRoot().toPath();
        BEACON.save(directory.resolve("beacon.properties"));
        try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            listener.setSoTimeout(5000);
            new AprsIsSettings(true, true, true, listener.getInetAddress().getHostAddress(), listener.getLocalPort(),
                    "12345", 100, new org.takx.aprs.core.PositionBeacon.Coordinates(35, -80))
                    .save(directory.resolve("aprs-is.properties"));
            try (var session = new PluginSession(directory, clock)) {
                session.start();
                await(session.groupSettings(null, "ARES", true));
                session.internetTick(null);
                try (var socket = listener.accept()) {
                    socket.setSoTimeout(5000);
                    var input = new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),
                            java.nio.charset.StandardCharsets.US_ASCII));
                    socket.getOutputStream().write("# test APRS-IS server\r\n"
                            .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    assertTrue(input.readLine().contains("user N1OWN-15 pass 12345"));
                    socket.getOutputStream().write(("# logresp N1OWN-15 verified, server TEST\r\n"
                            + "N0CALL-9>APRS,TCPIP*,qAC,TEST::BLN1     :Board\r\n"
                            + "N0CALL-9>APRS,TCPIP*,qAC,TEST::ARES     :Group{12\r\n")
                            .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                    receive(session, ":BLN1     :Board", "AGWPE");
                    receive(session, ":ARES     :Group{12", "AGWPE");
                    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                    while (session.monitor().snapshot().size() < 4 && System.nanoTime() < deadline) Thread.sleep(10);
                    assertEquals(4, session.monitor().snapshot().size());
                    assertTrue(session.internetState().authorized());
                    assertTrue(await(session.saveBulletin(null, GENERAL, 20, true)).contains("Connect"));
                    assertThrows(java.util.concurrent.ExecutionException.class,
                            () -> await(session.sendGroup("ARES", "No RF")));
                    session.queueMessage(org.takx.aprs.core.AprsMessage.stationAddress("WXBOT"), "Offline bot request");
                    assertEquals(Set.of("APRS-IS", "AGWPE"), session.broadcasts().received().get(0).transports());
                    assertEquals(1, session.broadcasts().history().size());
                    socket.setSoTimeout(1300);
                    assertThrows(SocketTimeoutException.class, input::readLine);
                }
            }
        }
    }

    private static void assertFrame(KissCodec.Frame wire, String information) {
        assertEquals(3, wire.port());
        assertEquals(KissCodec.DATA, wire.command());
        var frame = Ax25Decoder.decode(wire.data());
        assertEquals(BEACON.content().source(), frame.source());
        assertEquals(BEACON.content().destination(), frame.destination());
        assertEquals(BEACON.content().path(), frame.repeaters().stream().map(Ax25Decoder.Repeater::address).toList());
        assertEquals(information, frame.informationText());
    }

    private static String await(java.util.concurrent.CompletableFuture<String> future) throws Exception {
        return future.get(5, TimeUnit.SECONDS);
    }

    private static org.takx.aprs.core.AprsMessage.Envelope message(String line) {
        return AprsReceiver.decodeTnc2(START, line).messageEnvelope();
    }

    private static void receive(PluginSession session, String information, String protocol) {
        byte[] ax25 = packet(START, information).rawAx25();
        session.receiveRf(1, new RfFrame(protocol, 0, ax25, ax25));
    }

    private static final class MutableClock extends Clock {
        volatile Instant now = START;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
