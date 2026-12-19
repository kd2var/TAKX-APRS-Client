package org.takx.aprs.plugin;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsDecoder.Symbol;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.*;

public class StabilityTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private final TestClock clock = new TestClock();

    private static final class TestClock extends Clock {
        volatile Instant now = START;
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        public Instant instant() { return now; }
    }

    @Test public void stalledDesktopWaitTimesOutAndCancelsPendingStartup() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        java.awt.EventQueue.invokeLater(() -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
        });
        var started = new AtomicInteger();
        var removed = new AtomicInteger();
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class,
                    () -> AprsClientPlugin.onDesktop(started::incrementAndGet, () -> {}, 10));
            assertThrows(java.util.concurrent.TimeoutException.class,
                    () -> AprsClientPlugin.onDesktop(removed::incrementAndGet, null, 10));
        } finally {
            release.countDown();
        }
        java.awt.EventQueue.invokeAndWait(() -> {});
        assertEquals(0, started.get());
        assertEquals(1, removed.get());
    }

    @Test public void filterCoalescingPreservesPublicationsAndDropsObsoleteFilters() {
        var tasks = new ArrayDeque<Runnable>();
        var filters = new FilterUpdates(tasks::add);
        var applied = new AtomicInteger();
        filters.offer(() -> fail("obsolete filter"));
        tasks.add(() -> assertEquals(10000, applied.get()));
        for (int i = 1; i <= 10000; i++) {
            int latest = i;
            filters.offer(() -> applied.set(latest));
        }
        assertEquals(2, tasks.size());
        tasks.remove().run();
        tasks.remove().run();
        filters.offer(() -> fail("replaced client"));
        filters.clear();
        tasks.remove().run();
        assertTrue(tasks.isEmpty());
    }

    @Test public void stopCancelsQueuedManagementButDrainsAcceptedWork() throws Exception {
        var session = new PluginSession(folder.getRoot().toPath(), clock);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        session.start();
        var first = session.broadcastAction(() -> {
            entered.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) { throw new AssertionError(e); }
            return "completed";
        });
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var second = session.broadcastAction(() -> "stale");
            var stopped = session.stopAsync();
            assertFalse(stopped.isDone());
            release.countDown();
            stopped.get(5, TimeUnit.SECONDS);
            assertEquals("completed", first.join());
            assertTrue(second.isCompletedExceptionally());
        } finally {
            release.countDown();
            session.close();
        }
    }

    @Test public void boundedManagementRejectsAndRecovers() throws Exception {
        var gate = new CountDownLatch(1);
        try (var session = new PluginSession(folder.getRoot().toPath(), clock)) {
            session.start();
            var futures = new ArrayList<CompletableFuture<String>>();
            try {
                for (int i = 0; i < PluginSession.MANAGEMENT_LIMIT; i++) {
                    futures.add(session.broadcastAction(() -> {
                        try {
                            assertTrue(gate.await(5, TimeUnit.SECONDS));
                        } catch (InterruptedException failure) { throw new AssertionError(failure); }
                        return "done";
                    }));
                }
                var rejected = session.broadcastAction(() -> "unexpected");
                assertTrue(rejected.isCompletedExceptionally());
                assertTrue(assertThrows(java.util.concurrent.CompletionException.class,
                        rejected::join).getCause().getMessage().contains("full"));
            } finally {
                gate.countDown();
            }
            for (var future : futures) assertEquals("done", future.get(5, TimeUnit.SECONDS));
            assertEquals("again", session.broadcastAction(() -> "again").get(5, TimeUnit.SECONDS));
        }
    }

    @Test public void mixedTrafficEvictsDiagnosticMetadataAndRetainsOnlyCurrentRows() throws Exception {
        var monitor = new PacketMonitor(1000);
        var oldest = packet(START, ">Original");
        monitor.submittedBeacon(oldest, "test");
        for (int i = 0; i < 5000; i++) {
            var event = packet(START, ">Frame " + i);
            if ((i & 1) == 0) monitor.submittedBeacon(event, "test");
            else monitor.receive(event);
        }
        var rows = monitor.snapshot();
        assertEquals(1000, rows.size());
        assertEquals("", monitor.protocol(oldest));
        assertEquals("TX", monitor.direction(rows.get(0)));
        assertEquals("RX", monitor.direction(rows.get(999)));
        var field = PacketMonitor.class.getDeclaredField("observations");
        field.setAccessible(true);
        assertEquals(1000, ((java.util.Map<?, ?>) field.get(monitor)).size());
    }

    @Test public void invisibleSessionKeepsReceivingAndRefreshesTimedSnapshots() {
        try (var session = new PluginSession(folder.getRoot().toPath(), clock)) {
            session.start();
            for (int i = 0; i < 5000; i++) session.receive(1, packet(START, ">Status " + i));
            var stations = session.snapshots();
            assertSame(stations, session.snapshots());
            assertEquals(1, stations.size());
            assertEquals(32, stations.get(0).history().size());
            assertEquals(1000, session.monitor().snapshot().size());
            clock.now = START.plusSeconds(1801);
            assertTrue(session.snapshots().get(0).stale());
            assertFalse(stations.get(0).stale());
            session.receive(1, packet(clock.now, ";LEADER   *010000z4903.50N/07201.75W>Aid"));
            var map = session.mapEntities();
            assertEquals(1, map.size());
            assertSame(map, session.mapEntities());
            session.receive(1, packet(clock.now.plusSeconds(1), ";LEADER   _010001z4903.50N/07201.75W>"));
            assertTrue(session.mapEntities().isEmpty());
        }
    }

    @Test public void idleLookupAndSnapshotExpirationAreAllPersisted() throws Exception {
        for (String trigger : java.util.List.of("idle", "lookup", "snapshot")) {
            clock.now = START;
            var path = folder.newFolder(trigger).toPath();
            var file = path.resolve("stations.bin");
            try (var session = new PluginSession(path, clock)) {
                session.start();
                session.receive(1, packet(START, ">Retained"));
                session.persist();
                var address = session.snapshots().get(0).address();
                clock.now = START.plusSeconds(86400);
                assertNotNull(session.findStation(address));
                clock.now = clock.now.plusSeconds(1);
                if (trigger.equals("lookup")) assertNull(session.findStation(address));
                if (trigger.equals("snapshot")) assertTrue(session.snapshots().isEmpty());
                session.persist();
                // Read the actual count. A restore-time age filter alone must not pass this test.
                assertEquals(0, java.nio.ByteBuffer.wrap(java.nio.file.Files.readAllBytes(file)).getInt(8));
                assertTrue(session.snapshots().isEmpty());
            }
            clock.now = START;
            try (var restored = new PluginSession(path, clock)) {
                restored.start();
                assertTrue(restored.snapshots().isEmpty());
            }
        }
    }

    @Test public void completingOldSaveCannotClearNewEntityUpdate() throws Exception {
        var file = folder.getRoot().toPath().resolve("entities.bin");
        var entities = new EntityStore(file, clock);
        entities.accept(packet(START, ";LEADER   *010000z4903.50N/07201.75W>Aid"));
        var pending = entities.pendingSave();
        clock.now = START.plusSeconds(1);
        entities.accept(packet(clock.now, ";LEADER   _010001z4903.50N/07201.75W>"));
        entities.write(pending);
        entities.saved(pending);
        assertNotNull(entities.pendingSave());
        entities.persist();
        assertNull(entities.pendingSave());
        var restored = new EntityStore(file, clock);
        restored.restore();
        assertEquals(1, restored.forDisplay().size());
        assertTrue(restored.active().isEmpty());
    }

    @Test public void clipboardErrorsDoNotAccumulate() throws Exception {
        java.awt.EventQueue.invokeAndWait(() -> {
            var detail = new javax.swing.JTextArea("packet");
            for (int i = 0; i < 100; i++) AprsPanel.clipboardUnavailable(detail);
            assertEquals("packet\nClipboard unavailable.", detail.getText());
        });
    }

    @Test public void iconsReuseNormalizedKeysAndKeepOverlayDistinctions() {
        assertSame(AprsSymbolPicker.tileIcon(1, 95), AprsSymbolPicker.tileIcon(1, 95));
        var icons = new AprsIcons();
        var primary = new Symbol('/', '>', null, '/');
        assertSame(icons.icon(primary), icons.icon(primary));
        assertSame(icons.smallIcon(primary), icons.smallIcon(new Symbol('/', '>', 'A', 'A')));
        assertEquals(24, icons.smallIcon(primary).getIconWidth());
        assertNotSame(icons.smallIcon(primary), icons.smallIcon(new Symbol((char) 92, '>', 'A', 'A')));
        assertSame(icons.smallIcon(primary), icons.smallIcon(null));
    }
}
