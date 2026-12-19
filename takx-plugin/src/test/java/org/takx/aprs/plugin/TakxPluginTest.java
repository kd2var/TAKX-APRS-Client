package org.takx.aprs.plugin;

import java.awt.Component;
import java.awt.Container;
import java.awt.EventQueue;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import gov.tak.api.icons.IIconSetManager;
import gov.takx.api.mapobject.IMapObject;
import gov.takx.api.mapobject.IMapObjectManager;
import gov.takx.api.mapobject.IMapObjectController;
import gov.takx.api.ui.IDeviceMenuSpaceManager;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JTextField;
import javax.swing.JTextArea;
import javax.swing.JTable;
import gov.takx.api.mapobject.MapObjectOption;
import gov.takx.api.mapobject.MapObjectSpec;
import gov.takx.api.messages.IMapEntity;
import gov.takx.api.plugin.annotations.AppPlugin;
import gov.takx.api.plugin.app.IAppPluginManager.AutoStartMode;
import gov.takx.api.plugin.synthetic.ISyntheticPluginDefinition;
import gov.takx.api.ui.IUISpaceManager;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.*;

public class TakxPluginTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void usesHostControlledStartupUnderTheExistingIdentity() {
        var app = AprsClientPlugin.class.getAnnotation(AppPlugin.class);
        assertEquals(AutoStartMode.none, app.autoStartMode());
        assertEquals("org.takx.aprs", app.spec().family());
        assertEquals("AprsClient", app.spec().type());
        assertEquals("0.9.0", app.spec().version());
    }

    @Test
    public void appliesBeaconFieldsAndRestoresThemInANewPanelAndSession() throws Exception {
        var data = folder.getRoot().toPath();
        var clock = Clock.fixed(START, ZoneOffset.UTC);
        try (var session = new PluginSession(data, clock)) {
            session.start();
            EventQueue.invokeAndWait(() -> {
                var panel = new BeaconPanel(session, new AprsIcons(), () -> null);
                assertEquals("APZTKX", field(panel, "Destination").getText());
                assertEquals("WIDE1-1,WIDE2-1", field(panel, "Digipeater path").getText());
                field(panel, "Destination").setText("APZ042");
                field(panel, "Digipeater path").setText("WIDE2-2");
                field(panel, "Comment (43 ASCII characters)").setText("Custom beacon");
                var apply = component(panel, JButton.class, button -> button.getText().equals("Apply settings"));
                assertNotNull(apply);
                apply.doClick(0);
                assertEquals("APZ042", session.beaconSettings().destination());
            });
        }
        try (var session = new PluginSession(data, clock)) {
            session.start();
            EventQueue.invokeAndWait(() -> {
                var panel = new BeaconPanel(session, new AprsIcons(), () -> null);
                assertEquals("APZ042", field(panel, "Destination").getText());
                assertEquals("WIDE2-2", field(panel, "Digipeater path").getText());
                assertEquals("Custom beacon", field(panel, "Comment (43 ASCII characters)").getText());
            });
        }
    }

    @Test
    public void unitSelectionImmediatelyRefreshesMotionAndPreservesWeatherUnits() throws Exception {
        var clock = Clock.fixed(START, ZoneOffset.UTC);
        try (var session = new PluginSession(folder.getRoot().toPath(), clock)) {
            session.start();
            var position = packet(START, "!4903.50N/07201.75W>090/010");
            session.receive(1, position);
            session.receive(1, packet(START, "_01010000c220s005g010t032"));
            EventQueue.invokeAndWait(() -> {
                var panel = new AprsPanel(session, new AprsIcons(), station -> false, station -> null);
                panel.openStation(position.source());
                assertTrue(panel.stationInfoText().contains("Speed: 11.5 mph"));
                var selector = component(panel, JComboBox.class,
                        box -> box.getItemAt(0) == StationSettings.Units.MILES);
                assertNotNull(selector);
                selector.setSelectedItem(StationSettings.Units.KILOMETERS);
                assertTrue(panel.stationInfoText().contains("Speed: 18.5 km/h"));
                assertTrue(panel.stationInfoText().contains("Wind speed: 5.0 mph"));
                assertTrue(panel.stationInfoText().contains("Wind gust: 10 mph"));
                assertEquals(10.0, session.findStation(position.source()).motion().speedKnots(), 0.0);
            });
        }
    }

    @Test
    public void startStopAndShutdownManagePanelOnTheDesktopThread() throws Exception {
        var clock = Clock.fixed(START, ZoneOffset.UTC);
        var history = new MessageService(folder.getRoot().toPath().resolve("messages.bin"), clock);
        var route = new BeaconSettings("N1OWN", 15, false, 600, '/', '>', null, "", "APZTKX", "").content();
        history.receiveInternet(Phase4DataTest.packet(START, ":N1OWN-15 :Unread on startup"), route);
        var add = new AtomicInteger();
        var remove = new AtomicInteger();
        var panels = new java.util.HashSet<>();
        var ui = proxy(IUISpaceManager.class, (mock, method, values) -> {
            assertTrue(EventQueue.isDispatchThread());
            return switch (method.getName()) {
                case "addComponent" -> {
                    var descriptor = (gov.takx.platform.ui.ComponentDescriptor) values[0];
                    assertEquals(AprsIcons.pluginIcon(), descriptor.getIconUrl());
                    assertTrue(descriptor.isToolbarButtonVisible());
                    assertTrue(panels.add(values[1]));
                    add.incrementAndGet();
                    yield null;
                }
                case "removeComponent" -> {
                    assertTrue(panels.remove(values[0]));
                    remove.incrementAndGet();
                    yield null;
                }
                default -> throw new AssertionError(method);
            };
        });
        var plugin = new AprsClientPlugin(ui, null, null, folder.getRoot().toPath(), Clock.fixed(START, ZoneOffset.UTC));
        try {
            plugin.start();
            plugin.start();
            assertEquals(2, add.get());
            plugin.stop();
            plugin.stop();
            assertEquals(2, remove.get());
            plugin.start();
            assertEquals(4, add.get());
        } finally {
            plugin.shutdown();
        }
        assertEquals(4, remove.get());
        assertTrue(panels.isEmpty());
    }

    @Test
    public void hiddenPanelSkipsRenderingUntilRefreshedWhileBackgroundReceptionContinues() throws Exception {
        var ui = proxy(IUISpaceManager.class, (mock, method, args) -> null);
        var plugin = new AprsClientPlugin(ui, null, null, folder.getRoot().toPath(), Clock.fixed(START, ZoneOffset.UTC));
        plugin.start();
        try {
            var field = AprsClientPlugin.class.getDeclaredField("session");
            field.setAccessible(true);
            var session = (PluginSession) field.get(plugin);
            session.receive(1, packet(START, ">Hidden"));
            var panelField = AprsClientPlugin.class.getDeclaredField("panel");
            panelField.setAccessible(true);
            var panel = (AprsPanel) panelField.get(plugin);
            var render = AprsClientPlugin.class.getDeclaredMethod("render");
            render.setAccessible(true);
            var revision = AprsPanel.class.getDeclaredField("packetRevision");
            revision.setAccessible(true);
            EventQueue.invokeAndWait(() -> {
                try {
                    assertFalse(AprsClientPlugin.presenting(panel));
                    render.invoke(plugin);
                    assertEquals(-1, revision.getLong(panel));
                    assertEquals(1, session.monitor().revision());
                    panel.refresh(session.snapshots());
                    assertEquals(1, revision.getLong(panel));
                } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
            });
        } finally {
            plugin.stop();
        }
    }

    @Test
    public void failedSecondRegistrationReleasesActionsAndFirstPanel() throws Exception {
        var added = new AtomicInteger();
        var removed = new AtomicInteger();
        var ui = proxy(IUISpaceManager.class, (mock, method, args) -> {
            if (method.getName().equals("addComponent") && added.incrementAndGet() == 2)
                throw new IllegalStateException("simulated startup failure");
            if (method.getName().equals("removeComponent")) removed.incrementAndGet();
            return null;
        });
        var plugin = new AprsClientPlugin(ui, null, null, folder.getRoot().toPath(), Clock.fixed(START, ZoneOffset.UTC));
        assertThrows(IllegalStateException.class, plugin::start);
        assertEquals(1, removed.get());
        var field = AprsClientPlugin.class.getDeclaredField("markers");
        field.setAccessible(true);
        for (String name : List.of("stationInfo", "stationMessage", "entityInfo")) {
            var action = StationMarkers.class.getDeclaredField(name);
            action.setAccessible(true);
            assertNull(action.get(field.get(plugin)));
        }
        var stop = AprsClientPlugin.class.getDeclaredField("previousStop");
        stop.setAccessible(true);
        ((java.util.concurrent.CompletableFuture<?>) stop.get(plugin)).get(5, java.util.concurrent.TimeUnit.SECONDS);
        plugin.start();
        plugin.stop();
        assertEquals(3, removed.get());
    }

    @Test
    public void queuedCallbackCannotUpdateDisposedSession() throws Exception {
        var session = new PluginSession(folder.getRoot().toPath(), Clock.fixed(START, ZoneOffset.UTC));
        session.start();
        var calls = new AtomicInteger();
        EventQueue.invokeAndWait(() -> {
            session.later(calls::incrementAndGet);
            session.close();
        });
        EventQueue.invokeAndWait(() -> {});
        session.stopAsync().get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(0, calls.get());
        assertTrue(session.broadcastAction(() -> "late").isCompletedExceptionally());
    }

    @Test
    public void createsUpdatesAndRemovesTheSameTransientAprsMarker() throws Exception {
        var created = new AtomicInteger();
        var moved = new AtomicInteger();
        var deleted = new AtomicInteger();
        var iconsApplied = new AtomicInteger();
        var lastDescription = new AtomicReference<String>();
        var active = new AtomicReference<IMapObject>();
        var activeSpec = new AtomicReference<MapObjectSpec>();
        var failRemoval = new java.util.concurrent.atomic.AtomicBoolean();
        var menuItems = new java.util.LinkedHashMap<String, JMenuItem>();
        var messageDestination = new AtomicReference<org.takx.aprs.core.Ax25Decoder.Address>();
        var menus = proxy(IDeviceMenuSpaceManager.class, (mock, method, args) -> {
            switch (method.getName()) {
                case "addDevicePopupMenuComponent" -> {
                    var item = (JMenuItem) args[0];
                    assertNull(menuItems.put(item.getText(), item));
                }
                case "removeDevicePopupMenuComponent" -> {
                    var item = (JMenuItem) args[0];
                    if (failRemoval.getAndSet(false)) throw new IllegalStateException("simulated menu outage");
                    assertSame(item, menuItems.remove(item.getText()));
                }
                default -> throw new AssertionError(method);
            }
            return null;
        });
        var controller = proxy(IMapObjectController.class, (mock, method, args) -> {
            assertEquals("getMenuSpaceManager", method.getName());
            return menus;
        });
        var entity = proxy(IMapEntity.class, (mock, method, args) -> switch (method.getName()) {
            case "getFamily" -> "family";
            case "getType" -> "type";
            default -> throw new AssertionError(method);
        });
        var definition = proxy(ISyntheticPluginDefinition.class, (mock, method, args) -> switch (method.getName()) {
            case "getFamily" -> "family";
            case "getType" -> "type";
            default -> throw new AssertionError(method);
        });
        var iconSets = proxy(IIconSetManager.class, (mock, method, args) -> definition);
        var manager = proxy(IMapObjectManager.class, (mock, method, args) -> switch (method.getName()) {
            case "getOrCreateMapEntity" -> entity;
            case "getMapObjects" -> active.get() == null ? List.of() : List.of(active.get());
            case "getMapObject" -> active.get();
            case "deleteMapObject" -> {
                assertSame(active.getAndSet(null), args[0]);
                deleted.incrementAndGet();
                yield null;
            }
            case "getOrCreateMapObject" -> {
                var spec = (MapObjectSpec) args[0];
                assertTrue(spec.mapObjectOptions().hasOption(MapObjectOption.NoPersistence));
                if (spec.uid().startsWith("takx.aprs.station.")) {
                    assertEquals("takx.aprs.station.N0CALL-9", spec.uid());
                    assertEquals("N0CALL-9", spec.name());
                } else {
                    assertTrue(spec.uid().startsWith("takx.aprs.object."));
                    assertEquals("LEADER (Object)", spec.name());
                }
                activeSpec.set(spec);
                var object = proxy(IMapObject.class, (map, call, values) -> switch (call.getName()) {
                    case "getKey" -> spec.getKey();
                    case "getUid" -> spec.uid();
                    case "getController" -> controller;
                    case "setExternalIconImage" -> {
                        assertNotNull(values[0]);
                        iconsApplied.incrementAndGet();
                        yield null;
                    }
                    case "setLocation" -> {
                        assertEquals(START.plusSeconds(1).toEpochMilli(), values[1]);
                        moved.incrementAndGet();
                        yield true;
                    }
                    case "setDescription" -> {
                        lastDescription.set((String) values[0]);
                        yield null;
                    }
                    default -> throw new AssertionError(call);
                });
                spec.initializer().accept(object);
                active.set(object);
                created.incrementAndGet();
                yield object;
            }
            default -> throw new AssertionError(method);
        });
        var injected = MapObjectSpec.Builder.class.getDeclaredField("mapObjectManager");
        injected.setAccessible(true);
        var markers = new StationMarkers(manager, iconSets, new AprsIcons(), (family, type, uid) -> {
            var builder = MapObjectSpec.builder(family, type, uid);
            try {
                // Emulate the host's injection for the real MapObjectSpec builder.
                injected.set(builder, manager);
                return builder;
            } catch (IllegalAccessException failure) {
                throw new AssertionError(failure);
            }
        });
        var stations = repositoryAt(START.plusSeconds(10));
        stations.accept(packet(START, "!4903.50N/07201.75W>First"));
        var data = folder.getRoot().toPath();
        new StationStore(data.resolve("stations.bin")).save(stations);
        try (var session = new PluginSession(data, Clock.fixed(START.plusSeconds(10), ZoneOffset.UTC))) {
            session.start();
            var panel = new AprsPanel(session, new AprsIcons(), station -> false, station -> null);
            panel.refresh(session.snapshots());
            markers.setStationInfoAction(panel::openStation);
            markers.setStationMessageAction(messageDestination::set);
            markers.sync(stations.snapshots(true));
            markers.sync(stations.snapshots(true));
            assertNotNull(activeSpec.get());
            assertEquals(1, created.get());
            assertNotNull(menuItems.get("APRS Info"));
            menuItems.get("APRS Message").doClick(0);
            assertEquals("N0CALL-9", messageDestination.get().toString());

            panel.openStationRow(0);
            String initial = panel.stationInfoText();
            assertTrue(initial.contains("APRS comment: First"));
            menuItems.get("APRS Info").doClick(0);
            assertEquals(initial, panel.stationInfoText());

            var movement = packet(START.plusSeconds(1), "!4904.50NA07201.75W#Moved");
            var status = packet(START.plusSeconds(2), ">Still here");
            stations.accept(movement);
            session.receive(1, movement);
            markers.sync(stations.snapshots(true));
            stations.accept(status);
            session.receive(1, status);
            markers.sync(stations.snapshots(true));
            menuItems.get("APRS Info").doClick(0);
            assertTrue(panel.stationInfoText().contains("APRS comment: Still here"));
            assertTrue(panel.stationInfoText().contains("Overlay: A"));
            assertEquals(1, session.snapshots().size());
            assertEquals(1, created.get());
            assertEquals(1, moved.get());
            assertEquals(2, iconsApplied.get());
            assertTrue(lastDescription.get().contains("Still here"));
            failRemoval.set(true);
            markers.sync(List.of());
            assertNull(active.get());
            assertEquals(1, menuItems.size());
            assertEquals(0, menuItems.get("APRS Info").getActionListeners().length);
            markers.sync(List.of());
            assertTrue(menuItems.isEmpty());

            var entityStore = new EntityStore(data.resolve("entities.bin"),
                    Clock.fixed(START.plusSeconds(10), ZoneOffset.UTC));
            var entityInfo = new AtomicReference<EntityStore.Key>();
            markers.setEntityInfoAction(entityInfo::set);
            entityStore.accept(packet(START, ";LEADER   *010000z4903.50N/07201.75W>Aid"));
            markers.sync(List.of(), entityStore.active());
            menuItems.get("APRS Info").doClick(0);
            var uid = activeSpec.get().uid();
            assertEquals("LEADER", entityInfo.get().name());
            entityStore.accept(packet(START.plusSeconds(1), ";LEADER   *010001z4904.50N707201.75W#Moving"));
            markers.sync(List.of(), entityStore.active());
            markers.sync(List.of(), entityStore.active());
            assertEquals(uid, activeSpec.get().uid());
            assertEquals(2, created.get());
            assertEquals(2, moved.get());
            entityStore.accept(packet(START.plusSeconds(2), ";LEADER   _010002z4904.50N707201.75W#"));
            markers.sync(List.of(), entityStore.active());
        }
        assertTrue(menuItems.isEmpty());
        assertEquals(2, deleted.get());
        assertNull(active.get());
    }

    @Test
    public void selectedTakMarkerContributesCoordinatesOnlyAndRequiresExplicitPublication() throws Exception {
        var marker = proxy(IMapObject.class, (mock, method, args) -> switch (method.getName()) {
            case "getUid" -> "native-tak-uid";
            case "getLocation" -> new gov.tak.api.maps.coords.GeoPoint(12.5, -52.5);
            default -> throw new AssertionError(method);
        });
        var point = AprsClientPlugin.selectedMarkerPosition(marker);
        assertEquals(12.5, point.latitude(), 0);
        assertEquals(-52.5, point.longitude(), 0);
        var data = folder.getRoot().toPath();
        new BeaconSettings("N1OWN", 15, false, 600, '/', '-', null, "", "APZTKX", "")
                .save(data.resolve("beacon.properties"));
        try (var session = new PluginSession(data, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            var object = session.objectPacket("LEADER", point, session.beaconSettings().symbol(), "Selected");
            assertEquals("N1OWN-15", object.route().source().toString());
            assertEquals("LEADER", object.name());
            assertTrue(session.publishedObjects().isEmpty());
            assertThrows(IllegalStateException.class,
                    () -> session.submitObject(object, PluginSession.ObjectAction.CREATE));
            assertTrue(session.publishedObjects().isEmpty());
        }
    }

    @Test
    public void stationSelectionAndNewAddressOpenAnAprsOnlyComposer() throws Exception {
        var data = folder.getRoot().toPath();
        new BeaconSettings("N1OWN", 15, false, 600, '/', '-', null, "", "APZTKX", "")
                .save(data.resolve("beacon.properties"));
        try (var session = new PluginSession(data, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            session.receive(1, packet(START, "!4903.50N/07201.75W>Station"));
            EventQueue.invokeAndWait(() -> {
                var stations = new AprsPanel(session, new AprsIcons(), station -> false, station -> null);
                var messages = new AprsMessagesPanel(session, stations::showStationList);
                stations.setStationMessageAction(messages::openConversation);
                stations.refresh(session.snapshots());
                var table = component(stations, JTable.class, candidate -> candidate.getRowCount() == 1);
                assertNotNull(table);
                table.setRowSelectionInterval(0, 0);
                var stationMessage = component(stations, JButton.class,
                        candidate -> candidate.getText().equals("APRS Message") && candidate.isEnabled());
                assertNotNull(stationMessage);
                stationMessage.doClick(0);
                stations.openStationRow(0);
                assertTrue(stations.stationInfoText().contains("APRS comment: Station"));
                var destinations = component(messages, JComboBox.class, candidate -> true);
                assertEquals("N0CALL-9", destinations.getSelectedItem().toString());
                assertTrue(session.messages().history().isEmpty());

                var newMessage = component(messages, JButton.class, candidate -> candidate.getText().equals("New APRS Message"));
                assertNotNull(newMessage);
                assertThrows(IllegalArgumentException.class, () -> messages.openManualConversation("WXBOT-16"));
                messages.openManualConversation("wxbot");
                assertEquals("WXBOT", destinations.getSelectedItem().toString());
                assertEquals(1, session.snapshots().size());
                var compose = component(messages, JTextField.class, candidate -> true);
                compose.setText("APRS only");
                var send = component(messages, JButton.class, candidate -> candidate.getText().equals("Send APRS Message"));
                assertNotNull(send);
                send.doClick(0);
                var history = component(messages, JTextArea.class, candidate -> true);
                assertTrue(history.getText().contains("APRS outgoing"));
                assertTrue(history.getText().contains("N1OWN-15 → WXBOT"));
                assertTrue(history.getText().contains("APRS only"));
                assertEquals(1, session.messages().history().size());
            });
        }
        try (var restarted = new PluginSession(data, Clock.fixed(START, ZoneOffset.UTC))) {
            restarted.start();
            assertEquals("WXBOT", restarted.messages().history().get(0).peer().toString());
        }
    }

    @Test
    public void symbolPickerIncludesAllArtworkAndEncodesAnExplicitChoice() throws Exception {
        EventQueue.invokeAndWait(() -> {
            var picker = new AprsSymbolPicker(new AprsIcons(), null);
            assertThrows(IllegalArgumentException.class, picker::symbol);
            for (int table = 0; table < 2; table++) {
                for (int index = 0; index < 96; index++) {
                    assertNotNull(AprsIcons.original(table, index));
                }
            }
            var primary = component(picker, javax.swing.JToggleButton.class,
                    tile -> "APRS />".equals(tile.getToolTipText()));
            assertNotNull(primary);
            primary.doClick(0);
            assertEquals('/', picker.symbol().table());
            assertEquals('>', picker.symbol().code());
            var alternate = component(picker, javax.swing.JToggleButton.class,
                    tile -> "APRS \\#".equals(tile.getToolTipText()));
            assertNotNull(alternate);
            alternate.doClick(0);
            var overlay = component(picker, JComboBox.class, combo -> combo.getItemCount() == 37);
            assertNotNull(overlay);
            overlay.setSelectedItem("7");
            assertEquals('\\', picker.symbol().table());
            assertEquals('#', picker.symbol().code());
            assertEquals('7', picker.symbol().wireTable());
            var content = new org.takx.aprs.core.PositionBeacon.Content(
                    new org.takx.aprs.core.Ax25Decoder.Address("N0CALL", 9),
                    new org.takx.aprs.core.Ax25Decoder.Address("APZTKX", 0), List.of(), picker.symbol(), "");
            var packet = new org.takx.aprs.core.ObjectPacket("TEST", content,
                    new org.takx.aprs.core.PositionBeacon.Coordinates(50, -70));
            assertEquals(";TEST     *010000z5000.00N707000.00W#", packet.information(START, true));
        });
    }

    @Test
    public void pointDropperUsesOnlyRecognizedAprsArtworkForTheWireSymbol() {
        var aprsIcon = proxy(gov.tak.api.icons.IUserIcon.class, (mock, method, args) -> switch (method.getName()) {
            case "getIconsetUid" -> "f392c210-fb7c-45aa-adf1-b85b9917adf4";
            case "getFileName" -> "table1_symbol_02.png";
            default -> throw new AssertionError(method);
        });
        assertEquals(new org.takx.aprs.core.AprsDecoder.Symbol('\\', '#', null, '\\'),
                AprsIcons.pointDropperSymbol(aprsIcon));
        var otherIcon = proxy(gov.tak.api.icons.IUserIcon.class, (mock, method, args) -> "other");
        assertNull(AprsIcons.pointDropperSymbol(otherIcon));
    }

    @Test
    public void messageActionsCancelRetryAndDeleteOnlyTheSelectedAprsMessage() throws Exception {
        var data = folder.getRoot().toPath();
        new BeaconSettings("N1OWN", 15, false, 600, '/', '-', null, "", "APZTKX", "")
                .save(data.resolve("beacon.properties"));
        try (var session = new PluginSession(data, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            var peer = org.takx.aprs.core.AprsMessage.stationAddress("N0CALL-9");
            session.queueMessage(peer, "Manage this message");
            session.queueMessage(org.takx.aprs.core.AprsMessage.stationAddress("WXBOT"), "Keep this one");
            EventQueue.invokeAndWait(() -> {
                var panel = new AprsMessagesPanel(session, () -> {});
                panel.openConversation(peer);
                var history = component(panel, JTextArea.class, candidate -> true);
                assertNotNull(history);
                history.setCaretPosition(0);
                var cancel = component(panel, JButton.class,
                        item -> item.getText().equals("Cancel Retries"));
                assertNotNull(cancel);
                assertTrue(cancel.isEnabled());
                cancel.doClick(0);
                assertTrue(history.getText().contains("Canceled"));

                var retry = component(panel.managementMenu(), JMenuItem.class,
                        item -> item.getText().equals("Retry message"));
                assertNotNull(retry);
                assertTrue(retry.isEnabled());
                retry.doClick(0);
                assertTrue(history.getText().contains("Pending"));

                history.setCaretPosition(0);
                var delete = component(panel.managementMenu(), JMenuItem.class,
                        item -> item.getText().equals("Delete message"));
                assertNotNull(delete);
                delete.doClick(0);
                assertTrue(history.getText().contains("Manage this message"));
                assertFalse(history.getText().contains("Canceled"));
                assertEquals("Keep this one", session.messages().history().get(0).text());
            });
        }
    }

    @Test
    public void emptyConversationCanBeDeletedFromTheMenu() throws Exception {
        try (var session = new PluginSession(folder.getRoot().toPath(), Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            EventQueue.invokeAndWait(() -> {
                var panel = new AprsMessagesPanel(session, () -> {});
                panel.openManualConversation("WXBOT");
                var delete = component(panel.managementMenu(), JMenuItem.class,
                        item -> item.getText().equals("Delete conversation"));
                assertNotNull(delete);
                assertTrue(delete.isEnabled());
                delete.doClick(0);
                assertTrue(session.messages().conversations().isEmpty());
                assertTrue(session.messages().history().isEmpty());
            });
        }
    }

    @Test
    public void selectedPointMenuIsAttachedOnceAndRemovedOnDeselect() throws Exception {
        var item = new AtomicReference<JMenuItem>();
        var menus = proxy(IDeviceMenuSpaceManager.class, (mock, method, args) -> {
            switch (method.getName()) {
                case "addDevicePopupMenuComponent" -> assertNull(item.getAndSet((JMenuItem) args[0]));
                case "removeDevicePopupMenuComponent" -> assertSame(item.getAndSet(null), args[0]);
                default -> throw new AssertionError(method);
            }
            return null;
        });
        var controller = proxy(IMapObjectController.class, (mock, method, args) -> menus);
        var marker = proxy(IMapObject.class, (mock, method, args) -> switch (method.getName()) {
            case "getUid" -> "native-point";
            case "getLocation" -> new gov.tak.api.maps.coords.GeoPoint(12.5, -52.5);
            case "getController" -> controller;
            default -> throw new AssertionError(method);
        });
        var plugin = new AprsClientPlugin(null, null, null, folder.getRoot().toPath(),
                Clock.fixed(START, ZoneOffset.UTC));
        plugin.syncPublishMenu(marker);
        plugin.syncPublishMenu(marker);
        assertEquals("Publish as APRS Object", item.get().getText());
        plugin.syncPublishMenu(null);
        assertNull(item.get());
        assertEquals("Trailhead", ObjectEditor.fit("Trailhead near road", 9));
    }

    @Test
    public void nativePointDropperMetadataPrefillsOnlyTheAprsArchiveSymbol() throws Exception {
        var uri = java.net.URI.create("iconset:f392c210-fb7c-45aa-adf1-b85b9917adf4/Alternate/table1_symbol_02.png");
        var addressedIcon = proxy(gov.tak.api.icons.IUserIcon.class, (mock, method, args) -> switch (method.getName()) {
            case "getIconsetUid" -> "f392c210-fb7c-45aa-adf1-b85b9917adf4";
            case "getFileName" -> "table1_symbol_02.png";
            default -> throw new AssertionError(method);
        });
        var manager = proxy(IIconSetManager.class, (mock, method, args) -> {
            assertEquals("getIcon", method.getName());
            assertEquals(uri, args[0]);
            return addressedIcon;
        });
        var nativeMarker = proxy(IMapObject.class, (mock, method, args) -> {
            assertEquals("getMetaString", method.getName());
            assertEquals("IconsetPath", args[0]);
            return uri.toString();
        });
        var expected = new org.takx.aprs.core.AprsDecoder.Symbol('\\', '#', null, '\\');
        assertEquals(expected, AprsClientPlugin.pointDropperSymbol(nativeMarker, manager));
        var ordinaryMarker = proxy(IMapObject.class, (mock, method, args) ->
                method.getName().equals("getMetaString") ? "resource:ordinary.png" : null);
        assertNull(AprsClientPlugin.pointDropperSymbol(ordinaryMarker, null));
        EventQueue.invokeAndWait(() -> {
            var picker = new AprsSymbolPicker(new AprsIcons(), expected);
            assertEquals(expected, picker.symbol());
            assertThrows(IllegalArgumentException.class,
                    () -> new AprsSymbolPicker(new AprsIcons(), null).symbol());
        });
    }

    @Test
    public void aprsTransmitAndUiClassesHaveNoNativeChatOrCotTransportReferences() throws Exception {
        for (Class<?> type : List.of(AprsClientPlugin.class, AprsPanel.class, AprsMessagesPanel.class,
                PluginSession.class, MessageService.class, ObjectEditor.class, StationMarkers.class,
                org.takx.aprs.agwpe.AgwpeClient.class)) {
            String path = "/" + type.getName().replace('.', '/') + ".class";
            try (var in = type.getResourceAsStream(path)) {
                assertNotNull(path, in);
                String bytes = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.ISO_8859_1);
                for (String nativeTransport : List.of("gov/tak/api/chat/", "gov/takx/core/chat/",
                        "gov/takx/core/view/gui/chat/", "sendLocationChangeMessage",
                        "gov/takx/api/dataportal/", "gov/takx/api/messages/IPrePersistRaptorDataMessage")) {
                    assertFalse(type.getName() + " references " + nativeTransport, bytes.contains(nativeTransport));
                }
            }
        }
    }

    private static JTextField field(Container panel, String label) {
        var caption = component(panel, JLabel.class, candidate -> candidate.getText().equals(label));
        assertNotNull(label, caption);
        return (JTextField) caption.getLabelFor();
    }

    private static <T extends Component> T component(Container parent, Class<T> type,
            java.util.function.Predicate<T> matches) {
        for (Component child : parent.getComponents()) {
            if (type.isInstance(child) && matches.test(type.cast(child))) {
                return type.cast(child);
            }
            if (child instanceof Container container) {
                T found = component(container, type, matches);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
