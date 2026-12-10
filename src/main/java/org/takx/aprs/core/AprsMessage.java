package org.takx.aprs.core;

import java.util.Locale;
import java.util.regex.Pattern;

import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.PositionBeacon.Content;

/** APRS direct station message and its independent acknowledgment protocol. */
public record AprsMessage(Address recipient, Type type, String body, String number, String replyAck) {
    public enum Type { TEXT, ACK, REJECT }

    private static final Pattern NUMBER = Pattern.compile("[A-Za-z0-9]{1,5}");
    private static final Pattern REPLY_ACK = Pattern.compile("([A-Za-z0-9]{1,5})}([A-Za-z0-9]{2})?");
    private static final Pattern RESPONSE = Pattern.compile("(ack|rej)([A-Za-z0-9]{1,5})(?:}[A-Za-z0-9]{2}|})?");

    public static Address stationAddress(String value) {
        var address = PositionBeacon.parseAddress(value);
        if (address.callsign().matches("ALL|QST|CQ|BLN[0-9A-Z].*")) {
            throw new IllegalArgumentException("Enter an APRS callsign with optional SSID 0–15");
        }
        return address;
    }

    public record Reception(Address sender, AprsMessage message) {}
    public record Envelope(Address sender, String addressee, String text) {}

    public static boolean isMessageInformation(String information) {
        if (information.startsWith(":")) {
            return true;
        }
        int separator = information.startsWith("}") ? information.indexOf(':') : -1;
        return separator >= 0 && information.startsWith(":", separator + 1);
    }

    public static Reception decodeReception(Ax25Decoder.UiFrame frame) {
        var envelope = envelope(frame);
        return new Reception(envelope.sender(), decode(envelope.addressee(), envelope.text()));
    }

    public static Envelope envelope(Ax25Decoder.UiFrame frame) {
        String information = frame.informationText();
        Address sender = frame.source();
        if (information.startsWith("}")) {
            int separator = information.indexOf(':');
            int sourceEnd = information.indexOf('>');
            PacketDecodeException.require(sourceEnd > 1 && sourceEnd + 1 < separator,
                    "Invalid APRS third-party message header");
            try {
                sender = stationAddress(information.substring(1, sourceEnd));
            } catch (IllegalArgumentException invalid) {
                throw new PacketDecodeException(PacketDecodeException.Reason.MALFORMED,
                        "Invalid APRS third-party message source");
            }
            information = information.substring(separator + 1);
        }
        return envelope(sender, information);
    }

    public static AprsMessage decode(String information) {
        var envelope = envelope(null, information);
        return decode(envelope.addressee(), envelope.text());
    }

    private static Envelope envelope(Address sender, String information) {
        PacketDecodeException.require(information != null && information.length() >= 11
                && information.charAt(0) == ':' && information.charAt(10) == ':',
                "Invalid APRS message addressee field");
        String addressee = information.substring(1, 10).stripTrailing();
        PacketDecodeException.require(!addressee.isEmpty() && printable(addressee), "Invalid APRS message addressee");
        int end = information.length();
        while (end > 11 && (information.charAt(end - 1) == '\r' || information.charAt(end - 1) == '\n')) {
            end--;
        }
        return new Envelope(sender, addressee, information.substring(11, end));
    }

    private static AprsMessage decode(String addressee, String text) {
        Address recipient;
        try {
            recipient = stationAddress(addressee);
        } catch (IllegalArgumentException nonStation) {
            throw PacketDecodeException.unsupported("APRS non-station message");
        }
        var response = RESPONSE.matcher(text);
        if (response.matches() && (!text.contains("}") || text.endsWith("}") || response.group(2).length() == 2)) {
            return new AprsMessage(recipient, response.group(1).equals("ack") ? Type.ACK : Type.REJECT,
                    "", response.group(2), null);
        }
        int delimiter = text.lastIndexOf('{');
        String number = null;
        String reply = null;
        if (delimiter >= 0) {
            number = text.substring(delimiter + 1);
            var extension = REPLY_ACK.matcher(number);
            if (extension.matches()) {
                number = extension.group(1);
                reply = extension.group(2);
            }
            PacketDecodeException.require(NUMBER.matcher(number).matches(), "Invalid APRS message number");
            text = text.substring(0, delimiter);
        }
        PacketDecodeException.require(validText(text), "Invalid APRS message text");
        return new AprsMessage(recipient, Type.TEXT, text, number, reply);
    }

    public static byte[] encodeText(Content route, Address recipient, String body, String number) {
        if (body == null || body.isBlank() || !validText(body)) {
            throw new IllegalArgumentException("Use 1–67 printable ASCII characters without |, ~ or {");
        }
        return encode(route, recipient, body + "{" + validateNumber(number));
    }

    public static byte[] encodeAck(Content route, Address recipient, String number) {
        return encode(route, recipient, "ack" + validateNumber(number));
    }

    private static byte[] encode(Content route, Address recipient, String text) {
        String call = stationAddress(recipient.toString()).toString();
        return PositionBeacon.encodeUi(route, String.format(Locale.ROOT, ":%-9s:%s", call, text));
    }

    private static String validateNumber(String number) {
        if (number == null || !NUMBER.matcher(number).matches()) {
            throw new IllegalArgumentException("Use a 1–5 character APRS message number");
        }
        return number;
    }

    static boolean validText(String body) {
        return body.length() <= 67 && printable(body)
                && body.indexOf('|') < 0 && body.indexOf('~') < 0 && body.indexOf('{') < 0;
    }

    static boolean printable(String text) {
        return text.chars().allMatch(value -> value >= 32 && value <= 126);
    }
}
