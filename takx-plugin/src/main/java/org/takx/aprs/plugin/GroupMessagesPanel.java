package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.List;
import java.util.TreeSet;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;

final class GroupMessagesPanel extends JPanel {
    private final PluginSession session;
    private final JComboBox<String> groups = new JComboBox<>();
    private final JTextArea history = new JTextArea(16, 36);
    private final JTextField draft = new JTextField();
    private final JLabel unreadSummary = new JLabel();
    private final JLabel status = new JLabel(" ");
    private final JButton send;
    private BroadcastStore.Snapshot displayed;
    private final JScrollPane historyScroll = new JScrollPane(history);
    private String displayedGroup;
    private List<String> displayedNames = List.of();
    private boolean sending;

    GroupMessagesPanel(PluginSession session, Runnable showDirect) {
        super(new BorderLayout());
        this.session = session;
        var controls = BroadcastUi.row();
        BroadcastUi.button(controls, "Personal & Services", showDirect);
        controls.add(new JLabel("Group"));
        controls.add(groups);
        BroadcastUi.button(controls, "Add Group", () -> edit(null));
        BroadcastUi.button(controls, "Edit Group", () -> {
            String group = selected();
            if (configured(group)) edit(group);
        });
        BroadcastUi.button(controls, "Remove Group", () -> {
            String group = selected();
            if (configured(group) && JOptionPane.showConfirmDialog(this, "Remove " + group + " from configured groups?",
                    "Remove Group", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {
                BroadcastUi.report(session, session.groupSettings(group, null, false), status, this::refresh);
            }
        });
        add(controls, BorderLayout.NORTH);
        history.setEditable(false);
        history.setLineWrap(true);
        history.setWrapStyleWord(true);
        add(historyScroll);
        groups.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                    int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof String name && displayed != null) {
                    setText(AprsNotifications.label(name, displayed.history().stream()
                            .filter(row -> row.unread() && row.group().equals(name)).count()));
                }
                return this;
            }
        });
        var footer = new JPanel(new GridLayout(0, 1));
        var label = new JLabel("Group message text");
        label.setLabelFor(draft);
        footer.add(label);
        footer.add(draft);
        var actions = BroadcastUi.row();
        send = BroadcastUi.button(actions, "Send Group Message via RF", this::send);
        footer.add(actions);
        footer.add(unreadSummary);
        footer.add(status);
        add(footer, BorderLayout.SOUTH);
        groups.addActionListener(event -> render());
        refresh();
    }

    boolean openReceived(AprsNotifications.Alert alert) {
        var state = session.broadcasts();
        var entry = state.history().stream().filter(row -> !row.outgoing() && row.group().equals(alert.address())
                && row.sender().equals(alert.sender()) && row.time().equals(alert.time()) && row.text().equals(alert.text())
                && row.number().equals(alert.number()))
                .findFirst().orElse(null);
        if (entry == null) return false;
        updateGroups(state);
        groups.setSelectedItem(entry.group());
        render(entry);
        return true;
    }

    void refresh() {
        var state = session.broadcasts();
        if (displayed == null || !displayed.groups().equals(state.groups()) || !displayed.history().equals(state.history())) {
            updateGroups(state);
        }
        if (AprsNotifications.viewed(history)) {
            session.readGroups(state.history().stream().filter(row -> row.unread() && row.group().equals(selected())).toList());
        }
    }

    private void updateGroups(BroadcastStore.Snapshot state) {
        displayed = state;
        var names = new TreeSet<>(state.groups().keySet());
        state.history().forEach(entry -> names.add(entry.group()));
        var selected = selected();
        if (!displayedNames.equals(List.copyOf(names))) {
            displayedNames = List.copyOf(names);
            groups.setModel(new javax.swing.DefaultComboBoxModel<>(names.toArray(String[]::new)));
            if (selected != null && names.contains(selected)) groups.setSelectedItem(selected);
        }
        render();
        groups.repaint();
    }

    private String selected() { return (String) groups.getSelectedItem(); }
    private boolean configured(String group) { return group != null && displayed.groups().containsKey(group); }

    private void render() { render(null); }

    private void render(BroadcastStore.GroupMessage target) {
        String group = selected();
        send.setEnabled(configured(group) && !sending);
        unreadSummary.setText("Unread group messages · " + displayed.history().stream()
                .filter(BroadcastStore.GroupMessage::unread).count());
        var content = new StringBuilder();
        int targetOffset = -1;
        if (group != null) {
            if (!configured(group)) content.append("Archived group\n\n");
            else if (!displayed.groups().get(group)) content.append("Reception disabled for this group\n\n");
            for (var row : displayed.history()) {
                if (row.group().equals(group)) {
                    if (row.equals(target)) targetOffset = content.length();
                    content.append(LocalTimeDisplay.format(row.time())).append(" · ")
                            .append(row.sender()).append(" → Group ").append(row.group())
                            .append(row.outgoing() ? " · RF submitted" : " · Received").append('\n')
                            .append(row.text()).append("\n\n");
                }
            }
        }
        if (!content.toString().equals(history.getText())) {
            var scroll = historyScroll.getVerticalScrollBar();
            int position = scroll.getValue();
            boolean keepScroll = java.util.Objects.equals(group, displayedGroup)
                    && position + scroll.getVisibleAmount() < scroll.getMaximum() - 2;
            history.setText(content.toString());
            if (keepScroll) scroll.setValue(position);
            else history.setCaretPosition(history.getDocument().getLength());
        }
        if (targetOffset >= 0) history.setCaretPosition(targetOffset);
        displayedGroup = group;
    }

    private void send() {
        String group = selected();
        if (!configured(group)) return;
        String body = draft.getText();
        sending = true;
        send.setEnabled(false);
        var operation = session.sendGroup(group, body);
        BroadcastUi.report(session, operation, status, () -> {
            if (draft.getText().equals(body)) draft.setText("");
            refresh();
        });
        operation.whenComplete((result, failure) -> session.later(() -> {
            sending = false;
            render();
        }));
    }

    private void edit(String previous) {
        var name = new JTextField(previous == null ? "" : previous, 12);
        var enabled = new JCheckBox("Receive messages", previous == null || displayed.groups().get(previous));
        var fields = new JPanel(new GridLayout(0, 1, 4, 4));
        var label = new JLabel("Group name");
        label.setLabelFor(name);
        fields.add(label);
        fields.add(name);
        fields.add(enabled);
        if (JOptionPane.showConfirmDialog(this, fields, previous == null ? "Add APRS Group" : "Edit APRS Group",
                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            try {
                String next = BroadcastStore.group(name.getText());
                BroadcastUi.report(session, session.groupSettings(previous, next, enabled.isSelected()), status, () -> {
                    refresh();
                    groups.setSelectedItem(next);
                });
            } catch (IllegalArgumentException failure) {
                status.setText(failure.getMessage());
            }
        }
    }
}
