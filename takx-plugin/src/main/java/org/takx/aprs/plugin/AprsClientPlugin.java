package org.takx.aprs.plugin;

import java.awt.EventQueue;
import gov.takx.api.notification.INotificationService;
import gov.takx.api.notification.Notification;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import javax.swing.Timer;

import gov.tak.api.icons.IIconSetManager;
import org.takx.aprs.core.Ax25Decoder.Address;
import gov.takx.api.mapobject.IMapObjectManager;
import gov.takx.api.mapobject.IMapObject;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import gov.takx.api.plugin.annotations.AppPlugin;
import gov.takx.api.plugin.annotations.PluginDescriptor;
import gov.takx.api.plugin.annotations.PluginSpecification;
import gov.takx.api.plugin.app.AAppPlugin;
import gov.takx.api.plugin.support.SupportedPlatformVersion;
import gov.takx.api.ui.ComponentPosition;
import gov.takx.api.ui.IUISpaceManager;
import gov.takx.platform.ui.ComponentDescriptorBuilder;
import jakarta.inject.Inject;

@AppPlugin(
    spec = @PluginSpecification(
        family = "org.takx.aprs", type = "AprsClient", version = "0.9.0",
        iconPath = "aprs/table0/symbol_29.png", minimumSupportedVersion = SupportedPlatformVersion.V5_8
    ),
    descriptor = @PluginDescriptor(name = "APRS Client", description = "APRS client for TAK-X providing station tracking, two-way messaging, position beaconing, object management, and raw packet monitoring.")
)
public class AprsClientPlugin extends AAppPlugin {
    private final IUISpaceManager ui;
    private final StationMarkers markers;
    private final IMapObjectManager mapObjects;
    private final IIconSetManager iconSets;
    private final AprsIcons icons = new AprsIcons();
    private final Path data;
    private final Clock clock;
    // Only the session identity crosses threads to initiate cancellation before EDT cleanup.
    private final java.util.concurrent.atomic.AtomicLong stopGeneration = new java.util.concurrent.atomic.AtomicLong();
    private volatile PluginSession session;
    private static final System.Logger LOG = System.getLogger(AprsClientPlugin.class.getName());
    private java.util.concurrent.CompletableFuture<Void> previousStop =
            java.util.concurrent.CompletableFuture.completedFuture(null);
    private AprsPanel panel;
    private AprsMessagesPanel messagesPanel;
    private Timer refresh;
    private IMapObject publishPoint;
    private gov.takx.api.ui.IDeviceMenuSpaceManager publishMenu;
    private javax.swing.JMenuItem publishItem;
    private boolean panelRegistered;
    private INotificationService nativeNotifications;
    private boolean messagesPanelRegistered;

    @Inject
    public AprsClientPlugin(IUISpaceManager ui, IMapObjectManager mapObjects, IIconSetManager iconSets,
                            gov.takx.api.configuration.IProgramEnvironment environment, INotificationService nativeNotifications) {
        this(ui, mapObjects, iconSets,
                Path.of(System.getProperty("takx.aprs.dataDir",
                        Path.of(System.getProperty("user.home"), ".takx-aprs-client").toString())),
                Clock.systemUTC());
        this.nativeNotifications = nativeNotifications;
        LocalTimeDisplay.useHostLocalZone(environment.getLocalTimeZone());
    }

    AprsClientPlugin(IUISpaceManager ui, IMapObjectManager mapObjects, IIconSetManager iconSets,
                     Path data, Clock clock) {
        this.ui = ui;
        this.data = data;
        this.clock = clock;
        this.mapObjects = mapObjects;
        this.iconSets = iconSets;
        markers = new StationMarkers(mapObjects, iconSets, icons);
    }

    @Override
    public void start() throws Exception {
        long generation = stopGeneration.get();
        var opened = new java.util.concurrent.atomic.AtomicReference<PluginSession>();
        onDesktop(() -> {
            if (stopGeneration.get() != generation) return;
            if (session != null) {
                if (!session.active()) throw new IllegalStateException("APRS shutdown in progress");
                return;
            }
            if (!previousStop.isDone() || previousStop.isCompletedExceptionally())
                throw new IllegalStateException("Previous APRS shutdown incomplete");
            session = new PluginSession(data, clock);
            opened.set(session);
            try {
                session.start();
                if (stopGeneration.get() != generation || !session.active()) {
                    stopOnDesktop();
                    return;
                }
                panel = new AprsPanel(session, icons, markers::center, markers::distanceMiles, this::currentPosition);
                AprsPanel current = panel;
                panel.setEntityCenterAction(markers::center);
                panel.addObjectActions(() -> createObject(current, selectedPoint()),
                        () -> selectedMarkerPosition(selectedPoint()));
                panel.setStationMessageAction(this::openMessage);
                markers.setStationMessageAction(this::openMessage);
                markers.setStationInfoAction(address -> {
                    Runnable open = () -> {
                        if (panel == current) {
                            current.openStation(address);
                            ui.showComponent(current);
                        }
                    };
                    if (EventQueue.isDispatchThread()) {
                        open.run();
                    } else {
                        EventQueue.invokeLater(open);
                    }
                });
                markers.setEntityInfoAction(address -> EventQueue.invokeLater(() -> {
                    if (panel == current) {
                        current.openEntity(address);
                        ui.showComponent(current);
                    }
                }));
                var descriptor = new ComponentDescriptorBuilder(panel, "APRS Client")
                        .setIcon(AprsIcons.pluginIcon()).setTooltipText("APRS stations, packets and connection")
                        .setComponentPosition(ComponentPosition.RIGHT).setToolbarButtonVisible(true).build();
                ui.addComponent(descriptor, panel);
                panelRegistered = true;
                messagesPanel = new AprsMessagesPanel(session, () -> {
                    current.showStationList();
                    ui.showComponent(current);
                });
                var messagesDescriptor = new ComponentDescriptorBuilder(messagesPanel, "APRS Messages")
                        .setIcon(AprsIcons.pluginIcon()).setTooltipText("APRS messages via the selected RF transport")
                        .setComponentPosition(ComponentPosition.RIGHT).setToolbarButtonVisible(true)
                        .setExternalizable(false).build();
                ui.addComponent(messagesDescriptor, messagesPanel);
                messagesPanelRegistered = true;
                panel.setOpenMessagesAction(() -> ui.showComponent(messagesPanel));
                render();
                refresh = new Timer(500, event -> render());
                refresh.start();
            } catch (RuntimeException | Error failure) {
                try {
                    stopOnDesktop();
                } catch (RuntimeException | Error cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }, () -> {
            if (session != null && session == opened.get()) stopOnDesktop();
        });
    }

    private List<org.takx.aprs.station.StationRepository.Station> mappedStations;
    private List<EntityStore.Entity> mappedEntities;
    private StationSettings mappedSettings;
    private long lastSync;

    static boolean presenting(javax.swing.JComponent component) {
        if (!component.isShowing()) return false;
        var window = javax.swing.SwingUtilities.getWindowAncestor(component);
        return !(window instanceof java.awt.Frame frame)
                || (frame.getExtendedState() & java.awt.Frame.ICONIFIED) == 0;
    }

    private void render() {
        if (session == null || !session.active()) return;
        var stations = session.snapshots();
        var own = currentPosition();
        session.internetTick(own);
        session.beaconTick(own);
        var entities = session.mapEntities();
        var settings = session.stationSettings();
        long now = System.nanoTime();
        // Periodically recheck ownership even when the host alone removed a marker.
        if (stations != mappedStations || entities != mappedEntities || settings != mappedSettings
                || now - lastSync >= java.util.concurrent.TimeUnit.SECONDS.toNanos(5)) {
            markers.sync(settings.onMap(stations), entities);
            mappedStations = stations;
            mappedEntities = entities;
            mappedSettings = settings;
            lastSync = now;
        }
        if (presenting(panel)) {
            panel.refreshEntities(session.entities());
            panel.refresh(stations, own);
        }
        if (presenting(messagesPanel)) messagesPanel.refresh();
        if (nativeNotifications != null) {
            session.notifications.showPending(alert -> nativeNotifications.show(
                    new Notification(alert.preview(), Notification.Type.Info, false)));
        }
        session.notifications.activateDesktopActions(this::openDesktopNotification);
        syncPublishMenu(selectedPoint());
    }

    private void openDesktopNotification(AprsNotifications.Alert alert) {
        boolean bulletin = alert.category() == AprsNotifications.Category.BULLETIN;
        var dock = bulletin ? panel : messagesPanel;
        if (bulletin ? !panel.openBulletin(alert) : !messagesPanel.openReceived(alert)) return;
        ui.showComponent(dock);
        var window = javax.swing.SwingUtilities.getWindowAncestor(dock);
        if (window instanceof java.awt.Frame frame
                && (frame.getExtendedState() & java.awt.Frame.ICONIFIED) != 0) {
            frame.setExtendedState(frame.getExtendedState() & ~java.awt.Frame.ICONIFIED);
        }
        if (window != null) window.toFront();
    }

    private void openMessage(Address address) {
        var owner = session;
        Runnable show = () -> {
            if (owner != null && owner.active() && owner == session && messagesPanel != null) {
                messagesPanel.openConversation(address);
                ui.showComponent(messagesPanel);
            }
        };
        if (EventQueue.isDispatchThread()) {
            show.run();
        } else {
            EventQueue.invokeLater(show);
        }
    }

    private IMapObject selectedPoint() {
        return mapObjects == null ? null : mapObjects.getSelectedMapObject();
    }

    void syncPublishMenu(IMapObject selected) {
        if (selected == publishPoint) {
            return;
        }
        clearPublishMenu();
        if (selected == null || isAprsPoint(selected) || selected.getLocation() == null
                || !selected.getLocation().isValid()) {
            return;
        }
        var controller = selected.getController();
        var menu = controller == null ? null : controller.getMenuSpaceManager();
        if (menu != null) {
            var item = new javax.swing.JMenuItem("Publish as APRS Object");
            item.addActionListener(event -> {
                if (panel != null && publishPoint == selected) {
                    createObject(panel, selected);
                }
            });
            try {
                menu.addDevicePopupMenuComponent(item);
            } catch (RuntimeException failure) {
                for (var listener : item.getActionListeners()) item.removeActionListener(listener);
                throw failure;
            }
            publishMenu = menu;
            publishItem = item;
            publishPoint = selected;
        }
    }

    private void clearPublishMenu() {
        if (publishMenu != null) {
            for (var listener : publishItem.getActionListeners()) publishItem.removeActionListener(listener);
            cleanup(() -> publishMenu.removeDevicePopupMenuComponent(publishItem));
            publishMenu = null;
            publishItem = null;
        }
        publishPoint = null;
    }

    private static boolean isAprsPoint(IMapObject point) {
        String uid = point.getUid();
        return uid != null && uid.startsWith("takx.aprs.");
    }

    private void createObject(AprsPanel current, IMapObject selected) {
        try {
            var position = selectedMarkerPosition(selected);
            ObjectEditor.publish(current, session, position, pointDropperSymbol(selected, iconSets),
                    selected.getName(), selected.getDescription());
        } catch (IllegalArgumentException failure) {
            javax.swing.JOptionPane.showMessageDialog(current, failure.getMessage());
        }
    }

    static org.takx.aprs.core.AprsDecoder.Symbol pointDropperSymbol(IMapObject marker, IIconSetManager iconSets) {
        String path = marker.getMetaString("IconsetPath", "");
        if (path != null && !path.isBlank()) {
            try {
                var uri = java.net.URI.create(path);
                var symbol = lookupAprsSymbol(uri, iconSets);
                if (symbol != null) {
                    return symbol;
                }
                if (iconSets != null && !"iconset".equals(uri.getScheme())) {
                    symbol = AprsIcons.pointDropperSymbol(iconSets.getIconFromPath(path));
                    if (symbol != null) {
                        return symbol;
                    }
                }
            } catch (IllegalArgumentException invalid) {
                // Some imported points retain a display URI even when their selection metadata is stale.
            }
        }
        var symbol = lookupAprsSymbol(marker.getIconImageURI(), iconSets);
        if (symbol != null) {
            return symbol;
        }
        symbol = lookupAprsSymbol(marker.getDefaultIconURI(), iconSets);
        return symbol != null ? symbol : AprsIcons.imageSymbol(marker.getIconImage());
    }

    private static org.takx.aprs.core.AprsDecoder.Symbol lookupAprsSymbol(java.net.URI uri, IIconSetManager iconSets) {
        if (uri == null || !"iconset".equals(uri.getScheme())) {
            return null;
        }
        var symbol = iconSets == null ? null : AprsIcons.pointDropperSymbol(iconSets.getIcon(uri));
        return symbol == null ? AprsIcons.uriSymbol(uri) : symbol;
    }

    static Coordinates selectedMarkerPosition(IMapObject selected) {
        if (selected == null || isAprsPoint(selected)) {
            throw new IllegalArgumentException("Select a positioned TAK marker on the map.");
        }
        var point = selected.getLocation();
        if (point == null || !point.isValid()) {
            throw new IllegalArgumentException("The selected TAK marker has no valid position.");
        }
        return new Coordinates(point.getLatitude(), point.getLongitude());
    }

    private org.takx.aprs.core.PositionBeacon.Coordinates currentPosition() {
        var own = mapObjects == null ? null : mapObjects.getSelfMarker();
        var point = own == null ? null : own.getPoint();
        if (point == null || !point.isValid()) {
            return null;
        }
        double latitude = point.getLatitude();
        double longitude = point.getLongitude();
        if (!(Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180)) {
            return null;
        }
        return new org.takx.aprs.core.PositionBeacon.Coordinates(latitude, longitude);
    }

    @Override
    public void stop() throws Exception {
        stopGeneration.incrementAndGet();
        var retiring = session;
        if (retiring != null) retiring.stopAsync();
        onDesktop(() -> {
            if (session == retiring) stopOnDesktop();
        }, null);
        if (retiring != null) retiring.close();
    }

    @Override
    public void shutdown() throws Exception {
        stop();
    }

    private void stopOnDesktop() {
        if (refresh != null) {
            refresh.stop();
            refresh = null;
        }
        if (session != null) {
            previousStop = session.stopAsync();
            session = null;
        }
        mappedStations = null;
        mappedEntities = null;
        mappedSettings = null;
        markers.clearActions();
        clearPublishMenu();
        cleanup(() -> markers.sync(List.of()));
        // One final retry for a transient host failure, with no queued work after stop.
        cleanup(() -> markers.sync(List.of()));
        var oldMessages = messagesPanel;
        messagesPanel = null;
        if (messagesPanelRegistered) {
            messagesPanelRegistered = false;
            cleanup(() -> ui.removeComponent(oldMessages));
        }
        var oldPanel = panel;
        panel = null;
        if (oldPanel != null) cleanup(oldPanel::dispose);
        if (panelRegistered) {
            panelRegistered = false;
            cleanup(() -> ui.removeComponent(oldPanel));
        }
    }

    private static void cleanup(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "APRS desktop cleanup failed", failure);
        }
    }

    private static void onDesktop(Runnable action, Runnable rollback) throws Exception {
        onDesktop(action, rollback, 5000);
    }

    static void onDesktop(Runnable action, Runnable rollback, long timeoutMillis) throws Exception {
        if (EventQueue.isDispatchThread()) {
            action.run();
            return;
        }
        var task = new FutureTask<Void>(action, null);
        EventQueue.invokeLater(task);
        try {
            task.get(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException timeout) {
            if (rollback != null) {
                task.cancel(false);
                EventQueue.invokeLater(rollback);
            }
            LOG.log(System.Logger.Level.WARNING, "APRS desktop lifecycle timed out", timeout);
            throw timeout;
        } catch (InterruptedException failure) {
            if (rollback != null) {
                task.cancel(false);
                EventQueue.invokeLater(rollback);
            }
            Thread.currentThread().interrupt();
            throw failure;
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw (Error) failure.getCause();
        }
    }
}
