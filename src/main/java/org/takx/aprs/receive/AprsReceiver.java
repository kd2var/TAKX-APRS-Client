package org.takx.aprs.receive;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import org.takx.aprs.agwpe.AgwpeFrame;
import org.takx.aprs.core.AprsBroadcast;
import org.takx.aprs.core.AprsDecoder;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder;
import org.takx.aprs.core.PacketDecodeException;

/** Bridges the transport to the decoders and publishes one event per raw receive envelope. */
public final class AprsReceiver implements Consumer<AgwpeFrame> {
    private static final System.Logger LOG = System.getLogger(AprsReceiver.class.getName());
    private final Clock clock;
    private final Consumer<PacketEvent> listener;

    public AprsReceiver(Clock clock, Consumer<PacketEvent> listener) {
        this.clock = Objects.requireNonNull(clock);
        this.listener = Objects.requireNonNull(listener);
    }

    @Override
    public void accept(AgwpeFrame envelope) {
        if (envelope.kind() == AgwpeFrame.RAW_RECEIVED) {
            var event = decode(clock.instant(), envelope.port(), envelope.ax25Bytes());
            if (event.type() == PacketEvent.Type.MESSAGE) {
                LOG.log(System.Logger.Level.DEBUG,
                        "Direwolf AGWPE port {0}: decoded AX.25 message frame {1} → {2}",
                        envelope.port(), event.source(), event.destination());
            }
            listener.accept(event);
        }
    }

    public static PacketEvent decode(Instant receivedAt, int radioPort, byte[] bytes) {
        byte[] raw = Objects.requireNonNull(bytes).clone();
        Ax25Decoder.UiFrame frame;
        try {
            frame = Ax25Decoder.decode(raw);
        } catch (PacketDecodeException error) {
            return new PacketEvent(receivedAt, radioPort, raw, null, PacketEvent.Type.UNKNOWN,
                    null, null, Map.of(), error(PacketEvent.Layer.AX25, error));
        }

        return decodePayload(receivedAt, radioPort, raw, frame);
    }

    public static PacketEvent decodeTnc2(Instant time, String line) {
        byte[] raw = line.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        try {
            return decodePayload(time, -1, raw, Ax25Decoder.fromTnc2(line));
        } catch (PacketDecodeException failure) {
            return new PacketEvent(time, -1, raw, null, PacketEvent.Type.UNKNOWN,
                    null, null, Map.of(), error(PacketEvent.Layer.TNC2, failure));
        }
    }

    private static PacketEvent decodePayload(Instant receivedAt, int radioPort, byte[] raw,
                                             Ax25Decoder.UiFrame frame) {
        String information = frame.informationText();
        PacketEvent.Type type = type(information);
        if (type == PacketEvent.Type.STATUS) {
            return new PacketEvent(receivedAt, radioPort, raw, frame, type, null,
                    information.substring(1).strip(), Map.of(), null);
        }
        if (type == PacketEvent.Type.WEATHER) {
            var weather = AprsWeather.decode(information, null);
            if (weather == null) {
                return new PacketEvent(receivedAt, radioPort, raw, frame, type, null, null, Map.of(),
                        new PacketEvent.ParseError(PacketEvent.Layer.APRS, PacketDecodeException.Reason.MALFORMED,
                                "Invalid positionless weather timestamp"));
            }
            return weather(receivedAt, radioPort, raw, frame, null, weather);
        }
        try {
            if (type == PacketEvent.Type.MESSAGE) {
                var envelope = AprsMessage.envelope(frame);
                if (AprsBroadcast.bulletin(envelope) != null) {
                    type = PacketEvent.Type.BULLETIN;
                } else {
                    try {
                        AprsMessage.decodeReception(frame);
                    } catch (PacketDecodeException failure) {
                        if (failure.reason() != PacketDecodeException.Reason.UNSUPPORTED) throw failure;
                        try {
                            AprsBroadcast.groupName(envelope.addressee());
                        } catch (IllegalArgumentException unsupported) {
                            throw failure;
                        }
                        AprsBroadcast.groupText(envelope);
                        type = PacketEvent.Type.TACTICAL_MESSAGE;
                    }
                }
                return new PacketEvent(receivedAt, radioPort, raw, frame, type, null, null, Map.of(), null);
            }
            AprsDecoder.Report report = AprsDecoder.decode(frame);
            var weather = AprsWeather.decode(information, report);
            if (weather != null) {
                return weather(receivedAt, radioPort, raw, frame, report, weather);
            }
            return new PacketEvent(receivedAt, radioPort, raw, frame, type, report,
                    report.comment(), Map.of(), null);
        } catch (PacketDecodeException error) {
            return new PacketEvent(receivedAt, radioPort, raw, frame, type, null, null,
                    Map.of(), error(PacketEvent.Layer.APRS, error));
        }
    }

    private static PacketEvent.Type type(String information) {
        if (information.isEmpty()) {
            return PacketEvent.Type.UNKNOWN;
        }
        if (AprsMessage.isMessageInformation(information)) {
            return PacketEvent.Type.MESSAGE;
        }
        return switch (information.charAt(0)) {
            case '!', '=', '@', '/' -> PacketEvent.Type.POSITION;
            case '`', '\'', 0x1c, 0x1d -> PacketEvent.Type.MIC_E;
            case '_' -> PacketEvent.Type.WEATHER;
            case '>' -> PacketEvent.Type.STATUS;
            case ';' -> PacketEvent.Type.OBJECT;
            case ')' -> PacketEvent.Type.ITEM;
            case 'T' -> information.startsWith("T#") ? PacketEvent.Type.TELEMETRY : PacketEvent.Type.UNKNOWN;
            default -> PacketEvent.Type.UNKNOWN;
        };
    }

    private static PacketEvent weather(Instant time, int port, byte[] raw, Ax25Decoder.UiFrame frame,
                                       AprsDecoder.Report report, AprsWeather.Data weather) {
        return new PacketEvent(time, port, raw, frame, PacketEvent.Type.WEATHER,
                report, weather.comment(), weather.fields(), null, weather.timestamp());
    }

    private static PacketEvent.ParseError error(PacketEvent.Layer layer, PacketDecodeException error) {
        return new PacketEvent.ParseError(layer, error.reason(), error.getMessage());
    }
}
