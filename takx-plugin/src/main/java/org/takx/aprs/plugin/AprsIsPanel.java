package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.io.IOException;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import org.takx.aprs.core.PositionBeacon.Coordinates;

final class AprsIsPanel extends JPanel {
    private final PluginSession session;
    private final JCheckBox enabled;
    private final JCheckBox automatic;
    private final JCheckBox transmit;
    private final JTextField host;
    private final JTextField port;
    private final JPasswordField passcode;
    private final JComboBox<String> radius = new JComboBox<>(new String[]{"25", "50", "100", "200", "500", "Custom"});
    private final JTextField custom;
    private final JTextField latitude;
    private final JTextField longitude;
    private final JPanel transmission = new JPanel(new GridLayout(0, 2));
    private final JLabel authorization = new JLabel();
    private final JLabel identity = new JLabel();
    private final JLabel status = new JLabel();
    private final JLabel filter = new JLabel();
    private final JLabel feedback = new JLabel(" ");
    private final JButton connect = new JButton("Connect");

    AprsIsPanel(PluginSession session) {
        super(new BorderLayout());
        this.session = session;
        var saved = session.internetSettings();
        enabled = new JCheckBox("Enable APRS-IS", saved.enabled());
        automatic = new JCheckBox("Connect Automatically", saved.automatic());
        transmit = new JCheckBox("Enable APRS-IS Transmit", saved.transmit());
        host = new JTextField(saved.host());
        port = new JTextField(Integer.toString(saved.port()));
        passcode = new JPasswordField(saved.passcode());
        custom = new JTextField(Double.toString(saved.radiusKm()));
        String preset = java.util.stream.Stream.of("25", "50", "100", "200", "500")
                .filter(value -> Double.parseDouble(value) == saved.radiusKm()).findFirst().orElse("Custom");
        radius.setSelectedItem(preset);
        custom.setEnabled(preset.equals("Custom"));
        radius.addActionListener(event -> custom.setEnabled("Custom".equals(radius.getSelectedItem())));
        latitude = new JTextField(saved.fallback() == null ? "" : Double.toString(saved.fallback().latitude()));
        longitude = new JTextField(saved.fallback() == null ? "" : Double.toString(saved.fallback().longitude()));
        var fields = new JPanel(new GridLayout(0, 2, 6, 6));
        fields.add(enabled);
        fields.add(automatic);
        row(fields, "Filtered server hostname", host);
        row(fields, "TCP port", port);
        row(fields, "Beacon callsign and SSID", identity);
        row(fields, "Radius preset (km)", radius);
        row(fields, "Custom radius (km)", custom);
        row(fields, "Fallback latitude (optional)", latitude);
        row(fields, "Fallback longitude (optional)", longitude);
        row(transmission, "APRS-IS passcode", passcode);
        row(transmission, "Transmit authorization", authorization);
        var bottom = new JPanel();
        bottom.setLayout(new BoxLayout(bottom, BoxLayout.Y_AXIS));
        bottom.add(transmit);
        bottom.add(transmission);
        var buttons = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEADING));
        var apply = new JButton("Apply");
        var disconnect = new JButton("Disconnect");
        buttons.add(apply);
        buttons.add(connect);
        buttons.add(disconnect);
        bottom.add(buttons);
        bottom.add(status);
        bottom.add(filter);
        bottom.add(feedback);
        add(fields, BorderLayout.NORTH);
        add(bottom, BorderLayout.CENTER);

        enabled.addActionListener(event -> permissions());
        transmit.addActionListener(event -> permissions());
        apply.addActionListener(event -> apply(false));
        connect.addActionListener(event -> apply(true));
        disconnect.addActionListener(event -> {
            session.disconnectInternet();
            feedback.setText("APRS-IS disconnected");
            refresh();
        });
        refresh();
    }

    private void permissions() {
        try {
            session.configureInternet(session.internetSettings().permissions(enabled.isSelected(), transmit.isSelected()));
            feedback.setText(" ");
        } catch (IOException error) {
            feedback.setText("Could not save APRS-IS permissions");
        }
        refresh();
    }

    private void apply(boolean start) {
        char[] secret = passcode.getPassword();
        try {
            String lat = latitude.getText().strip();
            String lon = longitude.getText().strip();
            Coordinates fallback = lat.isEmpty() && lon.isEmpty() ? null
                    : new Coordinates(Double.parseDouble(lat), Double.parseDouble(lon));
            String selected = String.valueOf(radius.getSelectedItem());
            double km = Double.parseDouble("Custom".equals(selected) ? custom.getText().strip() : selected);
            session.configureInternet(new AprsIsSettings(enabled.isSelected(), automatic.isSelected(), transmit.isSelected(),
                    host.getText(), Integer.parseInt(port.getText().strip()), new String(secret), km, fallback));
            if (start) session.connectInternet();
            feedback.setText("APRS-IS settings saved");
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            // Numeric parsing errors can repeat user input. Keep the passcode out of all messages.
            feedback.setText("Check the APRS-IS endpoint, radius, coordinates and passcode.");
        } finally {
            java.util.Arrays.fill(secret, '\0');
        }
        refresh();
    }

    void refresh() {
        var state = session.internetState();
        var beacon = session.beaconSettings();
        identity.setText(beacon.callsign().isEmpty() ? "Set in Beacon Configuration"
                : beacon.callsign() + (beacon.ssid() == 0 ? "" : "-" + beacon.ssid()));
        connect.setEnabled(enabled.isSelected());
        transmit.setVisible(enabled.isSelected());
        transmission.setVisible(enabled.isSelected() && transmit.isSelected());
        authorization.setText(state.authorized() ? "Authorized" : "Unavailable");
        status.setText(state.status() + " · Received: " + state.packets()
                + " · Last: " + LocalTimeDisplay.readable(state.lastReceived()));
        var range = session.internetFilter();
        if (range == null) {
            filter.setText("A valid position is required for the geographic subscription.");
        } else {
            var units = session.stationSettings().units();
            double display = units == StationSettings.Units.MILES ? range.kilometers() / 1.609344 : range.kilometers();
            filter.setText(String.format(java.util.Locale.ROOT, "Center %.5f, %.5f · radius %.1f %s",
                    range.center().latitude(), range.center().longitude(), display,
                    units == StationSettings.Units.MILES ? "mi" : "km"));
        }
    }

    private static void row(JPanel panel, String name, JComponent component) {
        var label = new JLabel(name);
        label.setLabelFor(component);
        panel.add(label);
        panel.add(component);
    }
}
