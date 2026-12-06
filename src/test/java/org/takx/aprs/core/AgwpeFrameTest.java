package org.takx.aprs.core;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.HexFormat;

import org.junit.Test;
import org.takx.aprs.agwpe.AgwpeFrame;

import static org.junit.Assert.*;

public class AgwpeFrameTest {
    private static final byte[] FIXTURE = HexFormat.of().parseHex(
            "020000004b00f0004e3043414c4c2d39000041505253000000000000030000007856341220aabb");

    @Test
    public void decodesPublishedHeaderLayoutAndPreservesRawBytesAfterPrefix() throws IOException {
        AgwpeFrame frame = AgwpeFrame.read(new ByteArrayInputStream(FIXTURE));
        assertEquals(2, frame.port());
        assertEquals('K', frame.kind());
        assertEquals(0xf0, frame.pid());
        assertEquals("N0CALL-9", frame.from());
        assertEquals("APRS", frame.to());
        assertEquals(0x12345678, frame.user());
        assertArrayEquals(new byte[]{0x20, (byte) 0xaa, (byte) 0xbb}, frame.data());
        assertArrayEquals(new byte[]{(byte) 0xaa, (byte) 0xbb}, frame.ax25Bytes());
        frame.data()[1] = 0;
        assertArrayEquals(FIXTURE, frame.encode());
    }

    @Test
    public void subscriptionIsAZeroLengthLowercaseKCommand() throws IOException {
        byte[] expected = new byte[36];
        expected[4] = 'k';
        assertArrayEquals(expected, AgwpeFrame.rawSubscription().encode());
        assertEquals(0, AgwpeFrame.read(new ByteArrayInputStream(expected)).data().length);
    }

    @Test
    public void readsAdjacentFramesAndHandlesTruncationAndUnsignedLengths() throws IOException {
        byte[] pair = Arrays.copyOf(FIXTURE, FIXTURE.length * 2);
        System.arraycopy(FIXTURE, 0, pair, FIXTURE.length, FIXTURE.length);
        var input = new ByteArrayInputStream(pair);
        assertArrayEquals(FIXTURE, AgwpeFrame.read(input).encode());
        assertArrayEquals(FIXTURE, AgwpeFrame.read(input).encode());
        assertNull(AgwpeFrame.read(input));

        for (int length = 1; length < FIXTURE.length; length++) {
            var truncated = new ByteArrayInputStream(Arrays.copyOf(FIXTURE, length));
            assertThrows(EOFException.class, () -> AgwpeFrame.read(truncated));
        }
        byte[] oversized = FIXTURE.clone();
        oversized[31] = (byte) 0xff;
        assertThrows(IOException.class, () -> AgwpeFrame.read(new ByteArrayInputStream(oversized)));
    }
}
