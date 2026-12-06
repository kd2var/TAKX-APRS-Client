package org.takx.aprs.core;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.Assert.*;

public class Ax25DecoderTest {
    // Callsign octets from AX.25 v2.2 figure 3.4; UI control and a short status payload.
    private static final byte[] FRAME = HexFormat.of().parseHex("9c946ea04040e09c6e988a9a406103f03e4869");

    @Test
    public void decodesEndpointFieldsAndPreservesOctets() {
        byte[] input = FRAME.clone();
        Ax25Decoder.UiFrame frame = Ax25Decoder.decode(input);
        assertEquals(new Ax25Decoder.Address("NJ7P", 0), frame.destination());
        assertEquals(new Ax25Decoder.Address("N7LEM", 0), frame.source());
        assertEquals(3, frame.control());
        assertEquals(240, frame.pid());
        assertEquals(">Hi", frame.informationText());
        assertTrue(frame.repeaters().isEmpty());
        input[0] = 0;
        frame.raw()[0] = 0;
        frame.information()[0] = 0;
        assertArrayEquals(FRAME, frame.raw());
        assertArrayEquals(new byte[]{'>', 'H', 'i'}, frame.information());
    }

    @Test
    public void decodesSsidsRepeaterFlagsAndPollFinal() {
        byte[] input = wire("APRS", 15, "N0CALL", 9, "!payload", "W1MHL-4*", "WIDE2-1");
        input[28] = 0x13;
        Ax25Decoder.UiFrame frame = Ax25Decoder.decode(input);
        assertEquals("APRS-15", frame.destination().toString());
        assertEquals("N0CALL-9", frame.source().toString());
        assertEquals(List.of(new Ax25Decoder.Repeater(new Ax25Decoder.Address("W1MHL", 4), true),
                new Ax25Decoder.Repeater(new Ax25Decoder.Address("WIDE2", 1), false)), frame.repeaters());
        assertEquals(0x13, frame.control());
    }

    @Test
    public void verifiesExplicitFcsAndPreservesIt() {
        // CRC independently calculated with Python binascii.crc_hqx and reflected input/output.
        byte[] fcsFrame = HexFormat.of().parseHex("9c946ea04040e09c6e988a9a406103f03e4869bf7d");
        Ax25Decoder.UiFrame frame = Ax25Decoder.decodeWithFcs(fcsFrame);
        assertArrayEquals(fcsFrame, frame.raw());
        assertEquals(">Hi", frame.informationText());
        fcsFrame[16] ^= 1;
        assertRejected(PacketDecodeException.Reason.MALFORMED, fcsFrame, true);
    }

    @Test
    public void rejectsTruncationInvalidAddressesAndUnterminatedChains() {
        for (int length = 0; length < 16; length++) {
            assertRejected(PacketDecodeException.Reason.MALFORMED, Arrays.copyOf(FRAME, length), false);
        }
        byte[] input = FRAME.clone();
        input[6] |= 1;
        assertRejected(PacketDecodeException.Reason.MALFORMED, input, false);
        input[6] &= ~1;
        input[13] &= ~1;
        assertRejected(PacketDecodeException.Reason.MALFORMED, input, false);
        input[13] |= 1;
        input[3] = 0x40; // Embedded padding followed by a legal character.
        input[4] = (byte) ('X' << 1);
        assertRejected(PacketDecodeException.Reason.MALFORMED, input, false);
        input = FRAME.clone();
        input[0] |= 1;
        assertRejected(PacketDecodeException.Reason.MALFORMED, input, false);
    }

    @Test
    public void checksLengthLimitsAndRejectsUnsupportedControlAndPid() {
        String[] repeaters = new String[9];
        Arrays.fill(repeaters, "WIDE2-1");
        byte[] maximum = wire("APRS", 0, "N0CALL", 0, "x".repeat(256), Arrays.copyOf(repeaters, 8));
        assertEquals(8, Ax25Decoder.decode(maximum).repeaters().size());
        assertEquals(256, Ax25Decoder.decode(maximum).information().length);
        assertRejected(PacketDecodeException.Reason.MALFORMED,
                wire("APRS", 0, "N0CALL", 0, "x", repeaters), false);
        assertRejected(PacketDecodeException.Reason.MALFORMED,
                wire("APRS", 0, "N0CALL", 0, "x".repeat(257)), false);
        byte[] input = FRAME.clone();
        input[14] = 0x2f;
        assertRejected(PacketDecodeException.Reason.UNSUPPORTED, input, false);
        input[14] = 0x03;
        input[15] = (byte) 0xcf;
        assertRejected(PacketDecodeException.Reason.UNSUPPORTED, input, false);
    }

    private static void assertRejected(PacketDecodeException.Reason reason, byte[] input, boolean fcs) {
        PacketDecodeException error = assertThrows(PacketDecodeException.class, () -> {
            if (fcs) {
                Ax25Decoder.decodeWithFcs(input);
            } else {
                Ax25Decoder.decode(input);
            }
        });
        assertEquals(reason, error.reason());
    }

    static byte[] wire(String destination, int destSsid, String source, int sourceSsid,
                       String information, String... repeaters) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        address(output, destination, destSsid, 0x80);
        address(output, source, sourceSsid, repeaters.length == 0 ? 1 : 0);
        for (int index = 0; index < repeaters.length; index++) {
            String[] parts = repeaters[index].split("-");
            boolean repeated = parts[1].endsWith("*");
            int flags = (repeated ? 0x80 : 0) | (index == repeaters.length - 1 ? 1 : 0);
            address(output, parts[0], Integer.parseInt(parts[1].replace("*", "")), flags);
        }
        output.write(3);
        output.write(0xf0);
        output.writeBytes(information.getBytes(StandardCharsets.ISO_8859_1));
        return output.toByteArray();
    }

    private static void address(ByteArrayOutputStream output, String callsign, int ssid, int flags) {
        for (int index = 0; index < 6; index++) {
            output.write((index < callsign.length() ? callsign.charAt(index) : ' ') << 1);
        }
        output.write(0x60 | (ssid << 1) | flags);
    }
}
