package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;

import org.takx.aprs.core.AprsDecoder.Symbol;
import org.takx.aprs.core.PositionBeacon.Coordinates;

final class BeaconPanel extends JPanel {
    private static final long serialVersionUID = 1L;

    private enum Table {
        PRIMARY('/', "Primary"), ALTERNATE('\\', "Alternate");
        private final char wire;
        private final String label;
        Table(char wire, String label) { this.wire = wire; this.label = label; }
        @Override public String toString() { return label; }
    }

    private final PluginSession session;
    private final AprsIcons icons;
    private final Supplier<Coordinates> position;
    private final JTextField callsign = new JTextField(8);
    private final JTextField ssid = new JTextField(4);
    private final JCheckBox automatic = new JCheckBox("Enable automatic beaconing");
    private final JTextField interval = new JTextField(6);
    private final JComboBox<Table> table = new JComboBox<>(Table.values());
    private final JComboBox<Character> symbol = new JComboBox<>();
    private final JComboBox<String> overlay = new JComboBox<>();
    private final JTextField comment = new JTextField(24);
    private final JTextField destination = new JTextField(8);
    private final JTextField path = new JTextField(18);
    private final JLabel preview = new JLabel();
    private final JLabel notice = new JLabel(" ");
    private final JLabel next = new JLabel();
    private final JLabel last = new JLabel();
    private final JLabel result = new JLabel();
    private final JLabel positionStatus = new JLabel();

    BeaconPanel(PluginSession session, AprsIcons icons, Supplier<Coordinates> position) {
        super(new BorderLayout());
        this.session = session;
        this.icons = icons;
        this.position = position;
        for (char code = '!'; code <= '~'; code++) {
            symbol.addItem(code);
        }
        overlay.addItem("None");
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".chars().forEach(value -> overlay.addItem(Character.toString(value)));
        var saved = session.beaconSettings();
        callsign.setText(saved.callsign());
        ssid.setText(Integer.toString(saved.ssid()));
        automatic.setSelected(saved.automatic());
        interval.setText(Integer.toString(saved.intervalSeconds()));
        table.setSelectedItem(saved.table() == '/' ? Table.PRIMARY : Table.ALTERNATE);
        symbol.setSelectedItem(saved.code());
        comment.setText(saved.comment());
        destination.setText(saved.destination());
        path.setText(saved.path());
        overlay.setSelectedItem(saved.overlay() == null ? "None" : saved.overlay().toString());
        symbol.setRenderer(new DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                    int index, boolean selected, boolean focus) {
                JLabel label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focus);
                if (value instanceof Character code) {
                    char base = baseTable();
                    label.setText(Character.toString(code));
                    label.setIcon(new ImageIcon(icons.image(new Symbol(base, code, null, base))));
                }
                return label;
            }
        });
        table.addActionListener(event -> refreshPreview());
        overlay.addActionListener(event -> refreshPreview());
        symbol.addActionListener(event -> refreshPreview());
        refreshPreview();

        var fields = new JPanel(new GridLayout(0, 2, 6, 5));
        fields.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        row(fields, "APRS callsign", callsign);
        row(fields, "SSID (0–15)", ssid);
        row(fields, "Beacon interval (seconds)", interval);
        fields.add(automatic);
        fields.add(new JLabel("Position source: TAK-X self position"));
        row(fields, "Symbol table", table);
        row(fields, "APRS symbol", symbol);
        row(fields, "Overlay", overlay);
        row(fields, "Preview", preview);
        row(fields, "Comment (43 ASCII characters)", comment);
        row(fields, "Destination", destination);
        row(fields, "Digipeater path", path);
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var save = new JButton("Apply settings");
        save.addActionListener(event -> apply());
        actions.add(save);
        var footer = new JPanel(new GridLayout(0, 1));
        footer.add(actions);
        footer.add(positionStatus);
        footer.add(next);
        footer.add(last);
        footer.add(result);
        footer.add(notice);
        var contents = new JPanel(new BorderLayout());
        contents.add(fields, BorderLayout.NORTH);
        contents.add(footer, BorderLayout.CENTER);
        add(new JScrollPane(contents));
    }

    private void apply() {
        try {
            var current = new BeaconSettings(callsign.getText(), Integer.parseInt(ssid.getText().strip()),
                    automatic.isSelected(), Integer.parseInt(interval.getText().strip()),
                    baseTable(), (Character) symbol.getSelectedItem(), selectedOverlay(), comment.getText(),
                    destination.getText(), path.getText());
            session.configureBeacon(current);
            Coordinates own = position.get();
            notice.setText("Beacon settings saved");
            refresh(own);
        } catch (IOException | IllegalArgumentException failure) {
            notice.setText("Beacon: " + failure.getMessage());
        }
    }

    void refresh(Coordinates own) {
        var state = session.beaconState();
        positionStatus.setText(own == null ? "TAK-X position unavailable" : "TAK-X position available");
        next.setText("Next automatic beacon: " + LocalTimeDisplay.readable(state.next()));
        last.setText("Last beacon submitted: " + LocalTimeDisplay.readable(state.lastSubmitted()));
        result.setText(state.message() + (state.lastAttempt() == null ? "" : " · " + LocalTimeDisplay.readable(state.lastAttempt())));
    }

    private char baseTable() { return ((Table) table.getSelectedItem()).wire; }

    private Character selectedOverlay() {
        String value = (String) overlay.getSelectedItem();
        return baseTable() == '/' || value.length() != 1 ? null : value.charAt(0);
    }

    private void refreshPreview() {
        char base = baseTable();
        Character glyph = selectedOverlay();
        overlay.setEnabled(base == '\\');
        preview.setIcon(new ImageIcon(icons.image(new Symbol(base, (Character) symbol.getSelectedItem(),
                glyph, glyph == null ? base : glyph))));
        symbol.repaint();
    }

    private static void row(JPanel fields, String label, javax.swing.JComponent field) {
        var caption = new JLabel(label);
        caption.setLabelFor(field);
        fields.add(caption);
        fields.add(field);
    }
}
