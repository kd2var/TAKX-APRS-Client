package org.takx.aprs.receive;

import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.core.PacketDecodeException;

/** Immutable diagnostic event, including when only part of the packet could be decoded. */
public record PacketEvent(Instant receivedAt, int radioPort, byte[] rawAx25, Ax25Decoder.UiFrame frame,
                          Type type, AprsDecoder.Report report, String comment,
                          Map<WeatherField, String> weather, ParseError error, String weatherReportTime) {
    public enum Direction { RX }
    public enum Type { POSITION, MIC_E, WEATHER, OBJECT, ITEM, STATUS, MESSAGE, BULLETIN, TACTICAL_MESSAGE, TELEMETRY, UNKNOWN }
    public enum Layer { AX25, TNC2, APRS }
    public enum WeatherField {
        WIND_DIRECTION, WIND_SPEED, WIND_GUST, TEMPERATURE, HUMIDITY, BAROMETER,
        RAIN_1_HOUR, RAIN_24_HOURS, RAIN_SINCE_MIDNIGHT,
        WIND_SPEED_UNIT, LUMINOSITY, SNOW_24_HOURS, RAW_RAIN_COUNTER
    }

    public record ParseError(Layer layer, PacketDecodeException.Reason reason, String message) {}

    public PacketEvent(Instant receivedAt, int radioPort, byte[] rawAx25, Ax25Decoder.UiFrame frame,
                       Type type, AprsDecoder.Report report, String comment,
                       Map<WeatherField, String> weather, ParseError error) {
        this(receivedAt, radioPort, rawAx25, frame, type, report, comment, weather, error, null);
    }

    public PacketEvent {
        rawAx25 = rawAx25.clone();
        weather = Map.copyOf(weather);
    }

    public Direction direction() { return Direction.RX; }
    @Override public byte[] rawAx25() { return rawAx25.clone(); }
    public String rawHex() { return HexFormat.of().formatHex(rawAx25); }
    public Ax25Decoder.Address source() { return frame == null ? null : frame.source(); }
    public Ax25Decoder.Address destination() { return frame == null ? null : frame.destination(); }
    public List<Ax25Decoder.Repeater> path() { return frame == null ? List.of() : frame.repeaters(); }
    public AprsMessage message() {
        var reception = messageReception();
        return reception == null ? null : reception.message();
    }
    public AprsMessage.Reception messageReception() {
        return type == Type.MESSAGE && error == null && frame != null ? AprsMessage.decodeReception(frame) : null;
    }
    public AprsMessage.Envelope messageEnvelope() {
        return error == null && frame != null && (type == Type.MESSAGE || type == Type.BULLETIN || type == Type.TACTICAL_MESSAGE)
                ? AprsMessage.envelope(frame) : null;
    }
    public String information() { return frame == null ? null : frame.informationText(); }
}
