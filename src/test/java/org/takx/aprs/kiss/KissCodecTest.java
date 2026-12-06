package org.takx.aprs.kiss;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.HexFormat;
import org.junit.Test;

import static org.junit.Assert.*;

public class KissCodecTest {
    private static final HexFormat HEX = HexFormat.of();

    @Test
    public void publishedKissEscapesApplyToHeaderAndPayload() throws Exception {
        var original = new KissCodec.Frame(12, 0, HEX.parseHex("c0dbdcdd00"));
        byte[] wire = HEX.parseHex("c0dbdcdbdcdbdddcdd00c0");
        assertArrayEquals(wire, original.encode());
        var reader = new KissCodec.Reader(new ByteArrayInputStream(wire));
        var frame = reader.read();
        assertEquals(12, frame.port());
        assertEquals(0, frame.command());
        assertArrayEquals(original.data(), frame.data());
        assertNull(reader.read());
    }

    @Test
    public void concatenatedFramesCanShareDelimiterAndCanCarryCommands() throws Exception {
        var reader = reader("aa55c0c0317ec02000c0c0");
        var command = reader.read();
        assertEquals(3, command.port());
        assertEquals(1, command.command());
        assertArrayEquals(HEX.parseHex("7e"), command.data());
        var data = reader.read();
        assertEquals(2, data.port());
        assertEquals(KissCodec.DATA, data.command());
        assertArrayEquals(new byte[]{0}, data.data());
        assertNull(reader.read());
    }

    @Test
    public void recoversFromMalformedEscapeOversizeAndDanglingEscape() throws Exception {
        var oversized = new byte[5000];
        Arrays.fill(oversized, (byte) 0x11);
        String joined = "c000db01c000dbc000" + HEX.formatHex(oversized) + "c05012c020db";
        var reader = reader(joined);
        var intact = reader.read();
        assertEquals(5, intact.port());
        assertArrayEquals(HEX.parseHex("12"), intact.data());
        assertNull(reader.read());
        assertThrows(IllegalArgumentException.class, () -> new KissCodec.Frame(16, 0, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new KissCodec.Frame(0, 16, new byte[0]));
    }

    private static KissCodec.Reader reader(String wire) {
        return new KissCodec.Reader(new ByteArrayInputStream(HEX.parseHex(wire)));
    }
}
