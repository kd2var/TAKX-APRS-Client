package org.takx.aprs.core;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;
import static org.takx.aprs.core.AprsDecoder.*;

public class AprsDecoderTest {
    private static final String PLAIN = "4903.50N/07201.75W>";
    private static final String COMPRESSED = "/5L!!<*e7>7P[";
    private static final double TOLERANCE = 0.000001;

    @Test
    public void decodesUncompressedPositionWithMotionAltitudeAndComment() {
        String body = "!" + PLAIN + "090/012 Field day/A=001234";
        Report report = decode(null, body);
        assertEquals(Kind.STATION, report.kind());
        assertEquals(Format.UNCOMPRESSED, report.format());
        assertCoordinate(49.058333333, -72.029166667, report.position());
        assertEquals(new Symbol('/', '>', null, '/'), report.position().symbol());
        assertEquals(Integer.valueOf(90), report.position().courseDegrees());
        assertEquals(12, report.position().speedKnots(), TOLERANCE);
        assertEquals(376.1232, report.position().altitudeMetres(), TOLERANCE);
        assertEquals("Field day", report.comment());
        assertEquals(body, report.rawInformation());
        assertNull(report.timestamp());
    }

    @Test
    public void decodesTimestampVariantsAndSouthernEasternCoordinates() {
        for (String stamp : List.of("092345z", "092345/", "232359h")) {
            for (char identifier : new char[]{'@', '/'}) {
                Report report = decode(null, identifier + stamp + "4903.50S707201.75E#");
                assertEquals(stamp, report.timestamp());
                assertEquals(new Symbol('\\', '#', '7', '7'), report.position().symbol());
                assertCoordinate(-49.058333333, 72.029166667, report.position());
            }
        }
        Report report = decode(null, "=" + PLAIN + "000/007/A=-00010");
        assertNull(report.position().courseDegrees());
        assertEquals(7, report.position().speedKnots(), TOLERANCE);
        assertEquals(-3.048, report.position().altitudeMetres(), TOLERANCE);
    }

    @Test
    public void centresAllFourAmbiguityLevelsAndUsesLatitudeForLongitude() {
        String[] latitude = {"03.5 ", "03.  ", "0 .  ", "  .  "};
        double[] expectedLatMinutes = {3.55, 3.5, 5, 30};
        double[] expectedLonMinutes = {1.75, 1.5, 5, 30};
        for (int index = 0; index < latitude.length; index++) {
            Report report = decode(null, "!49" + latitude[index] + "N/07201.75W>");
            assertEquals(index + 1, report.position().ambiguity());
            assertCoordinate(49 + expectedLatMinutes[index] / 60, -72 - expectedLonMinutes[index] / 60,
                    report.position());
        }
        assertEquals(2, decode(null, "!4903.  N/07201.  W>").position().ambiguity());
    }

    @Test
    public void decodesAprs101CompressedMotionAndTimestampedOverlay() {
        Report report = decode(null, "=" + COMPRESSED);
        assertEquals(Format.COMPRESSED, report.format());
        assertCoordinate(49.5, -72.750003938, report.position());
        assertEquals(Integer.valueOf(88), report.position().courseDegrees());
        assertEquals(36.232016, report.position().speedKnots(), 0.001);
        assertEquals(0, report.position().ambiguity());
        Report overlay = decode(null, "@092345zh5L!!<*e7>   trail");
        assertEquals(new Symbol('\\', '>', '7', 'h'), overlay.position().symbol());
        assertEquals("092345z", overlay.timestamp());
        assertEquals("trail", overlay.comment());
        assertNull(overlay.position().courseDegrees());
    }

    @Test
    public void decodesAprs101CompressedAltitudeAndRange() {
        Report altitude = decode(null, "=/5L!!<*e7OS]S");
        assertEquals(3047.448, altitude.position().altitudeMetres(), 4);
        assertNull(altitude.position().speedKnots());
        Report range = decode(null, "=/5L!!<*e7>{?!");
        assertEquals(20.1253138, range.position().radioRangeMiles(), TOLERANCE);
        assertNull(range.position().courseDegrees());
    }

    @Test
    public void decodesDireWolfCurrentMicEFixtureFromAx25DestinationAndPayload() {
        // Dire Wolf's own captured fixture: N 42 37.1200, W 071 20.8300; Off Duty, course 151.
        String body = "`c0ol!O[/>=";
        byte[] bytes = Ax25DecoderTest.wire("TRSW1R", 0, "WB2OSZ", 0, body, "WIDE1-1", "WIDE2-2");
        Report report = decode(Ax25Decoder.decode(bytes));
        assertEquals(Format.MIC_E, report.format());
        assertCoordinate(42.618666667, -71.347166667, report.position());
        assertEquals(MicEMessage.OFF_DUTY, report.micE().message());
        assertEquals(MicEVariant.CURRENT, report.micE().variant());
        assertEquals(Integer.valueOf(151), report.position().courseDegrees());
        assertEquals(0, report.position().speedKnots(), TOLERANCE);
        assertEquals(new Symbol('/', '[', null, '/'), report.position().symbol());
        assertEquals(body, report.rawInformation());
    }

    @Test
    public void decodesKenwoodApostropheVariantWithDelAndCustomMessage() {
        // Dire Wolf's captured TM-D700: N 42 25.8900, W 071 02.9900; Custom-0, course 344.
        Report report = decode("ECCU8Y", "'cZ\u007fl#H>/]Go fly a kite!");
        assertCoordinate(42.4315, -71.049833333, report.position());
        assertEquals(MicEVariant.KENWOOD_D700_CURRENT, report.micE().variant());
        assertEquals(MicEMessage.CUSTOM_0, report.micE().message());
        assertEquals(Integer.valueOf(344), report.position().courseDegrees());
        assertEquals("Go fly a kite!", report.comment());
    }

    @Test
    public void decodesMicEAprs101AmbiguityAndBothAmbiguousAxes() {
        Report report = decode("T4SQZZ", "`(_fn\"Oj/");
        assertCoordinate(44.525, -112.125, report.position());
        assertEquals(2, report.position().ambiguity());
        assertEquals(20, report.position().speedKnots(), TOLERANCE);
        assertEquals(Integer.valueOf(251), report.position().courseDegrees());
        assertEquals(MicEMessage.IN_SERVICE, report.micE().message());
        assertEquals(new Symbol('/', 'j', null, '/'), report.position().symbol());
    }

    @Test
    public void decodesMicEAltitudeOverlayAndOptionalExtensions() {
        // Altitude extension and coordinates verified with Dire Wolf's N1ZZN fixture.
        Report captured = decode("T2SP0W", "`c_Vm6hk/]\"49}TM-D710 Mobile Radio=");
        assertCoordinate(42.501166667, -71.126333333, captured.position());
        assertEquals(34, captured.position().altitudeMetres(), TOLERANCE);
        assertEquals(12, captured.position().speedKnots(), TOLERANCE);
        assertEquals(Integer.valueOf(276), captured.position().courseDegrees());
        Report report = decode("T2SP0W", "'c_Vm6hk7`FE01\"4T} test");
        assertEquals(MicEVariant.OLD_OR_DEVICE_CURRENT, report.micE().variant());
        assertEquals(new Symbol('\\', 'k', '7', '7'), report.position().symbol());
        assertEquals(List.of(254, 1), report.micE().telemetry());
        assertEquals(61, report.position().altitudeMetres(), TOLERANCE);
        assertEquals("test", report.comment());
        Report locator = decode("T2SP0W", "`c_Vm6hk/>IO91SX/G Hello");
        assertEquals("IO91SX", locator.micE().maidenhead());
        assertEquals("Hello", locator.comment());
        assertEquals(List.of(114, 0, 0, 113, 0),
                decode("T2SP0W", "`c_Vm6hk/'7200007100").micE().telemetry());
    }

    @Test
    public void decodesLiveAndKilledObjectsAndItemsWithBothPositionFormats() {
        Report object = decode(null, ";Aid Post *092345z" + PLAIN + "Open");
        assertEquals(Kind.OBJECT, object.kind());
        assertEquals(new Entity("Aid Post", true), object.entity());
        assertEquals("092345z", object.timestamp());
        assertEquals("Open", object.comment());
        assertCoordinate(49.058333333, -72.029166667, object.position());
        Report killed = decode(null, ";Aid Post _092345z" + COMPRESSED);
        assertEquals(new Entity("Aid Post", false), killed.entity());
        assertEquals(Format.COMPRESSED, killed.format());

        Report item = decode(null, ")AIDV#2!4903.50N/07201.75WA First Aid Station #2");
        assertEquals(Kind.ITEM, item.kind());
        assertEquals(new Entity("AIDV#2", true), item.entity());
        assertEquals("First Aid Station #2", item.comment());
        assertEquals(new Symbol('/', 'A', null, '/'), item.position().symbol());
        assertNull(item.timestamp());
        Report killedItem = decode(null, ")AIDV#2_A5L!!<*e7>   Closed");
        assertEquals(new Entity("AIDV#2", false), killedItem.entity());
        assertEquals(new Symbol('\\', '>', 'A', 'A'), killedItem.position().symbol());
        assertEquals("Closed", killedItem.comment());
    }

    @Test
    public void preservesVariableLengthItemNameAndAreaDescriptor() {
        Report item = decode(null, ")Test !4903.50N\\07201.75Wl102/203Area");
        assertEquals("Test ", item.entity().name());
        assertEquals("102/203Area", item.comment());
        assertNull(item.position().courseDegrees());
        assertNull(item.position().speedKnots());
    }

    @Test
    public void decodesMicELongitudeWrapAndLowerOctetsAtRest() {
        // APRS101 longitude 9° uses offset +100 and the DEL byte. The apostrophe has no device marker.
        Report report = decode("3325P4", "'\u007fX\u001c\u001c\u001c\u001c>/");
        assertCoordinate(-33.417333333, 9, report.position());
        assertEquals(MicEVariant.OLD_OR_DEVICE_CURRENT, report.micE().variant());
        assertEquals(MicEMessage.EMERGENCY, report.micE().message());
        assertEquals(0, report.position().speedKnots(), TOLERANCE);
        assertNull(report.position().courseDegrees());
    }

    @Test
    public void rejectsMalformedPositionReportsAndDistinguishesUnsupportedVariants() {
        for (String body : List.of("", "!", "!4963.50N/07201.75W>", "!9103.50N/07201.75W>",
                "!4903.5 N/07201.  W>", "!490 .50N/07201.75W>", "!4903.50E/07201.75W>",
                "@002345z" + PLAIN, "/246060h" + PLAIN, "!k5L!!<*e7>   ", "!/5L !<*e7>7P[",
                "!/{{{{<*e7>7P[", ";Short*", ";Aid Post ?092345z" + PLAIN, ")AB!" + PLAIN, ")ABCDEFGHIJ!" + PLAIN)) {
            rejected(PacketDecodeException.Reason.MALFORMED, null, body);
        }
        rejected(PacketDecodeException.Reason.MALFORMED, null, "`c0ol!O[/>=");
        rejected(PacketDecodeException.Reason.MALFORMED, "TRSW1R", "`c0o");
        rejected(PacketDecodeException.Reason.MALFORMED, "TRS11R", "`c\u001ao l!O[/");
        rejected(PacketDecodeException.Reason.MALFORMED, "T2KX0W", "`c_Vm6hk/");
        rejected(PacketDecodeException.Reason.UNSUPPORTED, "TRSW1R", "\u001cMic-E beta");
        rejected(PacketDecodeException.Reason.UNSUPPORTED, "TRSW1R", "`c0ol!O[/\u001d12345");
        rejected(PacketDecodeException.Reason.UNSUPPORTED, null, ":DEST     :message");
    }

    private static void assertCoordinate(double latitude, double longitude, Position position) {
        assertEquals(latitude, position.latitude(), TOLERANCE);
        assertEquals(longitude, position.longitude(), TOLERANCE);
    }

    private static void rejected(PacketDecodeException.Reason reason, String destination, String body) {
        PacketDecodeException error = assertThrows(body, PacketDecodeException.class, () -> decode(destination, body));
        assertEquals(body, reason, error.reason());
    }
}
