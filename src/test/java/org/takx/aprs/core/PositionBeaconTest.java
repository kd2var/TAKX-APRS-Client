package org.takx.aprs.core;

import java.util.List;
import org.junit.Test;
import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.PositionBeacon.Content;
import org.takx.aprs.core.PositionBeacon.Coordinates;

import static org.junit.Assert.*;

public class PositionBeaconTest {
    @Test
    public void encodesUncompressedPositionAndAllAx25Addresses() {
        var source = new Address("N0CALL", 9);
        var destination = new Address("APRS", 3);
        var path = PositionBeacon.parsePath("WIDE1-1, WIDE2-1");
        var content = new Content(source, destination, path, new Symbol('\\', '#', 'A', 'A'), "Test: 123");
        var beacon = PositionBeacon.encode(content, new Coordinates(49.058333333, -72.029166666));
        assertEquals("!4903.50NA07201.75W#Test: 123", beacon.information());
        byte[] raw = beacon.frame();
        assertEquals(0xe6, raw[6] & 0xff);
        assertEquals(0x72, raw[13] & 0xff);
        assertEquals(0x62, raw[20] & 0xff);
        assertEquals(0x63, raw[27] & 0xff);
        var frame = Ax25Decoder.decode(raw);
        assertEquals(source, frame.source());
        assertEquals(destination, frame.destination());
        assertEquals(path, frame.repeaters().stream().map(Ax25Decoder.Repeater::address).toList());
        assertTrue(frame.repeaters().stream().noneMatch(Ax25Decoder.Repeater::repeated));
        assertEquals(0x03, frame.control());
        assertEquals(0xf0, frame.pid());
        var report = AprsDecoder.decode(frame);
        assertEquals(49.058333333, report.position().latitude(), 1e-7);
        assertEquals(-72.029166666, report.position().longitude(), 1e-7);
        assertEquals(Character.valueOf('A'), report.position().symbol().overlay());
        assertEquals("Test: 123", report.comment());
    }

    @Test
    public void roundsMinutesWithDegreeCarryAndEncodesSignAndBaseTables() {
        var source = new Address("N0CALL", 0);
        var destination = new Address("APRS", 0);
        var own = new Coordinates(-12.9999999, 179.9999999);
        for (char table : new char[]{'/', '\\'}) {
            var content = new Content(source, destination, List.of(), new Symbol(table, '>', null, table), "");
            var beacon = PositionBeacon.encode(content, own);
            assertEquals("!1300.00S" + table + "18000.00E>", beacon.information());
            assertEquals(0x61, beacon.frame()[13] & 0xff);
            assertEquals(table, AprsDecoder.decode(Ax25Decoder.decode(beacon.frame())).position().symbol().table());
        }
    }

    @Test
    public void rejectsInvalidPositionsAndSettings() {
        assertThrows(IllegalArgumentException.class, () -> new Coordinates(Double.NaN, 0));
        assertThrows(IllegalArgumentException.class, () -> new Coordinates(0, 181));
        assertThrows(IllegalArgumentException.class, () -> PositionBeacon.parseAddress("WIDE3-16"));
        assertThrows(IllegalArgumentException.class, () -> PositionBeacon.parsePath("WIDE1-1,"));
        assertThrows(IllegalArgumentException.class, () -> PositionBeacon.parsePath("WIDE1-1*"));
        var source = new Address("N0CALL", 0);
        var dest = new Address("APRS", 0);
        assertThrows(IllegalArgumentException.class, () ->
                new Content(source, dest, List.of(), new Symbol('/', '>', 'A', '/'), ""));
        assertThrows(IllegalArgumentException.class, () ->
                new Content(source, dest, List.of(), new Symbol('/', '>', null, '/'), "Invalid\n"));
    }
}
