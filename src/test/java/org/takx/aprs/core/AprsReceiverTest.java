package org.takx.aprs.core;

import java.time.Instant;
import java.util.List;

import org.junit.Test;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;

import static org.junit.Assert.*;

public class AprsReceiverTest {
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    public void buildsRawEventFromAx25AndPhase2Position() {
        byte[] wire = Ax25DecoderTest.wire("APRS", 15, "N0CALL", 9, "!4903.50N707201.75W#hello", "WIDE1-1*");
        PacketEvent event = AprsReceiver.decode(NOW, 2, wire);
        assertEquals(PacketEvent.Direction.RX, event.direction());
        assertEquals(NOW, event.receivedAt());
        assertEquals(2, event.radioPort());
        assertEquals(PacketEvent.Type.POSITION, event.type());
        assertEquals("N0CALL-9", event.source().toString());
        assertEquals("APRS-15", event.destination().toString());
        assertEquals(List.of(new Ax25Decoder.Repeater(new Ax25Decoder.Address("WIDE1", 1), true)), event.path());
        assertEquals("!4903.50N707201.75W#hello", event.information());
        assertEquals("hello", event.comment());
        assertEquals(Character.valueOf('7'), event.report().position().symbol().overlay());
        assertNull(event.error());
        byte first = wire[0];
        wire[0] = 0;
        event.rawAx25()[0] = 0;
        assertEquals(first, event.rawAx25()[0]);
    }

    @Test
    public void decodesMicEUsingTheActualAx25Destination() {
        PacketEvent event = packet("TRSW1R", "`c0ol!O[/>=");
        assertEquals(PacketEvent.Type.MIC_E, event.type());
        assertEquals(AprsDecoder.MicEMessage.OFF_DUTY, event.report().micE().message());
        assertEquals(-71.347166667, event.report().position().longitude(), 0.000001);
    }

    @Test
    public void reportsMalformedAndUnsupportedWithoutThrowingOrLosingRawData() {
        PacketEvent ax25 = AprsReceiver.decode(NOW, 0, new byte[]{1, 2, 3});
        assertEquals(PacketEvent.Layer.AX25, ax25.error().layer());
        assertEquals(PacketDecodeException.Reason.MALFORMED, ax25.error().reason());
        assertEquals("010203", ax25.rawHex());
        assertNull(ax25.source());

        PacketEvent malformed = packet("APRS", "!oops");
        assertEquals(PacketEvent.Layer.APRS, malformed.error().layer());
        assertEquals(PacketDecodeException.Reason.MALFORMED, malformed.error().reason());
        assertEquals("N0CALL-9", malformed.source().toString());
        assertEquals("!oops", malformed.information());

        PacketEvent unsupported = packet("APRS", ":BLNAWX   :Hi");
        assertEquals(PacketEvent.Type.MESSAGE, unsupported.type());
        assertEquals(PacketDecodeException.Reason.UNSUPPORTED, unsupported.error().reason());
        assertNull(unsupported.report());
        assertEquals("Available", packet("APRS", ">Available").comment());
    }

    @Test
    public void reusesWeatherMetadataForPositionlessAndPositionedWeather() {
        PacketEvent positionless = packet("APRS", "_10090556c220s004g005t077h50");
        assertNull(positionless.report());
        assertEquals("077", positionless.weather().get(PacketEvent.WeatherField.TEMPERATURE));
        PacketEvent positioned = packet("APRS", "!4903.50N/07201.75W_220/004g005t077");
        assertNotNull(positioned.report());
        assertEquals(PacketEvent.Type.WEATHER, positioned.type());
        assertEquals("004", positioned.weather().get(PacketEvent.WeatherField.WIND_SPEED));
    }

    private static PacketEvent packet(String destination, String body) {
        return AprsReceiver.decode(NOW, 0, Ax25DecoderTest.wire(destination, 0, "N0CALL", 9, body));
    }
}
