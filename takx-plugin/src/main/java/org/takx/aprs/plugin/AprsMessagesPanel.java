package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.io.IOException;
import java.util.List;
import java.util.ArrayList;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;

import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder.Address;

final class AprsMessagesPanel extends JPanel {
    private static final long serialVersionUID = 1L;
    private final PluginSession session;
    private final java.awt.CardLayout cards = new java.awt.CardLayout();
    private final GroupMessagesPanel groupPanel;
    private final JPanel directPanel = new JPanel(new BorderLayout());
    private final JComboBox<Object> services = new JComboBox<>();
    private final JButton serviceHelp = new JButton("Service Commands");
    private ServiceCatalog.Service service;
    private Address manualPeer;
    private boolean sendingService;
    private final JComboBox<Address> conversations = new JComboBox<>();
    private final JTextArea history = new JTextArea(16, 36);
    private final JScrollPane historyScroll = new JScrollPane(history);
    private Address historyPeer;
    private final JLabel unreadSummary = new JLabel();
    private final JButton groupMessages = new JButton("Group Messages");
    private final JTextField message = new JTextField();
    private final JLabel status = new JLabel(" ");
    private final JButton send = new JButton("Send APRS Message");
    private List<MessageService.Entry> displayed;
    private final JButton openIncoming = new JButton();
    private final java.util.LinkedHashSet<Address> unreadConversations = new java.util.LinkedHashSet<>();
    private boolean updatingConversations;
    private Address peer;
    private final JButton cancelRetries = new JButton("Cancel Retries");
    private List<Address> displayedPeers = List.of();
    private List<MessageRange> ranges = List.of();
    private MessageRange selection;
    private Object highlight;
    private boolean renderingHistory;

    private record MessageRange(int start, int end, MessageService.Entry entry) {}

    AprsMessagesPanel(PluginSession session, Runnable showStations) {
        this.session = session;
        setLayout(cards);
        add(directPanel, "direct");
        groupPanel = new GroupMessagesPanel(session, () -> cards.show(this, "direct"));
        add(groupPanel, "group");
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var newMessage = new JButton("New APRS Message");
        newMessage.addActionListener(event -> promptDestination());
        var retry = new JButton("Retry Settings");
        retry.addActionListener(event -> configureRetry());
        var stations = new JButton("Stations");
        stations.addActionListener(event -> showStations.run());
        controls.add(newMessage);
        controls.add(stations);
        controls.add(retry);
        groupMessages.addActionListener(event -> cards.show(this, "group"));
        controls.add(groupMessages);
        BroadcastUi.button(controls, "Mark All Messages Read", () -> {
            session.readPersonal(session.messages().history().stream().filter(MessageService.Entry::unread).toList());
            session.readGroups(session.broadcasts().history().stream().filter(BroadcastStore.GroupMessage::unread).toList());
        });
        var top = new JPanel(new GridLayout(0, 1));
        top.add(controls);
        top.add(unreadSummary);
        top.add(conversations);
        conversations.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                    int index, boolean selected, boolean focused) {
                super.getListCellRendererComponent(list, value, index, selected, focused);
                if (value instanceof Address address && displayed != null) {
                    setText(AprsNotifications.label(address.toString(), displayed.stream()
                            .filter(entry -> entry.unread() && address.equals(entry.peer())).count()));
                }
                return this;
            }
        });
        openIncoming.setVisible(false);
        openIncoming.addActionListener(event -> {
            unreadConversations.stream().filter(address -> !address.equals(peer)).findFirst()
                    .ifPresent(this::openConversation);
        });
        top.add(openIncoming);
        var actions = new JButton("Message Actions");
        actions.setToolTipText("Click a message in the history to manage it");
        actions.addActionListener(event -> managementMenu().show(actions, 0, actions.getHeight()));
        var management = new JPanel(new FlowLayout(FlowLayout.LEADING));
        management.add(actions);
        var retryActions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        retryActions.add(cancelRetries);
        top.add(retryActions);
        cancelRetries.setEnabled(false);
        cancelRetries.addActionListener(event -> {
            var entry = selectedMessage();
            if (entry != null) {
                runAction(() -> session.messages().cancel(entry));
            }
        });
        var highlighter = new javax.swing.text.DefaultHighlighter();
        highlighter.setDrawsLayeredHighlights(false);
        history.setHighlighter(highlighter);
        history.addCaretListener(event -> {
            if (!renderingHistory) {
                selectAt(event.getDot());
            }
        });
        top.add(management);
        directPanel.add(top, BorderLayout.NORTH);
        conversations.addActionListener(event -> {
            if (!updatingConversations) {
                peer = (Address) conversations.getSelectedItem();
                if (service != null && !AprsMessage.stationAddress(service.destination()).equals(peer)) {
                    manualPeer = peer;
                    services.setSelectedIndex(0);
                }
                updateHistory();
            }
        });

        history.setEditable(false);
        history.setLineWrap(true);
        history.setWrapStyleWord(true);
        history.getAccessibleContext().setAccessibleDescription(
                "Click a message or use Control Up and Control Down to select it, then use Message Actions");
        bindMessageNavigation("ctrl UP", "previous-aprs-message", -1);
        bindMessageNavigation("ctrl DOWN", "next-aprs-message", 1);
        history.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (javax.swing.SwingUtilities.isLeftMouseButton(event)) {
                    selectAt(history.viewToModel2D(event.getPoint()));
                }
            }
            @Override public void mousePressed(java.awt.event.MouseEvent event) { popup(event); }
            @Override public void mouseReleased(java.awt.event.MouseEvent event) { popup(event); }

            private void popup(java.awt.event.MouseEvent event) {
                if (event.isPopupTrigger()) {
                    int offset = history.viewToModel2D(event.getPoint());
                    if (offset >= 0) {
                        history.setCaretPosition(offset);
                        selectAt(offset);
                    }
                    managementMenu().show(history, event.getX(), event.getY());
                }
            }
        });
        directPanel.add(historyScroll);

        var footer = new JPanel(new GridLayout(0, 1));
        var serviceRow = BroadcastUi.row();
        var serviceLabel = new JLabel("APRS Services & Bots");
        serviceLabel.setLabelFor(services);
        serviceRow.add(serviceLabel);
        services.addItem("Manual messaging");
        ServiceCatalog.SERVICES.forEach(services::addItem);
        services.addActionListener(event -> selectService(services.getSelectedItem() instanceof ServiceCatalog.Service next
                ? next : null));
        serviceRow.add(services);
        serviceHelp.setVisible(false);
        serviceHelp.addActionListener(event -> showServiceHelp());
        serviceRow.add(serviceHelp);
        footer.add(serviceRow);
        var compose = new JPanel(new BorderLayout(6, 0));
        var textLabel = new JLabel("Message text");
        textLabel.setLabelFor(message);
        compose.add(textLabel, BorderLayout.WEST);
        message.getAccessibleContext().setAccessibleName("APRS message text");
        compose.add(message);
        footer.add(compose);
        var sendRow = new JPanel(new FlowLayout(FlowLayout.LEADING));
        sendRow.add(send);
        footer.add(sendRow);
        footer.add(status);
        directPanel.add(footer, BorderLayout.SOUTH);
        send.addActionListener(event -> send());
        refresh();
    }

    private void selectService(ServiceCatalog.Service next) {
        if (next != null && service == null) manualPeer = peer;
        service = next;
        peer = service == null ? manualPeer : AprsMessage.stationAddress(service.destination());
        serviceHelp.setVisible(service != null);
        status.setText(service == null ? " " : service.description());
        updateConversations(session.messages().history());
    }

    private void showServiceHelp() {
        if (service == null) return;
        var current = service;
        var form = new JPanel(new BorderLayout(4, 4));
        var help = new JTextArea(current.help(), 10, 42);
        help.setEditable(false);
        help.setLineWrap(true);
        help.setWrapStyleWord(true);
        help.setCaretPosition(0);
        form.add(new JScrollPane(help));
        var examples = new JComboBox<>(current.examples().toArray(String[]::new));
        var actions = BroadcastUi.row();
        actions.add(examples);
        BroadcastUi.button(actions, "Insert Example", () -> {
            if (insertServiceExample((String) examples.getSelectedItem())) {
                var dialog = javax.swing.SwingUtilities.getWindowAncestor(form);
                if (dialog != null) dialog.dispose();
            }
        });
        var url = new JTextField(current.documentation());
        url.setEditable(false);
        var links = new JPanel(new BorderLayout(4, 4));
        links.add(url);
        var linkButton = new JButton("Open Documentation");
        linkButton.addActionListener(event -> {
            if (!java.awt.Desktop.isDesktopSupported()) return;
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                try {
                    java.awt.Desktop.getDesktop().browse(java.net.URI.create(current.documentation()));
                } catch (IOException | RuntimeException failure) {
                    java.awt.EventQueue.invokeLater(() -> status.setText(failure.getMessage()));
                }
            });
        });
        links.add(linkButton, BorderLayout.EAST);
        var bottom = new JPanel(new BorderLayout());
        bottom.add(actions, BorderLayout.NORTH);
        bottom.add(links, BorderLayout.SOUTH);
        form.add(bottom, BorderLayout.SOUTH);
        JOptionPane.showMessageDialog(this, form, current.toString(), JOptionPane.PLAIN_MESSAGE);
    }

    boolean insertServiceExample(String example) {
        if (!message.getText().isEmpty() && JOptionPane.showConfirmDialog(this, "Replace the unsent message?",
                "Insert APRS Service Example", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return false;
        message.setText(example);
        return true;
    }

    private void promptDestination() {
        var address = new JTextField(14);
        var error = new JLabel(" ");
        var form = new JPanel(new GridLayout(0, 1, 4, 4));
        var label = new JLabel("APRS callsign (optional -SSID)");
        label.setLabelFor(address);
        form.add(label);
        form.add(address);
        form.add(error);
        while (JOptionPane.showConfirmDialog(this, form, "New APRS Message",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
            try {
                openManualConversation(address.getText());
                return;
            } catch (IllegalArgumentException invalid) {
                error.setText(invalid.getMessage());
                address.selectAll();
            }
        }
    }

    void openManualConversation(String address) {
        openConversation(AprsMessage.stationAddress(address));
    }

    void openConversation(Address address) {
        cards.show(this, "direct");
        boolean fromService = service != null;
        if (fromService) services.setSelectedIndex(0);
        try {
            session.messages().openConversation(address);
        } catch (IOException failure) {
            status.setText(failure.getMessage());
            return;
        }
        if (!fromService && !address.equals(peer)) {
            message.setText("");
        }
        peer = address;
        status.setText(" ");
        updateConversations(session.messages().history());
        java.awt.EventQueue.invokeLater(message::requestFocusInWindow);
    }

    boolean openReceived(AprsNotifications.Alert alert) {
        if (alert.category() == AprsNotifications.Category.GROUP) {
            if (!groupPanel.openReceived(alert)) return false;
            cards.show(this, "group");
            return true;
        }
        var match = session.messages().history().stream().filter(entry -> !entry.outgoing()
                && entry.sender().toString().equals(alert.sender()) && entry.recipient().toString().equals(alert.address())
                && entry.time().equals(alert.time()) && entry.text().equals(alert.text())
                && java.util.Objects.equals(entry.number(), alert.number())).findFirst().orElse(null);
        if (match == null) return false;
        cards.show(this, "direct");
        if (service != null) services.setSelectedIndex(0);
        if (!match.peer().equals(peer)) message.setText("");
        peer = match.peer();
        updateConversations(session.messages().history());
        ranges.stream().filter(range -> match.sameMessage(range.entry())).findFirst()
                .ifPresent(range -> history.setCaretPosition(range.start()));
        return true;
    }

    void refresh() {
        groupPanel.refresh();
        long groupsUnread = session.broadcasts().history().stream().filter(BroadcastStore.GroupMessage::unread).count();
        groupMessages.setText(AprsNotifications.label("Group Messages", groupsUnread));
        var entries = session.messages().history();
        long personalUnread = entries.stream().filter(MessageService.Entry::unread).count();
        unreadSummary.setText("Unread messages · Personal " + personalUnread + " · Groups " + groupsUnread);
        if (displayed != entries || !displayedPeers.equals(session.messages().conversations())) {
            updateConversations(entries);
        }
        if (AprsNotifications.viewed(history)) {
            session.readPersonal(entries.stream().filter(entry -> entry.unread() && entry.peer().equals(peer)).toList());
        }
    }

    private void updateConversations(List<MessageService.Entry> entries) {
        displayed = entries;
        displayedPeers = session.messages().conversations();
        unreadConversations.clear();
        entries.stream().filter(MessageService.Entry::unread).forEach(entry -> unreadConversations.add(entry.peer()));
        var available = new ArrayList<>(displayedPeers);
        if (service != null && !available.contains(peer)) available.add(peer);
        var selected = peer != null && available.contains(peer) ? peer
                : displayedPeers.isEmpty() ? null : displayedPeers.get(displayedPeers.size() - 1);
        updatingConversations = true;
        try {
            var existing = conversations.getModel();
            if (!available.equals(java.util.stream.IntStream.range(0, existing.getSize())
                    .mapToObj(existing::getElementAt).toList())) {
                conversations.setModel(new javax.swing.DefaultComboBoxModel<>(available.toArray(Address[]::new)));
            }
            conversations.setSelectedItem(selected);
            peer = selected;
        } finally {
            updatingConversations = false;
        }
        conversations.repaint();
        updateHistory();
    }

    private void updateHistory() {
        var nextUnread = unreadConversations.stream().filter(address -> !address.equals(peer)).findFirst();
        openIncoming.setVisible(nextUnread.isPresent());
        nextUnread.ifPresent(address -> openIncoming.setText("New APRS message from " + address));
        send.setEnabled(peer != null && !sendingService);
        message.setEnabled(peer != null);
        var selected = selectedMessage();
        var nextRanges = new ArrayList<MessageRange>();
        var text = new StringBuilder();
        if (peer != null && displayed != null) {
            for (var entry : displayed) {
                if (entry.peer().equals(peer)) {
                    int start = text.length();
                    text.append("APRS ").append(entry.outgoing() ? "outgoing" : "incoming")
                            .append(" · ").append(LocalTimeDisplay.format(entry.time())).append('\n')
                            .append(entry.sender()).append(" → ").append(entry.recipient())
                            .append(entry.number() == null ? "" : " · #" + entry.number())
                            .append(" · ").append(statusLabel(entry.status()))
                            .append('\n').append(entry.text()).append("\n\n");
                    nextRanges.add(new MessageRange(start, text.length(), entry));
                }
            }
        }
        String next = text.toString();
        int caret = history.getCaretPosition();
        var scroll = historyScroll.getVerticalScrollBar();
        int scrollPosition = scroll.getValue();
        boolean keepScroll = java.util.Objects.equals(historyPeer, peer)
                && scrollPosition + scroll.getVisibleAmount() < scroll.getMaximum() - 2;
        historyPeer = peer;
        int offset = selection == null ? 0 : caret - selection.start();
        ranges = nextRanges;
        var retained = nextRanges.stream().filter(range -> range.entry().sameMessage(selected)).findFirst().orElse(null);
        renderingHistory = true;
        try {
            if (!next.equals(history.getText())) {
                history.setText(next);
                int place = retained != null ? Math.min(Math.max(offset, 0), retained.end() - retained.start() - 1)
                        + retained.start() : selected == null ? next.length() : Math.min(caret, next.length());
                history.setCaretPosition(place);
                if (keepScroll) scroll.setValue(scrollPosition);
            }
            setSelection(retained);
        } finally {
            renderingHistory = false;
        }
    }

    private void bindMessageNavigation(String key, String name, int step) {
        history.getInputMap().put(javax.swing.KeyStroke.getKeyStroke(key), name);
        history.getActionMap().put(name, new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                if (ranges.isEmpty()) {
                    return;
                }
                int index = selection == null ? -1 : ranges.indexOf(selection);
                int next = index < 0 ? (step < 0 ? ranges.size() - 1 : 0)
                        : Math.max(0, Math.min(ranges.size() - 1, index + step));
                var range = ranges.get(next);
                history.setCaretPosition(range.start());
                setSelection(range);
            }
        });
    }

    private void selectAt(int offset) {
        setSelection(ranges.stream().filter(range -> offset >= range.start() && offset < range.end() - 1)
                .findFirst().orElse(null));
    }

    private void setSelection(MessageRange range) {
        if (highlight != null) {
            history.getHighlighter().removeHighlight(highlight);
            highlight = null;
        }
        selection = range;
        if (range != null) {
            var color = history.getSelectionColor();
            var fill = new java.awt.Color(color.getRed(), color.getGreen(), color.getBlue(), 110);
            try {
                highlight = history.getHighlighter().addHighlight(range.start(), range.end() - 1,
                        new javax.swing.text.DefaultHighlighter.DefaultHighlightPainter(fill) {
                            @Override public void paint(java.awt.Graphics g, int start, int end, java.awt.Shape bounds,
                                                        javax.swing.text.JTextComponent component) {
                                try {
                                    var first = component.modelToView2D(start);
                                    var last = component.modelToView2D(end - 1);
                                    if (first != null && last != null) {
                                        var area = bounds.getBounds();
                                        g.setColor(getColor());
                                        g.fillRect(area.x, (int) first.getY(), area.width,
                                                (int) Math.ceil(last.getMaxY() - first.getY()));
                                    }
                                } catch (javax.swing.text.BadLocationException ignored) {
                                    // A refreshed document can invalidate old paint offsets.
                                }
                            }
                        });
            } catch (javax.swing.text.BadLocationException invalid) {
                throw new IllegalStateException("Invalid APRS message selection", invalid);
            }
        }
        updateCancelButton();
    }

    private void updateCancelButton() {
        var entry = selectedMessage();
        cancelRetries.setEnabled(entry != null && entry.canCancel());
    }

    private static String statusLabel(MessageService.Status status) {
        return switch (status) {
            case QUEUED -> "Pending";
            case WAITING_FOR_ACK -> "Submitted to TNC · awaiting APRS ACK";
            case ACKNOWLEDGED -> "Acknowledged";
            case EXPIRED -> "Failed · no APRS ACK";
            case REJECTED -> "Rejected";
            case CANCELED -> "Canceled";
            case RECEIVED -> "Received";
            case ACK_QUEUED -> "ACK pending";
            case ACK_SUBMITTED -> "ACK submitted";
        };
    }

    private MessageService.Entry selectedMessage() {
        return selection == null ? null : selection.entry();
    }

    JPopupMenu managementMenu() {
        var menu = new JPopupMenu();
        var selected = selectedMessage();
        if (selected != null) {
            addAction(menu, "Delete message", true, () -> session.messages().delete(selected));
            addAction(menu, "Cancel Retries", selected.canCancel(), () -> session.messages().cancel(selected));
            addAction(menu, "Retry message", selected.canRetry(), () -> session.retryMessage(selected));
            menu.addSeparator();
        }
        var conversation = peer;
        addAction(menu, "Delete conversation", conversation != null && displayedPeers.contains(conversation), () -> {
            if (service != null) services.setSelectedIndex(0);
            session.messages().deleteConversation(conversation);
            message.setText("");
            peer = null;
        });
        addAction(menu, "Clear APRS history…", !displayedPeers.isEmpty(), () -> {
            if (JOptionPane.showConfirmDialog(this, "Delete all APRS conversations and messages, and cancel pending retries?",
                    "Clear APRS History", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION) {
                if (service != null) services.setSelectedIndex(0);
                session.messages().clear();
                message.setText("");
                peer = null;
            }
        });
        return menu;
    }

    @FunctionalInterface
    private interface ManagementAction {
        void run() throws IOException;
    }

    private void addAction(JPopupMenu menu, String text, boolean enabled, ManagementAction action) {
        var item = new JMenuItem(text);
        item.setEnabled(enabled);
        item.addActionListener(event -> runAction(action));
        menu.add(item);
    }

    private void runAction(ManagementAction action) {
        try {
            action.run();
            status.setText(" ");
            refresh();
        } catch (IOException | IllegalArgumentException failure) {
            status.setText(failure.getMessage());
        }
    }

    private void send() {
        if (peer == null || sendingService) {
            return;
        }
        if (service != null) {
            Address destination = peer;
            String body = message.getText();
            sendingService = true;
            send.setEnabled(false);
            var operation = session.broadcastAction(() -> {
                session.queueMessage(destination, body);
                return "Queued for " + session.transportName();
            });
            BroadcastUi.report(operation, status, () -> {
                if (message.getText().equals(body)) message.setText("");
                refresh();
            });
            operation.whenComplete((result, failure) -> java.awt.EventQueue.invokeLater(() -> {
                sendingService = false;
                updateHistory();
            }));
            return;
        }
        try {
            session.queueMessage(peer, message.getText());
            message.setText("");
            status.setText("Queued for " + session.transportName());
            refresh();
        } catch (IOException | IllegalArgumentException failure) {
            status.setText(failure.getMessage());
        }
    }

    private void configureRetry() {
        var retry = session.messages().retry();
        var limit = new JTextField(Integer.toString(retry.limit()));
        var seconds = new JTextField(Integer.toString(retry.seconds()));
        var fields = new JPanel(new GridLayout(0, 2, 6, 5));
        fields.add(new JLabel("Retries after initial submission"));
        fields.add(limit);
        fields.add(new JLabel("Retry interval (seconds)"));
        fields.add(seconds);
        if (JOptionPane.showConfirmDialog(this, fields, "APRS Message Retry Settings",
                JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION) {
            try {
                session.messages().configure(new MessageService.Retry(Integer.parseInt(limit.getText().strip()),
                        Integer.parseInt(seconds.getText().strip())));
                status.setText("Retry settings saved");
            } catch (IOException | IllegalArgumentException failure) {
                status.setText(failure.getMessage());
            }
        }
    }
}
