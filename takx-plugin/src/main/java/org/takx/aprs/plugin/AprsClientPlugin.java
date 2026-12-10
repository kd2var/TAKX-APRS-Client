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
        family = "org.takx.aprs", type = "AprsClient", version = "0.8.2",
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
    // All lifecycle and rendering fields are confined to the Swing event thread.
    private PluginSession session;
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
        onDesktop(() -> {
            if (session != null) {
                return;
            }
            session = new PluginSession(data, clock);
            try {
                session.start();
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
        });
    }

    private void render() {
        var stations = session.snapshots();
        var own = currentPosition();
        session.internetTick(own);
        session.beaconTick(own);
        var entities = session.entities();
        markers.sync(session.stationSettings().onMap(stations), session.mapEntities());
        panel.refreshEntities(entities);
        panel.refresh(stations, own);
        messagesPanel.refresh();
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
        Runnable show = () -> {
            if (messagesPanel != null) {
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
            menu.addDevicePopupMenuComponent(item);
            publishMenu = menu;
            publishItem = item;
            publishPoint = selected;
        }
    }

    private void clearPublishMenu() {
        if (publishMenu != null) {
            publishMenu.removeDevicePopupMenuComponent(publishItem);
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
        onDesktop(this::stopOnDesktop);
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
        try {
            if (session != null) {
                session.close();
                session = null;
            }
        } finally {
            clearPublishMenu();
            markers.sync(List.of());
            if (messagesPanel != null) {
                var previous = messagesPanel;
                messagesPanel = null;
                if (messagesPanelRegistered) {
                    messagesPanelRegistered = false;
                    ui.removeComponent(previous);
                }
            }
            if (panel != null) {
                var previous = panel;
                panel = null;
                if (panelRegistered) {
                    panelRegistered = false;
                    ui.removeComponent(previous);
                }
            }
        }
    }

    private static void onDesktop(Runnable action) throws Exception {
        if (EventQueue.isDispatchThread()) {
            action.run();
            return;
        }
        var task = new FutureTask<Void>(action, null);
        EventQueue.invokeLater(task);
        try {
            task.get();
        } catch (InterruptedException failure) {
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
