package org.takx.aprs.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class AprsPacketParserTest {
    private static final String HEADER = "N0CALL-9>APRS,WIDE1-1:";
    private static final String POSITION = "!4903.50N/07201.75W>";

    @Test
    public void classifiesOriginalDataTypeIdentifiers() {
        for (String prefix : new String[]{"!", "=", "@", "/"}) {
            assertEquals(AprsPacketParser.PacketType.POSITION,
                    AprsPacketParser.getPacketType(HEADER + prefix));
        }
        assertEquals(AprsPacketParser.PacketType.WEATHER, AprsPacketParser.getPacketType(HEADER + "_"));
        assertEquals(AprsPacketParser.PacketType.OBJECT, AprsPacketParser.getPacketType(HEADER + ";OBJECT"));
        assertEquals(AprsPacketParser.PacketType.ITEM, AprsPacketParser.getPacketType(HEADER + ")ITEM"));
        assertEquals(AprsPacketParser.PacketType.MESSAGE, AprsPacketParser.getPacketType(HEADER + ":DEST     :Hi"));
        assertEquals(AprsPacketParser.PacketType.STATUS, AprsPacketParser.getPacketType(HEADER + ">On air"));
        assertEquals(AprsPacketParser.PacketType.UNKNOWN, AprsPacketParser.getPacketType(HEADER + "T#001,001,002"));
    }

    @Test
    public void extractsSymbolsFromBothPositionLayouts() {
        assertEquals("/>", AprsPacketParser.getAprsSymbol(HEADER + POSITION));
        assertEquals("\\#", AprsPacketParser.getAprsSymbol(HEADER + "=4903.50N\\07201.75W#"));
        assertEquals("/-", AprsPacketParser.getAprsSymbol(HEADER + "@092345z4903.50N/07201.75W-"));
        assertEquals("\\#", AprsPacketParser.getAprsSymbol(HEADER + "/123456h4903.50N\\07201.75W#"));
        assertEquals("/>", AprsPacketParser.getAprsSymbol(HEADER + "!4903.  N/07201.  W>"));
    }

    @Test
    public void normalizesBaseTablesAndPreservesOverlaySeparately() {
        assertEquals("/>", AprsPacketParser.normalizeAprsSymbol("/>"));
        assertEquals("\\#", AprsPacketParser.normalizeAprsSymbol("\\#"));
        assertEquals("\\#", AprsPacketParser.normalizeAprsSymbol("A#"));
        assertEquals("/>", AprsPacketParser.normalizeAprsSymbol("?#"));
        assertEquals("/>", AprsPacketParser.normalizeAprsSymbol(null));
        for (char overlay : new char[]{'A', '7'}) {
            String packet = HEADER + "!4903.50N" + overlay + "07201.75W#";
            assertEquals("" + overlay + "#", AprsPacketParser.getAprsSymbol(packet));
            AprsPacketParser.ParsedData data = AprsPacketParser.parse(packet, null, "/-");
            assertEquals("\\#", data.symbol);
            assertEquals(Character.valueOf(overlay), data.overlay);
        }
        AprsPacketParser.ParsedData hinted = AprsPacketParser.parse(null, null, "B#");
        assertEquals("\\#", hinted.symbol);
        assertEquals(Character.valueOf('B'), hinted.overlay);
        assertNull(AprsPacketParser.parse(HEADER + POSITION).overlay);
    }

    @Test
    public void extractsCompletePositionTailAndHonorsExplicitComment() {
        String packet = HEADER + POSITION + "090/012/A=001234 hello:! there";
        assertEquals("090/012/A=001234 hello:! there", AprsPacketParser.extractComment(packet));
        assertEquals("Overlook", AprsPacketParser.extractComment(
                HEADER + "@092345z4903.50N/07201.75W>Overlook"));
        assertEquals("supplied", AprsPacketParser.parse(packet, "supplied", null).comment);
        assertEquals("", AprsPacketParser.parse(packet, "", null).comment);
        assertEquals("", AprsPacketParser.extractComment(HEADER + ":DEST     :! not a position"));
    }

    @Test
    public void preservesCourseSpeedAltitudeAndMetadataCleanup() {
        AprsPacketParser.ParsedData data = AprsPacketParser.parse(
                HEADER + POSITION + "090/012PHG1234/RNG0001/DFS1111/Field    day/A=001234");
        assertEquals("090", data.course);
        assertEquals("012", data.speed);
        assertEquals("001234", data.altitude);
        assertEquals("Field day", data.comment);
        assertEquals("-0123", AprsPacketParser.parse(HEADER + POSITION + "/A=-0123").altitude);
        assertEquals("001234", AprsPacketParser.parse(HEADER + POSITION + "/A=001234").altitude);
    }

    @Test
    public void extractsOriginalWeatherFieldsAndKeepsHumanComment() {
        String fields = "t077r005p012P003L020h50b10145 Weather t123 at L200";
        AprsPacketParser.ParsedData data = AprsPacketParser.parse(
                HEADER + "!4903.50N/07201.75W_220/004g005" + fields);
        assertEquals(AprsPacketParser.PacketType.WEATHER, data.type);
        assertEquals("220", data.windDirection);
        assertEquals("004", data.windSpeed);
        assertEquals("005", data.windGust);
        assertEquals("077", data.temperature);
        assertEquals("005", data.rain1Hour);
        assertEquals("012", data.rain24Hour);
        assertEquals("003", data.rainSinceMidnight);
        assertEquals("50", data.humidity);
        assertEquals("10145", data.barometer);
        assertEquals("Weather t123 at L200", data.comment);
        assertNull(data.course);
    }

    @Test
    public void keepsLegacyWeatherPromotionAndParsesPositionlessWind() {
        AprsPacketParser.ParsedData legacy = AprsPacketParser.parse(HEADER + POSITION, "220/004g005t077", null);
        assertEquals(AprsPacketParser.PacketType.WEATHER, legacy.type);
        assertEquals("077", legacy.temperature);

        AprsPacketParser.ParsedData positionless = AprsPacketParser.parse(
                HEADER + "_10090556c220s004g005t077");
        assertEquals(AprsPacketParser.PacketType.WEATHER, positionless.type);
        assertEquals("220", positionless.windDirection);
        assertEquals("004", positionless.windSpeed);
        assertEquals("005", positionless.windGust);
        assertEquals("077", positionless.temperature);
    }

    @Test
    public void leavesOrdinaryCommentsAlone() {
        AprsPacketParser.ParsedData data = AprsPacketParser.parse(
                HEADER + POSITION + "Unit123 L200 h50 A=1234567");
        assertEquals("Unit123 L200 h50 A=1234567", data.comment);
        assertNull(data.temperature);
        assertNull(data.humidity);
        assertNull(data.altitude);
        assertEquals("!!!", AprsPacketParser.parse(HEADER + POSITION + "!!!").comment);
    }

    @Test
    public void handlesMalformedAndIncompleteInput() {
        for (String packet : new String[]{null, "", "!4903.50N/07201.75W>", HEADER, "noise:!bad"}) {
            AprsPacketParser.ParsedData data = AprsPacketParser.parse(packet);
            assertEquals(AprsPacketParser.PacketType.UNKNOWN, data.type);
            assertNull(data.symbol);
            assertEquals("", data.comment);
        }
        for (String body : new String[]{"!", "!4903.50N/07201.75W", "!long malformed body to reject",
                "@/4903.50N/07201.75W>", "!/5L!!<*e7>7P[compressed payload"}) {
            assertNull(AprsPacketParser.getAprsSymbol(HEADER + body));
            assertEquals("", AprsPacketParser.extractComment(HEADER + body));
        }
        assertEquals("/-", AprsPacketParser.parse(HEADER + "!", null, "/-").symbol);
        assertNull(AprsPacketParser.parse(HEADER + "_incomplete weather").windSpeed);
    }

    @Test
    public void extractsAndNormalizesCallsignWithoutRemovingSsid() {
        assertEquals("N0CALL-9", AprsPacketParser.getSourceCallsign(HEADER + POSITION));
        assertEquals("I0ABC-7", AprsPacketParser.getSourceCallsign(" i0abc-7 >APRS:>Hi"));
        assertEquals("N0CALL-9", AprsPacketParser.normalizeCallsign(" n0call-9 "));
        assertNull(AprsPacketParser.getSourceCallsign("broken header:>status"));
        assertNull(AprsPacketParser.normalizeCallsign(" "));
    }
}
