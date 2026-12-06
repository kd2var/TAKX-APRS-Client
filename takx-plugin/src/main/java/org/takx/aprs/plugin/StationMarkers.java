package org.takx.aprs.plugin;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JMenuItem;

import gov.tak.api.maps.coords.GeoPoint;
import gov.takx.api.ui.IDeviceMenuSpaceManager;

import gov.tak.api.icons.IIconSetManager;
import gov.takx.api.coordinatesystem.RaptorLocation;
import gov.takx.api.mapobject.IMapObject;
import gov.takx.api.mapobject.IMapObjectManager;
import gov.takx.api.mapobject.MapObjectOptions;
import gov.takx.api.mapobject.MapObjectSpec;
import org.takx.aprs.station.StationRepository.Station;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.AprsDecoder.Position;
import java.time.Instant;

/** Called only on the desktop event thread. Owns only the markers it creates. */
final class StationMarkers {
    private static final System.Logger LOG = System.getLogger(StationMarkers.class.getName());
    private static final String COT_TYPE = "a-f-G-U-C";
    private final IMapObjectManager manager;
    private final IIconSetManager definitions;
    private final AprsIcons icons;
    private final SpecBuilder builders;
    private final Map<String, Marker> markers = new HashMap<>();

    private Consumer<Address> stationInfo;
    private Consumer<Address> stationMessage;
    private Consumer<EntityStore.Key> entityInfo;
    private record Presentation(String name, String description, Position position, Instant positionAt,
                                Runnable openInfo, Runnable openMessage) {}
    private record Marker(IMapObject object, Presentation presentation, MenuItem info, MenuItem message) {}
    private record MenuItem(IDeviceMenuSpaceManager menus, JMenuItem item) {}

    void setStationInfoAction(Consumer<Address> action) {
        stationInfo = action;
    }

    void setStationMessageAction(Consumer<Address> action) {
        stationMessage = action;
    }

    void setEntityInfoAction(Consumer<EntityStore.Key> action) {
        entityInfo = action;
    }

    @FunctionalInterface
    interface SpecBuilder {
        MapObjectSpec.Builder create(String family, String type, String uid);
    }

    StationMarkers(IMapObjectManager manager, IIconSetManager definitions, AprsIcons icons) {
        this(manager, definitions, icons, MapObjectSpec::builder);
    }

    StationMarkers(IMapObjectManager manager, IIconSetManager definitions, AprsIcons icons, SpecBuilder builders) {
        this.builders = builders;
        this.manager = manager;
        this.definitions = definitions;
        this.icons = icons;
    }

    void sync(List<Station> stations) {
        sync(stations, List.of());
    }

    void sync(List<Station> stations, List<EntityStore.Entity> entities) {
        var retained = new HashSet<String>();
        for (Station station : stations) {
            if (station.position() == null) {
                continue;
            }
            String uid = "takx.aprs.station." + station.address();
            updateRetained(retained, uid, new Presentation(station.address().toString(), description(station),
                    station.position(), station.lastPositionAt(),
                    stationInfo == null ? null : () -> stationInfo.accept(station.address()),
                    stationMessage == null ? null : () -> stationMessage.accept(station.address())));
        }
        for (var entity : entities) {
            var key = entity.key();
            var packet = entity.packet();
            var report = entity.report();
            String kind = key.kind() == org.takx.aprs.core.AprsDecoder.Kind.OBJECT ? "Object" : "Item";
            updateRetained(retained, key.uid(), new Presentation(key.name() + " (" + kind + ")",
                    kind + " from " + entity.source() + "\nLast heard: " + packet.receivedAt()
                            + "\n" + PacketMonitor.displayText(report.comment()), report.position(), packet.receivedAt(),
                    entityInfo == null ? null : () -> entityInfo.accept(key), null));
        }
        for (String uid : List.copyOf(markers.keySet())) {
            if (!retained.contains(uid)) {
                remove(uid);
            }
        }
    }

    private void updateRetained(HashSet<String> retained, String uid, Presentation presentation) {
        retained.add(uid);
        try {
            update(uid, presentation);
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Cannot update APRS map marker " + uid, failure);
        }
    }

    private void update(String uid, Presentation presentation) {
        Marker marker = markers.get(uid);
        if (marker == null || manager.getMapObject(marker.object().getKey()) != marker.object()) {
            if (marker != null) {
                removeInfo(marker.info());
                removeInfo(marker.message());
                markers.remove(uid);
            }
            var definition = definitions.getOrCreateCotDefinition(COT_TYPE);
            var spec = builders.create(definition.getFamily(), definition.getType(), uid)
                    .pluginDefinition(definition).uid(uid).cotType(COT_TYPE)
                    .name(presentation.name()).description(presentation.description())
                    .location(location(presentation.position())).mapObjectOptions(MapObjectOptions.TRANSIENT_MARKER_OPTIONS)
                    .initializer(object -> object.setExternalIconImage(icons.image(presentation.position().symbol())))
                    .build();
            if (manager.getMapObjects().stream().anyMatch(object -> uid.equals(object.getUid())
                    || spec.getKey().equals(object.getKey()))) {
                return;
            }
            IMapObject object = manager.getOrCreateMapObject(spec);
            marker = new Marker(object, presentation, null, null);
            markers.put(uid, marker);
            updateActions(uid, marker, presentation);
            return;
        }

        Presentation previous = marker.presentation();
        var object = marker.object();
        if (!Objects.equals(previous.position(), presentation.position())
                || uid.startsWith("takx.aprs.station.") && !Objects.equals(previous.positionAt(), presentation.positionAt())) {
            object.setLocation(location(presentation.position()), presentation.positionAt().toEpochMilli(), true);
        }
        if (!Objects.equals(previous.position().symbol(), presentation.position().symbol())) {
            object.setExternalIconImage(icons.image(presentation.position().symbol()));
        }
        if (!previous.description().equals(presentation.description())) {
            object.setDescription(presentation.description());
        }
        updateActions(uid, marker, presentation);
    }

    private void updateActions(String uid, Marker marker, Presentation presentation) {
        var object = marker.object();
        MenuItem info = marker.info() == null ? addAction(object, "APRS Info", presentation.openInfo()) : marker.info();
        markers.put(uid, new Marker(object, presentation, info, marker.message()));
        MenuItem message = marker.message() == null
                ? addAction(object, "APRS Message", presentation.openMessage()) : marker.message();
        markers.put(uid, new Marker(object, presentation, info, message));
    }

    private void remove(String uid) {
        Marker marker = markers.get(uid);
        IMapObject object = marker.object();
        try {
            removeInfo(marker.info());
            removeInfo(marker.message());
            if (manager.getMapObject(object.getKey()) == object) {
                manager.deleteMapObject(object);
            }
            markers.remove(uid);
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "Cannot remove APRS map marker " + uid, failure);
        }
    }

    private MenuItem addAction(IMapObject object, String label, Runnable action) {
        if (action == null) {
            return null;
        }
        var controller = object.getController();
        var menus = controller == null ? null : controller.getMenuSpaceManager();
        if (menus == null) {
            return null;
        }
        var item = new JMenuItem(label);
        item.addActionListener(event -> action.run());
        menus.addDevicePopupMenuComponent(item);
        return new MenuItem(menus, item);
    }

    private static void removeInfo(MenuItem info) {
        if (info != null) {
            info.menus().removeDevicePopupMenuComponent(info.item());
        }
    }

    boolean center(Station station) {
        return center("takx.aprs.station." + station.address(), station.position(), false);
    }

    boolean center(EntityStore.Entity entity) {
        return center(entity.key().uid(), entity.report().position(), true);
    }

    private boolean center(String uid, Position position, boolean allowHidden) {
        Marker marker = markers.get(uid);
        var controller = marker != null && manager.getMapObject(marker.object().getKey()) == marker.object()
                ? marker.object().getController() : null;
        if (controller == null && allowHidden && manager != null) {
            controller = manager.getMapObjectControllers().stream()
                    .filter(candidate -> candidate.getGlobeManager() != null).findFirst().orElse(null);
        }
        var globes = controller == null ? null : controller.getGlobeManager();
        var globe = globes == null ? null : globes.getLastFocusedGlobe();
        if (globe == null && globes != null) {
            globe = globes.getPrimaryGlobeDelegate();
        }
        if (globe == null || globe.getGlobeViewController() == null) {
            return false;
        }
        globe.getGlobeViewController().goTo(position.latitude(), position.longitude(), true);
        return true;
    }

    Double distanceMiles(Station station) {
        if (manager == null || station.position() == null) {
            return null;
        }
        var ownMarker = manager.getSelfMarker();
        if (ownMarker == null || ownMarker.getPoint() == null) {
            return null;
        }
        var point = new GeoPoint(station.position().latitude(), station.position().longitude());
        double miles = ownMarker.getPoint().distanceTo(point) / 1609.344;
        return Double.isFinite(miles) ? miles : null;
    }

    private static RaptorLocation location(Position position) {
        return new RaptorLocation(position.latitude(), position.longitude());
    }

    private static String description(Station station) {
        String comment = station.comment();
        return "Last heard: " + LocalTimeDisplay.format(station.lastHeard())
                + (comment == null || comment.isBlank() ? "" : "\n" + comment);
    }
}
