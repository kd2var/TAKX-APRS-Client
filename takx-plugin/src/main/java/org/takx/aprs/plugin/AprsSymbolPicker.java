package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import javax.swing.ButtonGroup;
import javax.swing.ImageIcon;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;

import org.takx.aprs.core.AprsDecoder.Symbol;

final class AprsSymbolPicker extends JPanel {
    private static final long serialVersionUID = 1L;
    private final AprsIcons icons;
    private final JComboBox<String> overlay = new JComboBox<>();
    private final JLabel preview = new JLabel("Choose an APRS symbol");
    private final ButtonGroup selection = new ButtonGroup();
    private Symbol base;

    AprsSymbolPicker(AprsIcons icons, Symbol initial) {
        super(new BorderLayout());
        this.icons = icons;
        var tables = new JTabbedPane();
        overlay.addItem("None");
        "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".chars().forEach(value -> overlay.addItem(Character.toString(value)));
        tables.addTab("Primary /", table(0, initial));
        tables.addTab("Alternate \\", table(1, initial));
        if (initial != null && initial.table() == '\\') {
            tables.setSelectedIndex(1);
            if (initial.overlay() != null) {
                overlay.setSelectedItem(initial.overlay().toString());
            }
        }
        add(tables);
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var caption = new JLabel("Overlay");
        caption.setLabelFor(overlay);
        controls.add(caption);
        controls.add(overlay);
        controls.add(preview);
        add(controls, BorderLayout.SOUTH);
        overlay.addActionListener(event -> refresh());
        refresh();
    }

    // Picker artwork is fixed, including the two reserved cells in each table.
    private static final ImageIcon[][] TILES = new ImageIcon[2][96];

    static synchronized ImageIcon tileIcon(int table, int index) {
        if (TILES[table][index] == null) {
            TILES[table][index] = new ImageIcon(new ImageIcon(AprsIcons.original(table, index)).getImage()
                    .getScaledInstance(36, 36, java.awt.Image.SCALE_SMOOTH));
        }
        return TILES[table][index];
    }

    private JScrollPane table(int table, Symbol initial) {
        char tableId = table == 0 ? '/' : '\\';
        var grid = new JPanel(new GridLayout(0, 6, 3, 3));
        for (int index = 0; index < 96; index++) {
            char code = (char) ('!' + index);
            boolean valid = code <= '~';
            var tile = new JToggleButton(valid ? Character.toString(code) : "Reserved",
                    tileIcon(table, index));
            tile.setMargin(new java.awt.Insets(3, 3, 3, 3));
            tile.setHorizontalTextPosition(SwingConstants.CENTER);
            tile.setVerticalTextPosition(SwingConstants.BOTTOM);
            tile.setEnabled(valid);
            tile.setToolTipText(valid ? "APRS " + tableId + code : "Unused artwork slot");
            selection.add(tile);
            if (valid) {
                var symbol = new Symbol(tableId, code, null, tableId);
                tile.addActionListener(event -> {
                    base = symbol;
                    refresh();
                });
                if (initial != null && initial.table() == tableId && initial.code() == code) {
                    base = symbol;
                    tile.setSelected(true);
                }
            }
            grid.add(tile);
        }
        var scroll = new JScrollPane(grid);
        scroll.setPreferredSize(new Dimension(420, 245));
        return scroll;
    }

    Symbol symbol() {
        if (base == null) {
            throw new IllegalArgumentException("Select an APRS symbol from the Primary or Alternate table");
        }
        String glyph = (String) overlay.getSelectedItem();
        if (base.table() != '\\' || glyph == null || glyph.length() != 1) {
            return base;
        }
        return new Symbol(base.table(), base.code(), glyph.charAt(0), glyph.charAt(0));
    }

    private void refresh() {
        overlay.setEnabled(base != null && base.table() == '\\');
        if (base != null) {
            var selected = symbol();
            preview.setIcon(icons.icon(selected));
            preview.setText("Selected APRS symbol " + selected.wireTable() + selected.code());
        }
    }
}
