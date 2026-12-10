package org.takx.aprs.core;

import java.util.Locale;

import org.takx.aprs.core.AprsMessage.Envelope;
import org.takx.aprs.core.PositionBeacon.Content;

/** APRS101 chapter 14 broadcast addresses and unnumbered message encoding. */
public final class AprsBroadcast {
    public enum Kind {
        GENERAL("General bulletin", 20), ANNOUNCEMENT("Announcement", 60), GROUP("Named group bulletin", 20);

        private final String label;
        private final int defaultMinutes;

        Kind(String label, int defaultMinutes) {
            this.label = label;
            this.defaultMinutes = defaultMinutes;
        }

        public int defaultMinutes() { return defaultMinutes; }
        public int minimumMinutes() { return this == ANNOUNCEMENT ? 60 : 10; }
        @Override public String toString() { return label; }
    }

    public record Bulletin(Kind kind, String id, String group, String text) {
        public Bulletin {
            if (!id.matches(kind == Kind.ANNOUNCEMENT ? "[A-Z]" : "[0-9]")) {
                throw new IllegalArgumentException("Use one " + (kind == Kind.ANNOUNCEMENT ? "letter A–Z" : "digit 0–9"));
            }
            if (kind == Kind.GROUP ? !group.matches("[A-Z0-9]{1,5}") : !group.isEmpty()) {
                throw new IllegalArgumentException("Named bulletin groups use 1–5 letters or digits");
            }
            if (!bulletinText(text)) {
                throw new IllegalArgumentException("Use up to 67 printable ASCII characters without | or ~");
            }
        }

        public String addressee() { return "BLN" + id + group; }

        public byte[] encode(Content route) {
            requireNonBlank(text);
            return AprsBroadcast.encode(route, addressee(), text);
        }
    }

    public static Bulletin bulletin(Envelope envelope) {
        String to = envelope.addressee();
        if (!to.matches("BLN[0-9A-Z].*")) return null;
        if (!to.matches("BLN(?:[A-Z]|[0-9][A-Z0-9]{0,5})")) {
            throw PacketDecodeException.unsupported("Unsupported APRS bulletin address");
        }
        String group = to.substring(4);
        Kind kind = !group.isEmpty() ? Kind.GROUP : to.matches("BLN[A-Z]") ? Kind.ANNOUNCEMENT : Kind.GENERAL;
        PacketDecodeException.require(bulletinText(envelope.text()), "Invalid APRS bulletin text");
        return new Bulletin(kind, to.substring(3, 4), group, envelope.text());
    }

    public static String groupName(String value) {
        String name = value.strip().toUpperCase(Locale.ROOT);
        if (!name.matches("[A-Z0-9][A-Z0-9-]{0,8}") || name.startsWith("BLN")) {
            throw new IllegalArgumentException("Use 1–9 letters, digits or hyphens, starting with a letter or digit. BLN is reserved.");
        }
        return name;
    }

    public record GroupText(String text, String number) {}

    public static GroupText groupText(Envelope envelope) {
        String body = envelope.text();
        if (body.matches("(?:ack|rej)[A-Za-z0-9]{1,5}(?:}(?:[A-Za-z0-9]{2})?)?")) return null;
        int delimiter = body.lastIndexOf('{');
        String number = delimiter < 0 ? "" : body.substring(delimiter + 1);
        if (delimiter >= 0) {
            PacketDecodeException.require(number.matches("[A-Za-z0-9]{1,5}(?:}(?:[A-Za-z0-9]{2})?)?"),
                    "Invalid APRS group message number");
            body = body.substring(0, delimiter);
            number = number.split("}", -1)[0];
        }
        PacketDecodeException.require(AprsMessage.validText(body), "Invalid APRS group message text");
        return new GroupText(body, number);
    }

    public static byte[] encodeGroup(Content route, String group, String text) {
        requireNonBlank(text);
        if (!AprsMessage.validText(text)) {
            throw new IllegalArgumentException("Use 1–67 printable ASCII characters without |, ~ or {");
        }
        if (groupText(new Envelope(route.source(), group, text)) == null) {
            throw new IllegalArgumentException("Group text must differ from an APRS acknowledgment or rejection");
        }
        return encode(route, groupName(group), text);
    }

    private static boolean bulletinText(String text) {
        return text.length() <= 67 && AprsMessage.printable(text) && !text.contains("|") && !text.contains("~");
    }

    private static void requireNonBlank(String text) {
        if (text.isBlank()) throw new IllegalArgumentException("Enter message text");
    }

    private static byte[] encode(Content route, String addressee, String text) {
        return PositionBeacon.encodeUi(route, String.format(Locale.ROOT, ":%-9s:%s", addressee, text));
    }

    private AprsBroadcast() {}
}
