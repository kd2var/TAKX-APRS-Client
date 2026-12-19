package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.Locale;
import javax.swing.JComboBox;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.ImageIcon;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.station.StationRepository.Station;

final class AprsPanel extends JPanel {
    private static final long serialVersionUID = 1L;
    private final PluginSession session;
    private final AprsIcons icons;
    private BluetoothConnectionPanel bluetooth;

    void dispose() { bluetooth.dispose(); }
    private final JPanel header = new JPanel(new GridLayout(0, 1));
    private final JLabel status = new JLabel();
    private final JLabel notice = new JLabel();
    private final JTextField filter = new JTextField(18);
    private final JCheckBox autoScroll = new JCheckBox("Auto-scroll", true);
    private final JTextArea detail = new JTextArea(6, 40);
    private List<PacketEvent> packets = List.of();
    private List<Station> rowSource;
    private Coordinates rowPosition;
    private StationSettings rowSettings;
    private List<StationSettings.Row> stations = List.of();
    private StationSettings.Units displayUnits = StationSettings.Units.MILES;
    private final JLabel distanceStatus = new JLabel();
    private final JLabel stationNotice = new JLabel(" ");
    private final JLabel objectScheduleStatus = new JLabel();
    private final JLabel objectStatus = new JLabel(" ");
    private final JLabel beaconStatus = new JLabel();
    private final BeaconPanel beaconPanel;
    private final AprsIsPanel internetPanel;
    private final Supplier<Coordinates> ownPosition;
    private final PacketTable packetModel = new PacketTable();
    private final StationTable stationModel = new StationTable();
    private final JTable monitor = table(packetModel);
    private final JTable stationTable = table(stationModel);
    private long packetRevision = -1;
    private final JTabbedPane tabs = new JTabbedPane();
    private final CardLayout stationLayout = new CardLayout();
    private final JPanel stationCards = new JPanel(stationLayout);
    private final StationInfoPanel stationInfo;
    private Consumer<Address> openMessage;
    private final EntityPanel entityPanel;
    private final BulletinsPanel bulletins;
    private final JPanel messagesPage = new JPanel(new FlowLayout(FlowLayout.LEADING));
    private final JButton openMessages = new JButton("Open APRS Messages");
    private final JPanel publishedPanel = new JPanel(new BorderLayout());
    private final javax.swing.JList<PublishedObjects.Publication> publishedList = new javax.swing.JList<>();
    private final JTextArea publishedDetails = new JTextArea(10, 36);
    private List<PublishedObjects.Publication> displayedPublications = List.of();
    private boolean showingStationInfo;

    AprsPanel(PluginSession session, AprsIcons icons, Predicate<Station> center, Function<Station, Double> distance) {
        this(session, icons, center, distance, () -> null);
    }

    AprsPanel(PluginSession session, AprsIcons icons, Predicate<Station> center,
              Function<Station, Double> distance, Supplier<Coordinates> position) {
        super(new BorderLayout());
        this.session = session;
        ownPosition = position;
        internetPanel = new AprsIsPanel(session);
        this.icons = icons;
        header.add(status);
        header.add(beaconStatus);
        add(header, BorderLayout.NORTH);
        beaconPanel = new BeaconPanel(session, icons, position);
        stationInfo = new StationInfoPanel(session, icons, this::showStationList, center, distance);
        stationCards.add(stationList(), "list");
        stationCards.add(stationInfo, "info");
        tabs.addTab("Stations", stationCards);
        stationTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (javax.swing.SwingUtilities.isLeftMouseButton(event)) {
                    openStationRow(stationTable.rowAtPoint(event.getPoint()));
                }
            }
        });
        stationTable.getInputMap().put(javax.swing.KeyStroke.getKeyStroke("ENTER"), "stationInfo");
        stationTable.getActionMap().put("stationInfo", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                openStationRow(stationTable.getSelectedRow());
            }
        });
        entityPanel = new EntityPanel(icons, session);
        tabs.addTab("Received Objects", entityPanel);
        publishedList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        publishedList.putClientProperty("html.disable", Boolean.TRUE);
        publishedDetails.setEditable(false);
        publishedList.addListSelectionListener(event -> refreshPublicationDetails());
        var publishedScroll = new JScrollPane(publishedList);
        publishedScroll.setColumnHeaderView(new JLabel(" Published object · Source · Status"));
        publishedPanel.add(new ObjectDivider(session.uiFile("published-object-divider"), publishedScroll,
                new JScrollPane(publishedDetails)));
        tabs.addTab("My Published Objects", publishedPanel);
        tabs.addTab("Packet Monitor", packetPanel());
        bulletins = new BulletinsPanel(session);
        tabs.addTab("Bulletins", bulletins);
        messagesPage.add(openMessages);
        openMessages.setEnabled(false);
        tabs.addTab("Messages", messagesPage);
        tabs.addTab("Notifications", session.notifications.settingsPanel());
        tabs.addTab("Beacon Configuration", beaconPanel);
        tabs.addTab("Object Settings", objectSettingsPanel());
        tabs.addTab("Connection Settings", connectionPanel());
        add(tabs);
        stationTable.setRowHeight(28);
        int[] widths = {65, 105, 90, 210, 210, 160};
        for (int column = 0; column < widths.length; column++) {
            stationTable.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
    }

    boolean openBulletin(AprsNotifications.Alert alert) {
        if (!bulletins.openReceived(alert)) return false;
        tabs.setSelectedComponent(bulletins);
        return true;
    }

    void setOpenMessagesAction(Runnable open) {
        openMessages.setEnabled(true);
        openMessages.addActionListener(event -> open.run());
    }

    void setStationMessageAction(Consumer<Address> action) {
        openMessage = action;
        stationInfo.setMessageAction(action);
        var popup = new javax.swing.JPopupMenu();
        var item = new javax.swing.JMenuItem("APRS Message");
        item.addActionListener(event -> openSelectedStationMessage());
        popup.add(item);
        stationTable.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) { maybeShow(event); }
            @Override public void mouseReleased(MouseEvent event) { maybeShow(event); }

            private void maybeShow(MouseEvent event) {
                int row = stationTable.rowAtPoint(event.getPoint());
                if (event.isPopupTrigger() && row >= 0) {
                    stationTable.setRowSelectionInterval(row, row);
                    popup.show(stationTable, event.getX(), event.getY());
                }
            }
        });
    }

    void openSelectedStationMessage() {
        int row = stationTable.getSelectedRow();
        if (openMessage != null && row >= 0 && row < stations.size()) {
            openMessage.accept(stations.get(row).station().address());
        }
    }

    void addObjectActions(Runnable create, Supplier<Coordinates> selectedPoint) {
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var createButton = new JButton("Publish Selected Point as APRS Object");
        createButton.setToolTipText("Use the selected TAK-X map point");
        createButton.addActionListener(event -> create.run());
        var manageButton = new JButton("Manage Selected Object");
        manageButton.setEnabled(false);
        publishedList.addListSelectionListener(event -> manageButton.setEnabled(publishedList.getSelectedValue() != null));
        manageButton.addActionListener(event -> ObjectEditor.manage(this, session, publishedList.getSelectedValue(),
                selectedPoint));
        var publish = new JPanel(new FlowLayout(FlowLayout.LEADING));
        publish.add(createButton);
        var sendBeacon = new JButton("Send Beacon Now");
        sendBeacon.addActionListener(event -> session.sendBeaconNow(ownPosition.get()));
        publish.add(sendBeacon);
        header.add(publish);
        header.add(objectStatus);
        actions.add(manageButton);
        publishedPanel.add(actions, BorderLayout.NORTH);
    }

    void setEntityCenterAction(Predicate<EntityStore.Entity> center) { entityPanel.setCenterAction(center); }

    private void refreshPublications() {
        var next = session.allPublishedObjects();
        if (!next.equals(displayedPublications)) {
            var prior = publishedList.getSelectedValue();
            displayedPublications = next;
            publishedList.setListData(next.toArray(PublishedObjects.Publication[]::new));
            if (prior != null) {
                for (int i = 0; i < next.size(); i++) {
                    if (prior.packet().name().equals(next.get(i).packet().name())
                            && prior.packet().route().source().equals(next.get(i).packet().route().source())) {
                        publishedList.setSelectedIndex(i);
                        break;
                    }
                }
            }
        }
        refreshPublicationDetails();
    }

    private PublishedObjects.Publication detailPublication;
    private ObjectSettings detailSettings;
    private java.time.Instant detailDue;

    private void refreshPublicationDetails() {
        var selected = publishedList.getSelectedValue();
        var settings = session.objectSettings();
        var due = selected == null ? null : session.nextObjectTransmission(selected);
        if (selected == detailPublication && settings == detailSettings && Objects.equals(due, detailDue)) return;
        detailPublication = selected;
        detailSettings = settings;
        detailDue = due;
        String next = selected == null ? "" : ObjectEditor.details(session, selected);
        if (!publishedDetails.getText().equals(next)) {
            publishedDetails.setText(next);
            publishedDetails.setCaretPosition(0);
        }
    }

    void refreshEntities(List<EntityStore.Entity> entities) {
        entityPanel.refresh(entities);
    }

    void openEntity(EntityStore.Key key) {
        var publication = session.publication(key);
        if (publication != null) {
            refreshPublications();
            tabs.setSelectedComponent(publishedPanel);
            publishedList.setSelectedValue(publication, true);
            return;
        }
        entityPanel.refresh(session.entities());
        tabs.setSelectedComponent(entityPanel);
        entityPanel.open(key);
    }

    void openStationRow(int row) {
        if (row >= 0 && row < stations.size()) {
            openStation(stations.get(row).station().address());
        }
    }

    void openStation(Address address) {
        tabs.setSelectedComponent(stationCards);
        showingStationInfo = true;
        stationInfo.open(address);
        stationLayout.show(stationCards, "info");
    }

    void showStationList() {
        tabs.setSelectedComponent(stationCards);
        showingStationInfo = false;
        stationLayout.show(stationCards, "list");
        stationTable.requestFocusInWindow();
    }

    String stationInfoText() {
        return stationInfo.currentText();
    }

    private JPanel stationList() {
        var panel = new JPanel(new BorderLayout());
        var preferences = session.stationSettings();
        var sort = new JComboBox<>(StationSettings.Sort.values());
        sort.setSelectedItem(preferences.sort());
        var units = new JComboBox<>(StationSettings.Units.values());
        units.setSelectedItem(preferences.units());
        var toolbar = new JPanel(new FlowLayout(FlowLayout.LEADING));
        toolbar.add(new JLabel("Sort by"));
        toolbar.add(sort);
        toolbar.add(new JLabel("Distance units"));
        toolbar.add(units);
        var message = new JButton("APRS Message");
        message.setEnabled(false);
        message.addActionListener(event -> openSelectedStationMessage());
        stationTable.getSelectionModel().addListSelectionListener(event ->
                message.setEnabled(stationTable.getSelectedRow() >= 0 && openMessage != null));
        var messageActions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        messageActions.add(message);
        var top = new JPanel(new GridLayout(0, 1));
        top.add(toolbar);
        top.add(messageActions);
        top.add(distanceStatus);
        top.add(stationNotice);
        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(stationTable));

        var stale = new JTextField(Integer.toString(preferences.staleMinutes()), 4);
        var retention = new JTextField(Integer.toString(preferences.retentionMinutes()), 5);
        var hideMap = new JCheckBox("Hide stale on map", preferences.hideStaleMap());
        var showList = new JCheckBox("Show stale in list", preferences.showStaleList());
        var settings = new JPanel(new GridLayout(0, 2, 4, 4));
        settings.add(new JLabel("Stale after (minutes)"));
        settings.add(stale);
        settings.add(new JLabel("Retain for (minutes)"));
        settings.add(retention);
        settings.add(hideMap);
        settings.add(showList);
        var apply = new JButton("Apply station settings");
        settings.add(apply);
        panel.add(settings, BorderLayout.SOUTH);
        Runnable savePresentation = () -> {
            var current = session.stationSettings();
            saveStations(current.staleMinutes(), current.retentionMinutes(), current.hideStaleMap(),
                    current.showStaleList(), sort, units);
        };
        sort.addActionListener(event -> savePresentation.run());
        units.addActionListener(event -> savePresentation.run());
        apply.addActionListener(event -> {
            try {
                saveStations(Integer.parseInt(stale.getText().strip()), Integer.parseInt(retention.getText().strip()),
                        hideMap.isSelected(), showList.isSelected(), sort, units);
            } catch (IllegalArgumentException invalid) {
                stationNotice.setText("Use whole minutes for stale and retention thresholds.");
            }
        });
        return panel;
    }

    private void saveStations(int stale, int retention, boolean hideMap, boolean showList,
                              JComboBox<StationSettings.Sort> sort, JComboBox<StationSettings.Units> units) {
        try {
            session.configureStations(new StationSettings(stale, retention, hideMap, showList,
                    (StationSettings.Sort) sort.getSelectedItem(), (StationSettings.Units) units.getSelectedItem()));
            stationNotice.setText("Station settings saved");
            stationInfo.refresh();
        } catch (IOException | IllegalArgumentException failure) {
            stationNotice.setText("Station settings: " + failure.getMessage());
        }
    }

    private JPanel objectSettingsPanel() {
        var settings = session.objectSettings();
        var automatic = new JCheckBox("Enable automatic object retransmission", settings.automatic());
        var hide = new JCheckBox("Hide Locally Published APRS Objects From Map", settings.hideLocal());
        var interval = new JTextField(Integer.toString(settings.intervalMinutes()), 5);
        var fields = new JPanel(new GridLayout(0, 1, 4, 4));
        fields.add(automatic);
        fields.add(hide);
        var timing = new JPanel(new FlowLayout(FlowLayout.LEADING));
        timing.add(new JLabel("Retransmission interval (minutes)"));
        timing.add(interval);
        fields.add(timing);
        fields.add(new JLabel("Object destination and path use Beacon Configuration."));
        var save = new JButton("Apply object settings");
        var feedback = new JLabel();
        save.addActionListener(event -> {
            try {
                session.configureObjects(new ObjectSettings(automatic.isSelected(),
                        Integer.parseInt(interval.getText().strip()), hide.isSelected()));
                feedback.setText("Object settings saved");
            } catch (IOException | IllegalArgumentException failure) {
                feedback.setText(failure.getMessage());
            }
        });
        fields.add(save);
        var transmit = new JButton("Transmit Now…");
        transmit.addActionListener(event -> ObjectEditor.transmitNow(this, session));
        fields.add(transmit);
        fields.add(feedback);
        fields.add(objectScheduleStatus);
        var panel = new JPanel(new BorderLayout());
        panel.add(fields, BorderLayout.NORTH);
        return panel;
    }

    private JPanel connectionPanel() {
        var savedAgwpe = session.settings();
        var savedRf = session.rfSettings();
        var mode = new JComboBox<>(RfSettings.Mode.values());
        mode.setSelectedItem(savedRf.mode());
        var agwpe = new ConnectionForm(savedAgwpe.host(), savedAgwpe.port(), savedAgwpe.retrySeconds(),
                savedAgwpe.enabled(), savedAgwpe.reconnect());
        var kiss = new ConnectionForm(savedRf.host(), savedRf.port(), savedRf.retrySeconds(),
                savedRf.enabled(), savedRf.reconnect());
        var radioPort = new JTextField(Integer.toString(savedRf.radioPort()));
        var timeout = new JTextField(Integer.toString(savedRf.timeoutMillis()));
        kiss.fields.add(new JLabel("KISS radio port (0–15)"));
        kiss.fields.add(radioPort);
        kiss.fields.add(new JLabel("Connect timeout (milliseconds)"));
        kiss.fields.add(timeout);

        bluetooth = new BluetoothConnectionPanel(session.bluetoothSettings());
        var layout = new CardLayout();
        var forms = new JPanel(layout);
        forms.add(agwpe.fields, RfSettings.Mode.AGWPE.name());
        forms.add(kiss.fields, RfSettings.Mode.KISS_TCP.name());
        forms.add(bluetooth, RfSettings.Mode.BLUETOOTH_KISS.name());
        layout.show(forms, savedRf.mode().name());
        mode.addActionListener(event -> layout.show(forms, ((RfSettings.Mode) mode.getSelectedItem()).name()));
        var diagnostic = new JCheckBox("Detailed receive diagnostics in Packet Monitor", session.receiveDiagnostics());
        var view = new JPanel(new BorderLayout());
        var selection = new JPanel(new FlowLayout(FlowLayout.LEADING));
        selection.add(new JLabel("RF transport"));
        selection.add(mode);
        view.add(selection, BorderLayout.NORTH);
        view.add(forms);

        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var apply = new JButton("Apply");
        var connect = new JButton("Connect");
        var disconnect = new JButton("Disconnect");
        actions.add(apply);
        actions.add(connect);
        actions.add(disconnect);
        var footer = new JPanel(new GridLayout(0, 1));
        footer.add(diagnostic);
        footer.add(actions);
        footer.add(notice);
        view.add(footer, BorderLayout.SOUTH);

        Consumer<Boolean> save = start -> {
            var selected = (RfSettings.Mode) mode.getSelectedItem();
            var form = selected == RfSettings.Mode.AGWPE ? agwpe : kiss;
            boolean nextEnabled = selected == RfSettings.Mode.BLUETOOTH_KISS ? bluetooth.enabled() : form.enabled.isSelected();
            try {
                var nextAgwpe = session.settings();
                var nextRf = session.rfSettings().withMode(selected);
                var nextBluetooth = session.bluetoothSettings();
                switch (selected) {
                    case AGWPE -> nextAgwpe = new ConnectionSettings(form.host.getText(), number(form.port), nextEnabled,
                            form.reconnect.isSelected(), number(form.retry));
                    case KISS_TCP -> nextRf = new RfSettings(selected, form.host.getText(), number(form.port),
                            number(radioPort), nextEnabled, form.reconnect.isSelected(), number(form.retry), number(timeout));
                    case BLUETOOTH_KISS -> nextBluetooth = bluetooth.settings(nextEnabled);
                }
                session.configureRf(nextRf, nextAgwpe, nextBluetooth, diagnostic.isSelected());
                if (selected == RfSettings.Mode.BLUETOOTH_KISS) {
                    bluetooth.setEnabledOnStartup(nextEnabled);
                } else {
                    form.enabled.setSelected(nextEnabled);
                }
                if (start) session.connectRf();
                notice.setText(selected + " settings applied");
            } catch (IOException | IllegalArgumentException failure) {
                notice.setText("Could not apply settings: " + failure.getMessage());
            }
        };
        apply.addActionListener(event -> save.accept(false));
        connect.addActionListener(event -> save.accept(true));
        disconnect.addActionListener(event -> {
            try {
                var active = session.rfSettings().mode();
                session.disconnectRf();
                notice.setText(active + " disconnected");
            } catch (IOException failure) {
                notice.setText("Disconnected. Could not save startup settings: " + failure.getMessage());
            }
        });
        var connections = new JTabbedPane();
        connections.addTab("RF", view);
        connections.addTab("APRS-IS", internetPanel);
        var panel = new JPanel(new BorderLayout());
        panel.add(new JScrollPane(connections));
        return panel;
    }

    private static int number(JTextField field) {
        return Integer.parseInt(field.getText().strip());
    }

    private static final class ConnectionForm {
        final JPanel fields = new JPanel(new GridLayout(0, 2, 6, 6));
        final JTextField host;
        final JTextField port;
        final JTextField retry;
        final JCheckBox enabled;
        final JCheckBox reconnect;

        ConnectionForm(String hostname, int tcpPort, int retrySeconds, boolean active, boolean autoReconnect) {
            host = new JTextField(hostname);
            port = new JTextField(Integer.toString(tcpPort));
            retry = new JTextField(Integer.toString(retrySeconds));
            enabled = new JCheckBox("Connect Automatically", active);
            reconnect = new JCheckBox("Reconnect automatically", autoReconnect);
            fields.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            fields.add(new JLabel("Hostname or IP address"));
            fields.add(host);
            fields.add(new JLabel("TCP port"));
            fields.add(port);
            fields.add(new JLabel("Retry delay (seconds)"));
            fields.add(retry);
            fields.add(enabled);
            fields.add(reconnect);
        }
    }

    private JPanel packetPanel() {
        var actions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        actions.add(new JLabel("Filter"));
        actions.add(filter);
        actions.add(autoScroll);
        var copy = new JButton("Copy raw");
        var hex = new JButton("Copy packet hex");
        copy.setEnabled(false);
        hex.setEnabled(false);
        copy.addActionListener(event -> copy(false));
        hex.addActionListener(event -> copy(true));
        actions.add(copy);
        actions.add(hex);
        monitor.getSelectionModel().addListSelectionListener(event -> {
            var packet = selectedPacket();
            copy.setEnabled(packet != null);
            hex.setEnabled(packet != null);
            detail.setText(packet == null ? "" : session.monitor().details(packet));
            detail.setCaretPosition(0);
        });
        detail.setEditable(false);
        detail.setLineWrap(true);
        autoScroll.addActionListener(event -> scrollToLatest());
        filter.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent event) { refreshPackets(); }
            @Override public void removeUpdate(DocumentEvent event) { refreshPackets(); }
            @Override public void changedUpdate(DocumentEvent event) { refreshPackets(); }
        });
        var panel = new JPanel(new BorderLayout());
        panel.add(actions, BorderLayout.NORTH);
        var split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(monitor), new JScrollPane(detail));
        split.setResizeWeight(0.75);
        panel.add(split);
        return panel;
    }

    static void clipboardUnavailable(JTextArea detail) {
        String error = "\nClipboard unavailable.";
        if (!detail.getText().endsWith(error)) detail.append(error);
    }

    private void copy(boolean hex) {
        PacketEvent packet = selectedPacket();
        if (packet != null) {
            try {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(
                        new StringSelection(hex ? packet.rawHex() : PacketMonitor.raw(packet)), null);
            } catch (IllegalStateException | java.awt.HeadlessException failure) {
                clipboardUnavailable(detail);
            }
        }
    }

    private void updateTabTitle(JPanel page, String title) {
        int index = tabs.indexOfComponent(page);
        if (!title.equals(tabs.getTitleAt(index))) tabs.setTitleAt(index, title);
    }

    void refresh(List<Station> next) {
        refresh(next, null);
    }

    void refresh(List<Station> next, Coordinates own) {
        bulletins.refresh();
        updateTabTitle(bulletins, AprsNotifications.label("Bulletins", session.unreadBulletins()));
        updateTabTitle(messagesPage, AprsNotifications.label("Messages", session.unreadMessages()));
        status.setText("APRS Client 0.9.0 · " + session.transportName() + " · " + session.status());
        beaconStatus.setText("Beacon: " + session.beaconState().message());
        beaconPanel.refresh(own);
        internetPanel.refresh();
        refreshPublications();
        objectStatus.setText(session.objectStatus());
        objectScheduleStatus.setText("Last submitted: " + LocalTimeDisplay.readable(session.lastObjectTransmission())
                + " · Next scheduled: " + LocalTimeDisplay.format(session.nextObjectTransmission()));
        if (showingStationInfo && tabs.getSelectedComponent() == stationCards) {
            stationInfo.refresh();
        }
        if (packetRevision != session.monitor().revision()) {
            refreshPackets();
        }
        var display = session.stationSettings();
        distanceStatus.setText(own != null ? "" : display.sort() == StationSettings.Sort.DISTANCE
                ? "TAK-X position unavailable. Showing stations by last heard."
                : "TAK-X position unavailable. Distances cannot be calculated.");
        if (rowSource == next && display.equals(rowSettings) && Objects.equals(rowPosition, own)) return;
        rowSource = next;
        rowSettings = display;
        rowPosition = own;
        List<StationSettings.Row> rows = display.rows(next, own);
        int selectedRow = stationTable.getSelectedRow();
        Address selected = selectedRow >= 0 && selectedRow < stations.size()
                ? stations.get(selectedRow).station().address() : null;
        boolean changed = displayUnits != display.units() || !sameVisibleRows(stations, rows);
        displayUnits = display.units();
        stations = rows;
        if (changed) {
            stationModel.fireTableDataChanged();
            if (selected != null) {
                for (int row = 0; row < stations.size(); row++) {
                    if (selected.equals(stations.get(row).station().address())) {
                        stationTable.setRowSelectionInterval(row, row);
                        break;
                    }
                }
            }
        }
    }

    private static boolean sameVisibleRows(List<StationSettings.Row> previous, List<StationSettings.Row> next) {
        if (previous.size() != next.size()) {
            return false;
        }
        for (int index = 0; index < previous.size(); index++) {
            var old = previous.get(index);
            var fresh = next.get(index);
            Station a = old.station();
            Station b = fresh.station();
            if (!a.address().equals(b.address()) || !a.lastHeard().equals(b.lastHeard())
                    || a.stale() != b.stale() || !Objects.equals(a.comment(), b.comment())
                    || !Objects.equals(a.lastPositionAt(), b.lastPositionAt())
                    || !Objects.equals(a.position(), b.position())
                    || !distanceText(old.distance()).equals(distanceText(fresh.distance()))) {
                return false;
            }
        }
        return true;
    }

    private static String distanceText(Double distance) {
        return distance == null ? "" : String.format(Locale.ROOT, "%.1f", distance);
    }

    private void refreshPackets() {
        PacketEvent selected = selectedPacket();
        packetRevision = session.monitor().revision();
        String query = filter.getText();
        packets = session.monitor().snapshot().stream()
                .filter(packet -> session.monitor().matchesObserved(packet, query)).toList();
        packetModel.fireTableDataChanged();
        int row = selected == null ? -1 : packets.indexOf(selected);
        if (row >= 0) {
            monitor.setRowSelectionInterval(row, row);
        }
        scrollToLatest();
    }

    private PacketEvent selectedPacket() {
        int selected = monitor.getSelectedRow();
        return selected < 0 || selected >= packets.size() ? null : packets.get(selected);
    }

    private void scrollToLatest() {
        if (autoScroll.isSelected() && !packets.isEmpty()) {
            monitor.scrollRectToVisible(monitor.getCellRect(packets.size() - 1, 0, true));
        }
    }

    private static JTable table(AbstractTableModel model) {
        var table = new JTable(model);
        var renderer = new DefaultTableCellRenderer();
        renderer.putClientProperty("html.disable", Boolean.TRUE);
        table.setDefaultRenderer(Object.class, renderer);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        return table;
    }

    private final class PacketTable extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final List<String> headings = List.of("Received (local)", "Direction", "Source", "Destination",
                "Path", "Packet", "Type", "Error", "Transport");
        @Override public int getRowCount() { return packets.size(); }
        @Override public int getColumnCount() { return headings.size(); }
        @Override public String getColumnName(int column) { return headings.get(column); }
        @Override public Object getValueAt(int row, int column) {
            PacketEvent event = packets.get(row);
            return switch (column) {
                case 0 -> "TX".equals(session.monitor().direction(event))
                        ? LocalTimeDisplay.readable(event.receivedAt()) : LocalTimeDisplay.format(event.receivedAt());
                case 1 -> session.monitor().direction(event);
                case 2 -> Objects.toString(event.source(), "");
                case 3 -> Objects.toString(event.destination(), "");
                case 4 -> PacketMonitor.path(event);
                case 5 -> PacketMonitor.raw(event);
                case 6 -> session.monitor().classification(event);
                case 7 -> PacketMonitor.error(event);
                default -> session.monitor().protocol(event);
            };
        }
    }

    private final class StationTable extends AbstractTableModel {
        private static final long serialVersionUID = 1L;
        private final List<String> headings = List.of("Symbol", "Station", "Distance", "Last heard (local)", "Last position (local)", "Comment");
        @Override public int getRowCount() { return stations.size(); }
        @Override public int getColumnCount() { return headings.size(); }
        @Override public String getColumnName(int column) { return headings.get(column); }
        @Override public Class<?> getColumnClass(int column) { return column == 0 ? ImageIcon.class : Object.class; }
        @Override public Object getValueAt(int row, int column) {
            var entry = stations.get(row);
            Station station = entry.station();
            return switch (column) {
                case 0 -> station.position() == null ? null : icons.smallIcon(station.position().symbol());
                case 1 -> station.address() + (station.stale() ? " (stale)" : "");
                case 2 -> entry.distance() == null ? "—" : distanceText(entry.distance()) + " " + displayUnits;
                case 3 -> LocalTimeDisplay.format(station.lastHeard());
                case 4 -> LocalTimeDisplay.format(station.lastPositionAt());
                default -> PacketMonitor.displayText(station.comment());
            };
        }
    }
}
