package org.takx.aprs.plugin;

import java.time.Clock;
import java.time.ZoneOffset;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.receive.AprsReceiver;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.*;

public class EntityStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void decodesMovesKillsAndRestoresOnlyActiveRecords() throws Exception {
        var file = folder.getRoot().toPath().resolve("entities.bin");
        var clock = Clock.fixed(START.plusSeconds(30), ZoneOffset.UTC);
        var store = new EntityStore(file, clock);
        var object = packet(START, ";LEADER   *092345z4903.50N/07201.75W>088/036");
        var item = packet(START, ")AIDV#2!4903.50N/07201.75WA First Aid Station #2");
        store.accept(object);
        store.accept(object);
        store.accept(item);
        assertEquals(2, store.active().size());
        var key = store.active().get(0).key();
        var moved = packet(START.plusSeconds(3), ";LEADER   *092346z4904.50N707201.75W#Moving");
        store.accept(moved);
        assertEquals(key, store.active().get(0).key());
        assertEquals(Character.valueOf('7'), store.active().get(0).report().position().symbol().overlay());
        byte[] anotherStation = moved.rawAx25();
        anotherStation[13] = 0x70;
        store.accept(AprsReceiver.decode(START.plusSeconds(3), 0, anotherStation));
        assertEquals(2, store.active().size());
        assertEquals(key, store.active().get(0).key());
        assertEquals("N0CALL-8", store.active().get(0).source().toString());

        var stations = repositoryAt(clock.instant());
        stations.accept(packet(START, "!4803.50N/07201.75W>Station location"));
        stations.accept(moved);
        assertEquals(48.0583333, stations.snapshots(true).get(0).position().latitude(), 1e-6);

        store.accept(packet(START.plusSeconds(4), ";LEADER   _092347z4904.50N707201.75W#"));
        store.persist();
        var restored = new EntityStore(file, clock);
        restored.restore();
        restored.accept(moved);
        assertEquals(1, restored.active().size());
        assertEquals("AIDV#2", restored.active().get(0).key().name());
        assertEquals("N0CALL-9", restored.active().get(0).source().toString());
        restored.accept(packet(START.plusSeconds(5), ")AIDV#2_4903.50N/07201.75WA"));
        assertTrue(restored.active().isEmpty());
        var expired = new EntityStore(file, Clock.fixed(START.plusSeconds(86_401), ZoneOffset.UTC));
        expired.restore();
        assertTrue(expired.active().isEmpty());
    }

    @Test
    public void encodesObjectAndKillFromExplicitPositionAndConfiguredIdentity() throws Exception {
        var route = new BeaconSettings("N0CALL", 9, false, 600, '/', '>', null,
                "Aid", "APZTKX", "WIDE1-1").content();
        var object = new ObjectPacket("LEADER", route, new Coordinates(49.058333333, -72.029166667));
        byte[] live = object.encode(START, true);
        var packet = AprsReceiver.decode(START, 0, live);
        assertEquals("N0CALL-9", packet.source().toString());
        assertEquals("APZTKX", packet.destination().toString());
        assertEquals(";LEADER   *010000z4903.50N/07201.75W>Aid", packet.information());
        assertTrue(packet.report().entity().alive());
        assertFalse(AprsReceiver.decode(START, 0, object.encode(START, false)).report().entity().alive());

        var file = folder.getRoot().toPath().resolve("published.properties");
        var published = new PublishedObjects(file);
        published.record(object, true, START);
        var restored = new PublishedObjects(file);
        restored.restore();
        assertEquals("LEADER", restored.forSource(route.source()).get(0).packet().name());
        var updatedRoute = new BeaconSettings("N0CALL", 9, false, 600, '\\', '#', '7',
                " New site ", "APZTKX", "WIDE1-1").content();
        var updated = new ObjectPacket("LEADER", updatedRoute, new Coordinates(50, -70));
        restored.record(updated, true, START.plusSeconds(30));
        var reopened = new PublishedObjects(file);
        reopened.restore();
        var publication = reopened.forSource(route.source()).get(0);
        assertEquals(PublishedObjects.State.UPDATED, publication.state());
        assertEquals(updated, publication.packet());
        assertEquals(START.plusSeconds(30), publication.submittedAt());
        assertEquals(";LEADER   *010000z5000.00N707000.00W# New site ",
                publication.packet().information(START, true));
        reopened.record(updated, false, START.plusSeconds(60));
        var killed = new PublishedObjects(file);
        killed.restore();
        var tombstone = killed.forSource(route.source()).get(0);
        assertEquals(PublishedObjects.State.KILLED, tombstone.state());
        assertFalse(killed.active(route.source(), object.name()));
        assertEquals(updated, tombstone.packet());
        assertFalse(AprsReceiver.decode(START, 0, tombstone.packet().encode(START, false)).report().entity().alive());
    }
    @Test
    public void restoresTheLegacy045PublicationWithoutInventingASubmissionTime() throws Exception {
        var route = new BeaconSettings("N0CALL", 9, false, 600, '/', '>', null,
                "Aid", "APZTKX", "").content();
        var old = new ObjectPacket("LEADER", route, new Coordinates(49, -72));
        var file = folder.newFile().toPath();
        java.nio.file.Files.writeString(file, "oldKey=" + java.util.HexFormat.of().formatHex(old.encode(START, true)));
        var restored = new PublishedObjects(file);
        restored.restore();
        var publication = restored.forSource(route.source()).get(0);
        assertEquals(old, publication.packet());
        assertTrue(publication.active());
        assertNull(publication.submittedAt());
    }

}
