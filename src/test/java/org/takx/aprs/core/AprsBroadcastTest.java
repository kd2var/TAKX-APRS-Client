package org.takx.aprs.core;

import java.time.Instant;
import java.util.List;
import org.junit.Test;
import org.takx.aprs.core.AprsBroadcast.Bulletin;
import org.takx.aprs.core.AprsBroadcast.Kind;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;

import static org.junit.Assert.*;

public class AprsBroadcastTest {
    private static final PositionBeacon.Content ROUTE = new PositionBeacon.Content(
            PositionBeacon.parseAddress("N0CALL-9"), PositionBeacon.parseAddress("APZTKX"),
            PositionBeacon.parsePath("WIDE1-1,WIDE2-1"), new AprsDecoder.Symbol('/', '>', null, '/'), "");

    @Test
    public void readsAprs101BulletinAndAnnouncementExamples() {
        check(":BLN3     :Snow expected in Tampa RSN", Kind.GENERAL, "3", "");
        check(":BLNQ     :Mt St Helen digi will be QRT this weekend", Kind.ANNOUNCEMENT, "Q", "");
        check(":BLN4WX   :Stand by your snowplows", Kind.GROUP, "4", "WX");
        check(":BLN1ABCDE:Full address", Kind.GROUP, "1", "ABCDE");
    }

    @Test
    public void usesInnerSenderAndPreservesRawThirdPartyFrame() {
        String line = "IGATE>APRS,WIDE1-1:}N0CALL-12>APRS,TCPIP,IGATE*::BLN1ARES :Net at 8";
        var packet = AprsReceiver.decodeTnc2(Instant.EPOCH, line);
        assertEquals(PacketEvent.Type.BULLETIN, packet.type());
        assertEquals("IGATE", packet.source().toString());
        assertEquals("N0CALL-12", packet.messageEnvelope().sender().toString());
        assertEquals("ARES", AprsBroadcast.bulletin(packet.messageEnvelope()).group());
        assertEquals(line, new String(packet.rawAx25(), java.nio.charset.StandardCharsets.US_ASCII));
        assertNull(packet.messageReception());
    }

    @Test
    public void rejectsUnsupportedAddressesAndMalformedText() {
        assertEquals(PacketDecodeException.Reason.UNSUPPORTED, packet(":BLNAWX   :No").error().reason());
        assertEquals(PacketDecodeException.Reason.MALFORMED, packet(":BLN1     :Bad|text").error().reason());
        assertEquals(PacketDecodeException.Reason.MALFORMED, packet(":BLN1     :" + "A".repeat(68)).error().reason());
        assertEquals(PacketDecodeException.Reason.MALFORMED, packet(":BLN1    :bad padding").error().reason());
        assertThrows(IllegalArgumentException.class, () -> new Bulletin(Kind.ANNOUNCEMENT, "1", "", "test"));
        assertThrows(IllegalArgumentException.class, () -> new Bulletin(Kind.GROUP, "A", "ARES", "test"));
        assertThrows(IllegalArgumentException.class, () -> new Bulletin(Kind.GROUP, "1", "A RES", "test"));
        assertThrows(IllegalArgumentException.class, () -> new Bulletin(Kind.GROUP, "1", "LONGER", "test"));
        assertThrows(IllegalArgumentException.class, () -> new Bulletin(Kind.GENERAL, "1", "", "café"));
        assertThrows(IllegalArgumentException.class, () -> new Bulletin(Kind.GENERAL, "1", "", "").encode(ROUTE));
    }

    @Test
    public void encodesExactUnnumberedWireWithRouteAndMaximumBody() {
        String text = "X".repeat(66) + "{";
        var frame = Ax25Decoder.decode(new Bulletin(Kind.GROUP, "1", "ARES", text).encode(ROUTE));
        assertEquals(ROUTE.source(), frame.source());
        assertEquals(ROUTE.destination(), frame.destination());
        assertEquals(ROUTE.path(), frame.repeaters().stream().map(Ax25Decoder.Repeater::address).toList());
        assertEquals(":BLN1ARES :" + text, frame.informationText());
        var general = new Bulletin(Kind.GENERAL, "9", "", "ack23");
        assertEquals(":BLN9     :ack23", Ax25Decoder.decode(general.encode(ROUTE)).informationText());
        assertEquals(general, AprsBroadcast.bulletin(packet(":BLN9     :ack23").messageEnvelope()));
    }

    @Test
    public void groupsUseTacticalAddressAndNeverAddNumber() {
        assertEquals(":SKYWARN  :Net check-in", Ax25Decoder.decode(
                AprsBroadcast.encodeGroup(ROUTE, "skywarn", "Net check-in")).informationText());
        assertEquals(":SKYWARN-1:Net", Ax25Decoder.decode(
                AprsBroadcast.encodeGroup(ROUTE, "SKYWARN-1", "Net")).informationText());
        var tactical = packet(":SKYWARN  :Net{12}34");
        assertEquals(PacketEvent.Type.TACTICAL_MESSAGE, tactical.type());
        assertEquals(new AprsBroadcast.GroupText("Net", "12"), AprsBroadcast.groupText(tactical.messageEnvelope()));
        assertNull(AprsBroadcast.groupText(packet(":SKYWARN  :ack12").messageEnvelope()));
        assertEquals(PacketEvent.Type.MESSAGE, packet(":ARES     :Net").type());
        for (String group : List.of("", "A RES", "ABCDEFGHIJ", "BLN1", "-GROUP")) {
            assertThrows(IllegalArgumentException.class, () -> AprsBroadcast.groupName(group));
        }
        assertThrows(IllegalArgumentException.class, () -> AprsBroadcast.encodeGroup(ROUTE, "ARES", "X".repeat(68)));
        assertThrows(IllegalArgumentException.class, () -> AprsBroadcast.encodeGroup(ROUTE, "ARES", "ack12"));
    }

    private static void check(String information, Kind kind, String id, String group) {
        var packet = packet(information);
        assertEquals(PacketEvent.Type.BULLETIN, packet.type());
        assertNull(packet.error());
        assertEquals(new Bulletin(kind, id, group, information.substring(11)),
                AprsBroadcast.bulletin(packet.messageEnvelope()));
    }

    private static PacketEvent packet(String information) {
        return AprsReceiver.decodeTnc2(Instant.EPOCH, "N0CALL-9>APRS:" + information);
    }
}
