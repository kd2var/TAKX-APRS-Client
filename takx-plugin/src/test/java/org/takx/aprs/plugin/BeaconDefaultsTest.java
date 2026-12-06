package org.takx.aprs.plugin;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class BeaconDefaultsTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void defaultsBothFieldsOnFreshInstallWithoutCreatingSettings() throws Exception {
        var file = folder.getRoot().toPath().resolve("beacon.properties");
        var settings = BeaconSettings.load(file);
        assertEquals("APZTKX", settings.destination());
        assertEquals("WIDE1-1,WIDE2-1", settings.path());
        assertFalse(settings.automatic());
        assertFalse(Files.exists(file));
    }

    @Test
    public void fillsMissingDestinationButPreservesTheSavedPath() throws Exception {
        var settings = loadUnchanged("callsign=N0CALL\nssid=9\npath=WIDE2-2\n");
        assertEquals("APZTKX", settings.destination());
        assertEquals("WIDE2-2", settings.path());
        assertEquals("N0CALL", settings.callsign());
        assertEquals(9, settings.ssid());
    }

    @Test
    public void fillsMissingPathButPreservesTheSavedDestination() throws Exception {
        var settings = loadUnchanged("destination=APZ042\n");
        assertEquals("APZ042", settings.destination());
        assertEquals("WIDE1-1,WIDE2-1", settings.path());
    }

    @Test
    public void preservesCustomValuesAndAnExplicitDirectPath() throws Exception {
        var custom = loadUnchanged("destination=APZ042\npath=WIDE2-2\n");
        assertEquals("APZ042", custom.destination());
        assertEquals("WIDE2-2", custom.path());
        var direct = loadUnchanged("destination=\npath=\n");
        assertEquals("APZTKX", direct.destination());
        assertEquals("", direct.path());
    }

    @Test
    public void preservesThePreviousFactoryDestinationWhenItWasSaved() throws Exception {
        var settings = loadUnchanged("destination=APRS\npath=\n");
        assertEquals("APRS", settings.destination());
        assertEquals("", settings.path());
    }

    private BeaconSettings loadUnchanged(String saved) throws Exception {
        Path file = folder.newFile().toPath();
        Files.writeString(file, saved);
        BeaconSettings settings = BeaconSettings.load(file);
        assertEquals(saved, Files.readString(file));
        return settings;
    }
}
