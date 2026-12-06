package org.takx.aprs.plugin;

import java.awt.Component;
import java.awt.EventQueue;
import java.awt.GridLayout;
import java.util.Locale;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;

import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.plugin.PluginSession.ObjectAction;

final class ObjectEditor {
    private ObjectEditor() {}

    static void publish(Component parent, PluginSession session, Coordinates point, Symbol markerSymbol, String markerName, String markerComment) {
        if (markerSymbol == null) {
            String[] actions = {"Select APRS Symbol", "Cancel"};
            int choice = JOptionPane.showOptionDialog(parent,
                    "This marker does not have a valid APRS symbol. TAK icons cannot be transmitted over APRS. "
                            + "Please assign an APRS symbol before publishing this object.",
                    "APRS Symbol Required", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, actions, actions[1]);
            if (choice != 0) {
                return;
            }
        }
        edit(parent, session, point, null, markerSymbol, fit(markerName, 9), fit(markerComment, 43), null);
    }

    static void transmitNow(Component parent, PluginSession session) {
        var publication = select(parent, session.publishedObjects().stream()
                .filter(PublishedObjects.Publication::active).toList());
        if (publication != null) {
            try {
                confirm(parent, session, publication.packet(), ObjectAction.TRANSMIT);
            } catch (IllegalStateException failure) {
                JOptionPane.showMessageDialog(parent, failure.getMessage());
            }
        }
    }

    private static PublishedObjects.Publication select(Component parent, java.util.List<PublishedObjects.Publication> objects) {
        if (objects.isEmpty()) {
            JOptionPane.showMessageDialog(parent, "No matching locally published objects for the configured APRS identity.");
            return null;
        }
        return (PublishedObjects.Publication) JOptionPane.showInputDialog(parent, "Select a local APRS object",
                "Published APRS Objects", JOptionPane.QUESTION_MESSAGE, null, objects.toArray(), objects.get(0));
    }

    static String details(PluginSession session, PublishedObjects.Publication publication) {
        Integer override = publication.intervalMinutes();
        return review(publication.packet()) + "\nStatus: " + publication.state()
                + "\nCreated: " + LocalTimeDisplay.format(publication.createdAt())
                + "\nLast submission: " + LocalTimeDisplay.readable(publication.submittedAt())
                + "\nAutomatic retransmission: " + (publication.automatic() ? "Enabled" : "Disabled")
                + "\nInterval: " + (override == null ? session.objectSettings().intervalMinutes() + " min (global)"
                        : override + " min")
                + "\nNext scheduled: " + LocalTimeDisplay.format(session.nextObjectTransmission(publication));
    }

    static void manage(Component parent, PluginSession session, PublishedObjects.Publication publication,
                       java.util.function.Supplier<Coordinates> selectedPoint) {
        if (publication == null) {
            return;
        }
        try {
            var existing = publication.packet();
            String details = details(session, publication);
            if (!publication.active()) {
                String[] actions = {"Submit Kill Again", "Delete Locally", "Close"};
                int choice = JOptionPane.showOptionDialog(parent, details, "Killed APRS Object",
                        JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, actions, actions[2]);
                if (choice == 0) {
                    confirm(parent, session, existing, ObjectAction.KILL);
                } else if (choice == 1) {
                    delete(parent, session, publication);
                }
                return;
            }
            String toggle = publication.automatic() ? "Disable Retransmission" : "Enable Retransmission";
            String[] actions = {"Transmit Now", toggle, "Interval…", "Update Object", "Kill Object", "Delete Locally", "Close"};
            int choice = JOptionPane.showOptionDialog(parent, details, "My Published Objects",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, actions, actions[6]);
            switch (choice) {
                case 0 -> confirm(parent, session, existing, ObjectAction.TRANSMIT);
                case 1 -> session.setObjectAutomatic(publication, !publication.automatic());
                case 2 -> {
                    String minutes = JOptionPane.showInputDialog(parent, "Interval in minutes (blank uses global)",
                            publication.intervalMinutes() == null ? "" : publication.intervalMinutes().toString());
                    if (minutes != null) {
                        session.setObjectInterval(publication, minutes.isBlank() ? null : Integer.valueOf(minutes.strip()));
                    }
                }
                case 3 -> edit(parent, session, existing.position(), existing, existing.route().symbol(),
                        existing.name(), existing.route().comment(), selectedPoint);
                case 4 -> confirm(parent, session, existing, ObjectAction.KILL);
                case 5 -> delete(parent, session, publication);
                default -> { }
            }
        } catch (IllegalArgumentException | IllegalStateException | java.io.IOException failure) {
            JOptionPane.showMessageDialog(parent, failure.getMessage());
        }
    }

    private static void delete(Component parent, PluginSession session, PublishedObjects.Publication publication)
            throws java.io.IOException {
        if (JOptionPane.showConfirmDialog(parent,
                "Remove " + publication.packet().name() + " from local history and stop scheduling it?\n"
                        + "This sends no APRS packet. Use Kill Object to request removal over RF.",
                "Delete Locally", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
            session.deletePublication(publication);
        }
    }

    private static void edit(Component parent, PluginSession session, Coordinates point, ObjectPacket existing,
                     Symbol initialSymbol, String initialName, String initialComment,
                     java.util.function.Supplier<Coordinates> selectedPoint) {
        var name = new JTextField(initialName, 12);
        name.setEditable(existing == null);
        var latitude = new JTextField(Double.toString(point.latitude()), 12);
        var longitude = new JTextField(Double.toString(point.longitude()), 12);
        var picker = new AprsSymbolPicker(new AprsIcons(), initialSymbol);
        var comment = new JTextField(initialComment, 22);
        var panel = new JPanel(new GridLayout(0, 2, 8, 4));
        row(panel, "APRS object name", name);
        row(panel, "Latitude", latitude);
        row(panel, "Longitude", longitude);
        row(panel, "Comment", comment);
        if (selectedPoint != null) {
            var useSelected = new javax.swing.JButton("Use Selected TAK Point");
            useSelected.addActionListener(event -> {
                try {
                    var selected = selectedPoint.get();
                    latitude.setText(Double.toString(selected.latitude()));
                    longitude.setText(Double.toString(selected.longitude()));
                } catch (IllegalArgumentException failure) {
                    JOptionPane.showMessageDialog(parent, failure.getMessage());
                }
            });
            panel.add(useSelected);
        }
        var editor = new JPanel(new java.awt.BorderLayout(0, 6));
        editor.add(panel, java.awt.BorderLayout.NORTH);
        editor.add(picker);
        String title = existing == null ? "Publish as APRS Object" : "Update APRS Object";
        while (JOptionPane.showConfirmDialog(parent, editor, title,
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                var symbol = picker.symbol();
                var coordinates = new Coordinates(Double.parseDouble(latitude.getText().strip()),
                        Double.parseDouble(longitude.getText().strip()));
                var packet = session.objectPacket(name.getText(), coordinates, symbol, comment.getText());
                confirm(parent, session, packet, existing == null ? ObjectAction.CREATE : ObjectAction.UPDATE);
                return;
            } catch (IllegalArgumentException | IllegalStateException failure) {
                JOptionPane.showMessageDialog(parent, failure.getMessage());
            }
        }
    }

    static String fit(String value, int limit) {
        if (value == null) {
            return "";
        }
        String ascii = value.replaceAll("[^ -~]", " ").strip();
        return ascii.substring(0, Math.min(ascii.length(), limit)).stripTrailing();
    }

    private static void row(JPanel panel, String label, Component field) {
        var caption = new JLabel(label);
        caption.setLabelFor(field);
        panel.add(caption);
        panel.add(field);
    }

    private static String review(ObjectPacket packet) {
        var route = packet.route();
        var symbol = route.symbol();
        return "Name: " + packet.name() + "\nSource: " + route.source()
                + "\nSymbol table: " + (symbol.table() == '/' ? "Primary (/)" : "Alternate (\\)")
                + "\nSymbol character: " + symbol.code()
                + "\nOverlay: " + java.util.Objects.toString(symbol.overlay(), "None")
                + "\nPosition: " + packet.position().latitude() + ", " + packet.position().longitude()
                + "\nComment: " + route.comment();
    }

    private static void confirm(Component parent, PluginSession session, ObjectPacket packet, ObjectAction action) {
        var current = session.objectPacket(packet.name(), packet.position(), packet.route().symbol(), packet.route().comment());
        if (!packet.route().source().equals(current.route().source())) {
            throw new IllegalStateException("The configured APRS identity changed");
        }
        packet = current;
        String verb = action.name().toLowerCase(Locale.ROOT);
        if (JOptionPane.showConfirmDialog(parent, "Submit APRS " + verb + " using the configured publication transports?\n\n" + review(packet)
                + "\nDestination: " + packet.route().destination() + "\nPath: " + packet.route().path(),
                "Confirm APRS Publication", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
            session.submitObject(packet, action).thenAccept(status -> EventQueue.invokeLater(() -> {
                if (parent.isShowing()) {
                    JOptionPane.showMessageDialog(parent, status);
                }
            }));
        }
    }
}
