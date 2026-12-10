package org.takx.aprs.plugin;

import java.util.ArrayDeque;
import java.util.List;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Map;
import org.takx.aprs.agwpe.AgwpeFrame;
import org.takx.aprs.agwpe.AgwpeTransport;
import org.takx.aprs.transport.RfFrame;
import org.takx.aprs.core.Ax25Decoder.Address;
import java.util.Locale;
import java.util.stream.Collectors;

import org.takx.aprs.receive.PacketEvent;

final class PacketMonitor {
    private final int capacity;
    private final ArrayDeque<PacketEvent> events = new ArrayDeque<>();
    private long revision;

    PacketMonitor(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Monitor capacity must be positive");
        }
        this.capacity = capacity;
    }

    private record Observation(String direction, String protocol, String classification, String diagnostic) {}

    private final Map<PacketEvent, Observation> observations = new IdentityHashMap<>();

    synchronized void receive(PacketEvent event) {
        receive(event, null, null, null);
    }

    synchronized void receive(PacketEvent event, AgwpeFrame envelope, String decision, Address local) {
        var frame = envelope == null ? null : new RfFrame(AgwpeTransport.PROTOCOL, envelope.port(),
                envelope.ax25Bytes(), envelope.wireBytes());
        receiveRf(event, frame, frame != null || decision != null, decision, local);
    }

    synchronized void receiveRf(PacketEvent event, RfFrame envelope, boolean diagnostics, String decision, Address local) {
        String protocol = envelope == null ? AgwpeTransport.PROTOCOL : envelope.protocol();
        String classification = event.type().name();
        if (event.type() == PacketEvent.Type.OBJECT && event.report() != null) {
            var report = event.report();
            String action = "live (first observed)";
            if (!report.entity().alive()) {
                action = "kill";
            } else {
                var previous = events.descendingIterator();
                while (previous.hasNext()) {
                    var prior = previous.next();
                    if (prior.type() == PacketEvent.Type.OBJECT && prior.report() != null
                            && event.source().equals(prior.source())
                            && report.entity().name().equals(prior.report().entity().name())) {
                        if (prior.report().entity().alive()) {
                            action = report.position().equals(prior.report().position())
                                    && java.util.Objects.equals(report.comment(), prior.report().comment())
                                    ? "repeat" : "update";
                        }
                        break;
                    }
                }
            }
            classification = "Object " + action + " · "
                    + (event.source().equals(local) ? "local source received over " + protocol : "received from another station")
                    + (event.path().stream().anyMatch(repeater -> repeater.repeated()) ? " · digipeated (H bit)" : "");
        }
        add(event, new Observation("RX", protocol, classification, diagnostics ? diagnostic(event, envelope, decision) : ""));
    }

    synchronized void submitted(PacketEvent event, PluginSession.ObjectAction action) {
        submitted(event, action, AgwpeTransport.PROTOCOL);
    }

    synchronized void submitted(PacketEvent event, PluginSession.ObjectAction action, String protocol) {
        add(event, new Observation("TX", protocol, "Object " + action.name().toLowerCase(Locale.ROOT)
                + " · submitted via " + protocol, "Queue acceptance and RF transmission unconfirmed"));
    }

    synchronized void submittedBeacon(PacketEvent event, String protocol) {
        add(event, new Observation("TX", protocol, "Beacon submitted via " + protocol, "Delivery unconfirmed"));
    }

    synchronized void submittedBroadcast(PacketEvent event, String protocol, String type) {
        add(event, new Observation("TX", protocol, type + " submitted via " + protocol, "Delivery unconfirmed"));
    }

    private void add(PacketEvent event, Observation observation) {
        if (events.size() == capacity) {
            observations.remove(events.removeFirst());
        }
        events.addLast(event);
        observations.put(event, observation);
        revision++;
    }

    synchronized String direction(PacketEvent event) {
        var observation = observations.get(event);
        return observation == null ? "RX" : observation.direction();
    }

    synchronized String protocol(PacketEvent event) {
        var observation = observations.get(event);
        return observation == null ? "" : observation.protocol();
    }

    synchronized String classification(PacketEvent event) {
        var observation = observations.get(event);
        return observation == null ? event.type().name() : observation.classification();
    }

    synchronized String details(PacketEvent event) {
        var report = event.report();
        var observation = observations.get(event);
        String object = "";
        if (event.type() == PacketEvent.Type.OBJECT && report != null) {
            var point = report.position();
            object = "\nObject name: " + report.entity().name() + "\nObject timestamp: " + report.timestamp()
                    + "\nSymbol: " + point.symbol().wireTable() + point.symbol().code()
                    + "\nCoordinates: " + point.latitude() + ", " + point.longitude();
        }
        return classification(event) + "\n" + raw(event) + (event.radioPort() == -1 ? "\nTNC2 hex: " : "\nAX.25 hex: ") + event.rawHex()
                + "\nTransport: " + protocol(event) + (event.radioPort() == -1 ? "" : "\nRadio port: " + event.radioPort()) + "\nTime: " + ("TX".equals(direction(event)) ? LocalTimeDisplay.readable(event.receivedAt())
                        : LocalTimeDisplay.format(event.receivedAt()))
                + object + "\n" + error(event)
                + (observation == null || observation.diagnostic().isEmpty() ? "" : "\n" + observation.diagnostic().stripLeading());
    }

    private static String diagnostic(PacketEvent event, RfFrame envelope, String decision) {
        if (envelope == null && decision == null) {
            return "";
        }
        String details = envelope == null ? "" : "\nRaw " + envelope.protocol() + " envelope: "
                + HexFormat.of().formatHex(envelope.envelope());
        String info = event.information();
        if (info != null) {
            int end = info.indexOf(':');
            details += "\nThird-party wrapper: " + info.startsWith("}");
            if (info.startsWith("}") && end > 0) {
                details += "\nInner header: " + displayText(info.substring(1, end));
            }
        }
        var reception = event.messageReception();
        if (reception != null) {
            var message = reception.message();
            details += "\nMessage sender: " + reception.sender() + "\nMessage addressee: " + message.recipient()
                    + "\nMessage number: " + java.util.Objects.toString(message.number(), "none")
                    + "\nMessage classification: " + message.type()
                    + (message.replyAck() == null ? "" : "\nReply-ACK number: " + message.replyAck());
        }
        return details + "\nReceive decision: " + (decision != null ? decision
                : event.error() != null ? error(event) : "No APRS message");
    }

    synchronized long revision() {
        return revision;
    }

    synchronized List<PacketEvent> snapshot() {
        return List.copyOf(events);
    }

    static String path(PacketEvent event) {
        return event.path().stream().map(repeater -> repeater.address().toString() + (repeater.repeated() ? "*" : ""))
                .collect(Collectors.joining(","));
    }

    static String raw(PacketEvent event) {
        if (event.radioPort() == -1) {
            return displayText(new String(event.rawAx25(), java.nio.charset.StandardCharsets.ISO_8859_1));
        }
        if (event.source() == null) {
            return event.rawHex();
        }
        String path = path(event);
        return event.source() + ">" + event.destination() + (path.isEmpty() ? "" : "," + path)
                + ":" + displayText(event.information());
    }

    static String displayText(String value) {
        if (value == null) {
            return "";
        }
        var result = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isISOControl(character)) {
                result.append(String.format(Locale.ROOT, "<0x%02X>", (int) character));
            } else {
                result.append(character);
            }
        }
        return result.toString();
    }

    static String error(PacketEvent event) {
        return event.error() == null ? ""
                : event.error().layer() + " " + event.error().reason() + ": " + event.error().message();
    }

    synchronized boolean matchesObserved(PacketEvent event, String filter) {
        return matches(event, filter, direction(event), classification(event));
    }

    static boolean matches(PacketEvent event, String filter) {
        return matches(event, filter, "RX", event.type().name());
    }

    private static boolean matches(PacketEvent event, String filter, String direction, String classification) {
        String needle = filter.strip().toLowerCase(Locale.ROOT);
        return needle.isEmpty() || (event.receivedAt() + " " + direction + " " + raw(event) + " " + classification
                + " " + error(event)).toLowerCase(Locale.ROOT).contains(needle);
    }
}
