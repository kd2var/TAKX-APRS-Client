package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;

import org.takx.aprs.core.AprsBroadcast.Bulletin;
import org.takx.aprs.core.AprsBroadcast.Kind;

final class BulletinsPanel extends JPanel {
    private final PluginSession session;
    private final JTabbedPane pages = new JTabbedPane();
    private final JCheckBox subscribed = new JCheckBox("Subscribed named groups only");
    private final ReceivedModel received = new ReceivedModel();
    private final JTable incoming = new JTable(received);
    private final OutgoingModel outgoing = new OutgoingModel();
    private final JTable definitions = new JTable(outgoing);
    private final JLabel receivedStatus = new JLabel(" ");
    private final JLabel outgoingStatus = new JLabel(" ");
    private BroadcastStore.Snapshot displayed;
    private Set<String> active = Set.of();

    BulletinsPanel(PluginSession session) {
        super(new BorderLayout());
        this.session = session;
        var board = new JPanel(new BorderLayout());
        configureTable(incoming);
        setWidths(incoming, 85, 35, 125, 55, 270, 165, 165, 140);
        board.add(new JScrollPane(incoming));
        var readControls = BroadcastUi.row();
        readControls.add(subscribed);
        subscribed.addActionListener(event -> refreshReceived());
        BroadcastUi.button(readControls, "Bulletin Settings", this::settings);
        BroadcastUi.button(readControls, "Mark All Read", () -> session.readBulletins(
                session.broadcasts().received().stream().filter(BroadcastStore.Received::unread).toList()));
        BroadcastUi.button(readControls, "Delete Selected", () -> {
            var keys = Arrays.stream(incoming.getSelectedRows()).map(incoming::convertRowIndexToModel)
                    .mapToObj(row -> received.rows.get(row).key()).collect(Collectors.toUnmodifiableSet());
            if (!keys.isEmpty()) BroadcastUi.report(session, session.deleteBulletins(keys), receivedStatus, this::refresh);
        });
        BroadcastUi.button(readControls, "Clear Received", () -> {
            if (JOptionPane.showConfirmDialog(this, "Delete all received bulletins from this client?",
                    "Clear Received Bulletins", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                BroadcastUi.report(session, session.deleteBulletins(null), receivedStatus, this::refresh);
            }
        });
        board.add(readControls, BorderLayout.NORTH);
        board.add(receivedStatus, BorderLayout.SOUTH);
        pages.addTab("Received", board);

        var transmit = new JPanel(new BorderLayout());
        configureTable(definitions);
        setWidths(definitions, 90, 220, 60, 110, 165, 240);
        definitions.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        transmit.add(new JScrollPane(definitions));
        var controls = BroadcastUi.row();
        BroadcastUi.button(controls, "New Bulletin", () -> edit(null));
        BroadcastUi.button(controls, "Edit", () -> {
            String key = selectedOutgoing();
            if (key != null) edit(key);
        });
        BroadcastUi.button(controls, "Send Now", () -> manage(PluginSession.BulletinAction.SEND));
        var schedule = BroadcastUi.row();
        BroadcastUi.button(schedule, "Start Periodic", () -> manage(PluginSession.BulletinAction.START));
        BroadcastUi.button(schedule, "Stop Periodic", () -> manage(PluginSession.BulletinAction.STOP));
        BroadcastUi.button(schedule, "Remove", () -> manage(PluginSession.BulletinAction.REMOVE));
        var header = new JPanel(new GridLayout(0, 1));
        header.add(controls);
        header.add(schedule);
        transmit.add(header, BorderLayout.NORTH);
        transmit.add(outgoingStatus, BorderLayout.SOUTH);
        pages.addTab("Outgoing RF", transmit);
        add(pages);
        refresh();
    }

    private static void configureTable(JTable table) {
        table.setAutoCreateRowSorter(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setPreferredScrollableViewportSize(new java.awt.Dimension(430, 235));
        table.setDefaultRenderer(Instant.class, new javax.swing.table.DefaultTableCellRenderer() {
            @Override protected void setValue(Object value) {
                setText(LocalTimeDisplay.format((Instant) value));
            }
        });
        table.setDefaultRenderer(String.class, new javax.swing.table.DefaultTableCellRenderer() {
            @Override protected void setValue(Object value) {
                super.setValue(value);
                setToolTipText(value == null ? null : value.toString());
            }
        });
    }

    private static void setWidths(JTable table, int... widths) {
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
    }

    boolean openReceived(AprsNotifications.Alert alert) {
        refreshReceived();
        int modelIndex = -1;
        for (int i = 0; i < received.rows.size(); i++) {
            var row = received.rows.get(i);
            if (row.key().sender().equals(alert.sender()) && row.key().addressee().equals(alert.address())
                    && row.bulletin().text().equals(alert.text()) && !row.first().isAfter(alert.time())) {
                modelIndex = i;
                break;
            }
        }
        if (modelIndex < 0) return false;
        pages.setSelectedIndex(0);
        int viewIndex = incoming.convertRowIndexToView(modelIndex);
        incoming.setRowSelectionInterval(viewIndex, viewIndex);
        incoming.scrollRectToVisible(incoming.getCellRect(viewIndex, 0, true));
        return true;
    }

    void refresh() {
        var state = session.broadcasts();
        var scheduled = session.activeBulletins();
        if (displayed == null || !displayed.received().equals(state.received())
                || !displayed.bulletinGroups().equals(state.bulletinGroups())) refreshReceived();
        if (displayed == null || !displayed.outgoing().equals(state.outgoing()) || !active.equals(scheduled)) {
            String selected = selectedOutgoing();
            active = scheduled;
            outgoing.keys = List.copyOf(state.outgoing().keySet());
            outgoing.entries = state.outgoing();
            outgoing.fireTableDataChanged();
            int index = selected == null ? -1 : outgoing.keys.indexOf(selected);
            if (index >= 0) {
                int view = definitions.convertRowIndexToView(index);
                definitions.setRowSelectionInterval(view, view);
            }
        }
        displayed = state;
        if (AprsNotifications.viewed(incoming)) {
            var visible = incoming.getVisibleRect();
            int first = incoming.rowAtPoint(visible.getLocation());
            var viewed = new java.util.ArrayList<BroadcastStore.Received>();
            for (int row = first; row >= 0 && row < incoming.getRowCount()
                    && incoming.getCellRect(row, 0, true).y < visible.y + visible.height; row++) {
                var bulletin = received.rows.get(incoming.convertRowIndexToModel(row));
                if (bulletin.unread()) viewed.add(bulletin);
            }
            session.readBulletins(viewed);
        }
        if (!session.broadcastWarning().isEmpty()) receivedStatus.setText(session.broadcastWarning());
    }

    private void refreshReceived() {
        var selected = Arrays.stream(incoming.getSelectedRows()).map(incoming::convertRowIndexToModel)
                .mapToObj(row -> received.rows.get(row).key()).collect(Collectors.toSet());
        var state = session.broadcasts();
        received.rows = state.received().stream().filter(row -> !subscribed.isSelected()
                || row.bulletin().kind() != Kind.GROUP || state.bulletinGroups().contains(row.bulletin().group())).toList();
        received.fireTableDataChanged();
        incoming.clearSelection();
        for (int index = 0; index < received.rows.size(); index++) {
            if (selected.contains(received.rows.get(index).key())) {
                int view = incoming.convertRowIndexToView(index);
                incoming.addRowSelectionInterval(view, view);
            }
        }
    }

    private void settings() {
        var state = session.broadcasts();
        var days = new JTextField(Integer.toString(state.retention()));
        var groups = new JTextField(String.join(", ", new java.util.TreeSet<>(state.bulletinGroups())));
        var fields = new JPanel(new GridLayout(0, 2, 6, 4));
        fields.add(new JLabel("Retention (1–365 days)"));
        fields.add(days);
        fields.add(new JLabel("Subscribed names (comma-separated)"));
        fields.add(groups);
        if (JOptionPane.showConfirmDialog(this, fields, "Bulletin Settings",
                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            try {
                BroadcastUi.report(session, session.bulletinSettings(Integer.parseInt(days.getText().strip()), groups.getText()),
                        receivedStatus, this::refresh);
            } catch (NumberFormatException failure) {
                receivedStatus.setText("Enter a whole number of days");
            }
        }
    }

    private String selectedOutgoing() {
        int row = definitions.getSelectedRow();
        return row < 0 ? null : outgoing.keys.get(definitions.convertRowIndexToModel(row));
    }

    private void manage(PluginSession.BulletinAction action) {
        String key = selectedOutgoing();
        if (key == null) return;
        if (action == PluginSession.BulletinAction.START
                && JOptionPane.showConfirmDialog(this, "Enable periodic RF transmission for this session?",
                "Start Periodic Bulletin", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        BroadcastUi.report(session, session.manageBulletin(key, action), outgoingStatus, this::refresh);
    }

    private void edit(String key) {
        var original = key == null ? null : session.broadcasts().outgoing().get(key);
        var kind = new JComboBox<>(Kind.values());
        var id = new JTextField(original == null ? "0" : original.bulletin().id());
        var group = new JTextField(original == null ? "" : original.bulletin().group());
        var body = new JTextField(original == null ? "" : original.bulletin().text(), 30);
        var minutes = new JTextField(Integer.toString(original == null ? Kind.GENERAL.defaultMinutes() : original.minutes()));
        if (original != null) kind.setSelectedItem(original.bulletin().kind());
        group.setEnabled(kind.getSelectedItem() == Kind.GROUP);
        var length = new JLabel(body.getText().length() + " / 67");
        var error = new JLabel(" ");
        kind.addActionListener(event -> {
            var selected = (Kind) kind.getSelectedItem();
            minutes.setText(Integer.toString(selected.defaultMinutes()));
            id.setText(selected == Kind.ANNOUNCEMENT ? "A" : "0");
            group.setEnabled(selected == Kind.GROUP);
        });
        body.getDocument().addDocumentListener(new DocumentListener() {
            private void update() { length.setText(body.getText().length() + " / 67"); }
            @Override public void insertUpdate(DocumentEvent event) { update(); }
            @Override public void removeUpdate(DocumentEvent event) { update(); }
            @Override public void changedUpdate(DocumentEvent event) { update(); }
        });
        var form = new JPanel(new GridLayout(0, 2, 6, 4));
        form.add(new JLabel("Bulletin type")); form.add(kind);
        form.add(new JLabel("Identifier")); form.add(id);
        form.add(new JLabel("Bulletin group")); form.add(group);
        form.add(new JLabel("Text")); form.add(body);
        form.add(new JLabel("Text length")); form.add(length);
        form.add(new JLabel("Repeat interval (minutes)")); form.add(minutes);
        form.add(error);
        Object[] actions = {"Save", "Send Now", "Cancel"};
        while (true) {
            int choice = JOptionPane.showOptionDialog(this, form, key == null ? "New Bulletin" : "Edit Bulletin",
                    JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, actions, actions[0]);
            if (choice < 0 || choice == 2) return;
            try {
                var selected = (Kind) kind.getSelectedItem();
                var bulletin = new Bulletin(selected, upper(id), selected == Kind.GROUP ? upper(group) : "", body.getText());
                int interval = Integer.parseInt(minutes.getText().strip());
                new BroadcastStore.Outgoing(bulletin, interval, null, "");
                BroadcastUi.report(session, session.saveBulletin(key, bulletin, interval, choice == 1), outgoingStatus, this::refresh);
                return;
            } catch (NumberFormatException invalid) {
                error.setText("Enter a whole number of minutes");
            } catch (IllegalArgumentException invalid) {
                error.setText(invalid.getMessage());
            }
        }
    }

    private static String upper(JTextField field) {
        return field.getText().strip().toUpperCase(java.util.Locale.ROOT);
    }

    private static final class ReceivedModel extends AbstractTableModel {
        private static final List<String> HEADERS = List.of("Sender", "ID", "Type", "Group", "Text", "First", "Latest", "Transport");
        private List<BroadcastStore.Received> rows = List.of();
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return HEADERS.size(); }
        @Override public String getColumnName(int column) { return HEADERS.get(column); }
        @Override public Class<?> getColumnClass(int column) { return column == 5 || column == 6 ? Instant.class : String.class; }

        @Override public Object getValueAt(int index, int column) {
            var row = rows.get(index);
            return switch (column) {
                case 0 -> row.key().sender();
                case 1 -> row.bulletin().id();
                case 2 -> row.bulletin().kind().toString();
                case 3 -> row.bulletin().group();
                case 4 -> row.bulletin().text();
                case 5 -> row.first();
                case 6 -> row.recent();
                default -> String.join(", ", new java.util.TreeSet<>(row.transports()));
            };
        }
    }

    private final class OutgoingModel extends AbstractTableModel {
        private final List<String> headers = List.of("Address", "Text", "Minutes", "Periodic", "Last RF submission", "Status");
        private List<String> keys = List.of();
        private java.util.Map<String, BroadcastStore.Outgoing> entries = java.util.Map.of();
        @Override public int getRowCount() { return keys.size(); }
        @Override public int getColumnCount() { return headers.size(); }
        @Override public String getColumnName(int column) { return headers.get(column); }
        @Override public Class<?> getColumnClass(int column) {
            return column == 2 ? Integer.class : column == 4 ? Instant.class : String.class;
        }

        @Override public Object getValueAt(int index, int column) {
            String key = keys.get(index);
            var row = entries.get(key);
            return switch (column) {
                case 0 -> row.bulletin().addressee();
                case 1 -> row.bulletin().text();
                case 2 -> row.minutes();
                case 3 -> active.contains(key) ? "On (this session)" : "Off";
                case 4 -> row.last();
                default -> row.status();
            };
        }
    }
}
