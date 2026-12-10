package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.util.List;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.ImageIcon;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;

final class EntityPanel extends JPanel {
    private static final long serialVersionUID = 1L;
    private final DefaultListModel<EntityStore.Entity> model = new DefaultListModel<>();
    private final JList<EntityStore.Entity> list = new JList<>(model);
    private final JTextArea detail = new JTextArea(12, 35);
    private List<EntityStore.Entity> displayed = List.of();

    private final PluginSession session;
    private java.util.function.Predicate<EntityStore.Entity> center = entity -> false;

    void setCenterAction(java.util.function.Predicate<EntityStore.Entity> center) { this.center = center; }

    EntityPanel(AprsIcons icons, PluginSession session) {
        super(new BorderLayout());
        this.session = session;
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(JList<?> list, Object value, int index,
                    boolean selected, boolean focus) {
                var label = (JLabel) super.getListCellRendererComponent(list, value, index, selected, focus);
                var entity = (EntityStore.Entity) value;
                label.putClientProperty("html.disable", Boolean.TRUE);
                label.setText(entity.key().name() + " · " + entity.source() + (entity.alive() ? "" : " · killed") + (session.staleEntity(entity) ? " · stale" : "")
                        + " · " + LocalTimeDisplay.format(entity.packet().receivedAt()));
                label.setIcon(new ImageIcon(icons.image(entity.report().position().symbol())));
                return label;
            }
        });
        detail.setEditable(false);
        detail.setLineWrap(true);
        detail.setWrapStyleWord(true);
        list.addListSelectionListener(event -> showDetail(list.getSelectedValue()));
        var centerButton = new javax.swing.JButton("Center Map");
        centerButton.setEnabled(false);
        var centerStatus = new JLabel();
        list.addListSelectionListener(event -> {
            centerButton.setEnabled(list.getSelectedValue() != null);
            centerStatus.setText("");
        });
        centerButton.addActionListener(event -> {
            var selected = list.getSelectedValue();
            if (selected != null && !center.test(selected)) {
                centerStatus.setText("Map view unavailable");
            }
        });
        var actions = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEADING));
        actions.add(centerButton);
        actions.add(centerStatus);
        add(actions, BorderLayout.SOUTH);
        var listScroll = new JScrollPane(list);
        listScroll.setColumnHeaderView(new JLabel(" Object or item · Source · Status · Last heard"));
        add(new ObjectDivider(session.uiFile("received-object-divider"), listScroll, new JScrollPane(detail)));
    }

    void refresh(List<EntityStore.Entity> entities) {
        if (displayed.equals(entities)) {
            list.repaint();
            showDetail(list.getSelectedValue());
            return;
        }
        var selection = list.getSelectedValue();
        displayed = entities;
        model.clear();
        model.addAll(entities);
        if (selection != null) {
            open(selection.key());
        }
    }

    void open(EntityStore.Key key) {
        for (int i = 0; i < model.size(); i++) {
            if (model.get(i).key().equals(key)) {
                list.setSelectedIndex(i);
                list.ensureIndexIsVisible(i);
                return;
            }
        }
        list.clearSelection();
    }

    private void showDetail(EntityStore.Entity entity) {
        if (entity == null) {
            detail.setText("");
            return;
        }
        var report = entity.report();
        var symbol = report.position().symbol();
        long age = Math.max(0, java.time.Duration.between(entity.packet().receivedAt(), session.now()).toMinutes());
        String text = "APRS " + entity.key().kind().name().toLowerCase(java.util.Locale.ROOT)
                + "\nName: " + entity.key().name() + "\nSource: " + entity.source()
                + "\nStatus: " + (entity.alive() ? "Live" : "Killed")
                + "\nSymbol: " + symbol.wireTable() + symbol.code()
                + (symbol.overlay() == null ? "" : "\nOverlay: " + symbol.overlay())
                + "\nPosition: " + report.position().latitude() + ", " + report.position().longitude()
                + "\nLast heard: " + LocalTimeDisplay.format(entity.packet().receivedAt())
                + "\nAge: " + age + " min" + (session.staleEntity(entity) ? " · stale" : "")
                + (report.timestamp() == null ? "" : "\nObject timestamp: " + report.timestamp())
                + "\nComment: " + PacketMonitor.displayText(report.comment());
        if (!text.equals(detail.getText())) {
            detail.setText(text);
            detail.setCaretPosition(0);
        }
    }
}
