package org.takx.aprs.plugin;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.takx.aprs.agwpe.AgwpeTransport;
import org.takx.aprs.bluetooth.BluetoothKissClient;
import org.takx.aprs.kiss.KissTcpClient;
import org.takx.aprs.transport.RfFrame;
import org.takx.aprs.transport.RfTransport;
import org.takx.aprs.agwpe.AgwpeFrame;
import org.takx.aprs.receive.AprsReceiver;
import org.takx.aprs.receive.PacketEvent;
import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.core.PositionBeacon;
import org.takx.aprs.is.AprsIsClient;
import org.takx.aprs.is.RangeFilter;
import org.takx.aprs.core.ObjectPacket;
import org.takx.aprs.core.AprsDecoder.Symbol;
import java.util.concurrent.CompletableFuture;
import org.takx.aprs.core.PositionBeacon.Coordinates;
import org.takx.aprs.station.StationRepository;
import org.takx.aprs.station.StationRepository.Station;

final class PluginSession implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(PluginSession.class.getName());
    private final Clock clock;
    private final Path internetFile;
    private AprsIsSettings internetSettings = AprsIsSettings.defaults();
    private volatile AprsIsClient internet;
    private boolean internetRequested;
    private Boolean manualRf;
    private long nextFilterCheck;
    private Coordinates ownPosition;
    private final java.util.concurrent.ExecutorService internetWriter = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "aprs-is-writer");
        thread.setDaemon(true);
        return thread;
    });
    private final Path settingsFile;
    private final Path rfSettingsFile;
    private final Path bluetoothSettingsFile;
    private final Path stationSettingsFile;
    private final Path beaconSettingsFile;
    private final StationStore store;
    private final EntityStore entities;
    private final PublishedObjects publishedObjects;
    private final MessageService messages;
    private final Path objectSettingsFile;
    private ObjectSettings objectSettings = ObjectSettings.defaults();
    private final ObjectSchedule objectSchedule = new ObjectSchedule();
    private boolean objectPending;
    private boolean automaticPending;
    private boolean receiveDiagnostics;
    private volatile String objectStatus = " ";
    private final Path stationFile;
    private final StationRepository stations;
    private final PacketMonitor monitor = new PacketMonitor(1000);
    private ConnectionSettings settings;
    private RfSettings rfSettings = RfSettings.defaults();
    private BluetoothSettings bluetoothSettings = BluetoothSettings.defaults();
    private StationSettings stationSettings = StationSettings.defaults();
    private BeaconSettings beaconSettings = BeaconSettings.defaults();
    private final BeaconScheduler beacons;
    private final java.util.concurrent.ExecutorService beaconWorker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "aprs-beacon");
        thread.setDaemon(true);
        return thread;
    });
    private RfTransport client;
    private long connectionGeneration;
    private boolean running;
    private boolean closed;
    private boolean dirty;
    private String warning = "";

    private final ScheduledExecutorService persistence = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "aprs-snapshot");
        thread.setDaemon(true);
        return thread;
    });

    private final ScheduledExecutorService messageWorker = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "aprs-messages");
        thread.setDaemon(true);
        return thread;
    });

    PluginSession(Path directory, Clock clock) {
        this.clock = clock;
        internetFile = directory.resolve("aprs-is.properties");
        settingsFile = directory.resolve("connection.properties");
        rfSettingsFile = directory.resolve("rf-transport.properties");
        bluetoothSettingsFile = directory.resolve("bluetooth.properties");
        stationSettingsFile = directory.resolve("station-display.properties");
        objectSettingsFile = directory.resolve("objects.properties");
        beaconSettingsFile = directory.resolve("beacon.properties");
        beacons = new BeaconScheduler(clock, beaconWorker);
        stationFile = directory.resolve("stations.bin");
        store = new StationStore(stationFile);
        publishedObjects = new PublishedObjects(directory.resolve("published-objects.properties"));
        entities = new EntityStore(directory.resolve("entities.bin"), clock, this::localObject);
        messages = new MessageService(directory.resolve("messages.bin"), clock);
        stations = new StationRepository(clock, StationRepository.Config.defaults());
        settings = ConnectionSettings.defaults();
    }

    synchronized void start() {
        if (closed) {
            throw new IllegalStateException("Create a new APRS session after stopping");
        }
        if (running) {
            return;
        }
        try {
            stationSettings = StationSettings.load(stationSettingsFile);
        } catch (IOException failure) {
            warn("Station settings could not be restored", failure);
        }
        stations.setRetention(stationSettings.staleAfter(), stationSettings.expireAfter());
        entities.setRetention(stationSettings.expireAfter());
        try {
            beaconSettings = BeaconSettings.load(beaconSettingsFile);
            beacons.configure(beaconSettings);
        } catch (IOException failure) {
            warn("Beacon settings could not be restored", failure);
        }
        try {
            store.restore(stations);
            dirty = java.nio.file.Files.exists(stationFile);
        } catch (IOException failure) {
            warn("Station cache could not be restored", failure);
        }
        try {
            publishedObjects.restore();
        } catch (IOException failure) {
            warn("Published APRS objects could not be restored", failure);
        }
        try {
            entities.restore();
        } catch (IOException failure) {
            warn("APRS objects and items could not be restored", failure);
        }
        try {
            messages.restore();
        } catch (IOException failure) {
            warn("APRS messages could not be restored", failure);
        }
        try {
            settings = ConnectionSettings.load(settingsFile);
        } catch (IOException failure) {
            warn("Connection settings could not be restored", failure);
        }
        try {
            objectSettings = ObjectSettings.load(objectSettingsFile);
            receiveDiagnostics = ConnectionSettings.loadDiagnostics(settingsFile);
        } catch (IOException failure) {
            warn("APRS object or diagnostic settings could not be restored", failure);
        }
        try {
            rfSettings = RfSettings.load(rfSettingsFile);
        } catch (IOException failure) {
            warn("RF transport settings could not be restored", failure);
        }
        try {
            bluetoothSettings = BluetoothSettings.load(bluetoothSettingsFile);
        } catch (IOException failure) {
            warn("Bluetooth settings could not be restored", failure);
        }
        try {
            internetSettings = AprsIsSettings.load(internetFile);
        } catch (IOException failure) {
            warn("APRS-IS settings could not be restored", failure);
        }
        internetRequested = internetSettings.enabled() && internetSettings.automatic();
        running = true;
        restartConnection();
        persistence.scheduleWithFixedDelay(this::persist, 10, 10, TimeUnit.SECONDS);
        messageWorker.scheduleWithFixedDelay(this::messageTick, 0, 1, TimeUnit.SECONDS);
        persistence.scheduleWithFixedDelay(this::objectTick, 0, 1, TimeUnit.SECONDS);
    }

    synchronized void configure(ConnectionSettings next) throws IOException {
        configure(next, receiveDiagnostics);
    }

    synchronized boolean receiveDiagnostics() { return receiveDiagnostics; }

    synchronized void configure(ConnectionSettings next, boolean diagnostics) throws IOException {
        configureRf(rfSettings, next, diagnostics);
    }

    synchronized RfSettings rfSettings() { return rfSettings; }

    synchronized BluetoothSettings bluetoothSettings() { return bluetoothSettings; }

    synchronized String transportName() { return rfSettings.mode().toString(); }

    synchronized void configureRf(RfSettings nextRf, ConnectionSettings nextAgwpe, boolean diagnostics)
            throws IOException {
        configureRf(nextRf, nextAgwpe, bluetoothSettings, diagnostics);
    }

    synchronized void configureRf(RfSettings nextRf, ConnectionSettings nextAgwpe, BluetoothSettings nextBluetooth,
                                  boolean diagnostics) throws IOException {
        if (!nextAgwpe.equals(settings) || receiveDiagnostics != diagnostics) {
            nextAgwpe.save(settingsFile, diagnostics);
        }
        if (!nextBluetooth.equals(bluetoothSettings)) {
            nextBluetooth.save(bluetoothSettingsFile);
        }
        if (!nextRf.equals(rfSettings)) {
            nextRf.save(rfSettingsFile);
        }
        boolean changed = rfSettings.mode() != nextRf.mode()
                || switch (nextRf.mode()) {
                    case AGWPE -> !settings.equals(nextAgwpe);
                    case KISS_TCP -> !rfSettings.equals(nextRf);
                    case BLUETOOTH_KISS -> !bluetoothSettings.equals(nextBluetooth);
                };
        if (rfSettings.mode() != nextRf.mode()) {
            manualRf = null;
        }
        rfSettings = nextRf;
        bluetoothSettings = nextBluetooth;
        settings = nextAgwpe;
        receiveDiagnostics = diagnostics;
        warning = "";
        if (running && (changed || client != null && client.status() == RfTransport.Status.DISCONNECTED)) {
            restartConnection();
        }
    }

    synchronized void connectRf() {
        manualRf = true;
        if (running && (client == null || client.status() == RfTransport.Status.DISCONNECTED)) {
            restartConnection();
        }
    }

    synchronized void disconnectRf() throws IOException {
        manualRf = false;
        restartConnection();
    }

    synchronized AprsIsSettings internetSettings() { return internetSettings; }

    synchronized void configureInternet(AprsIsSettings next) throws IOException {
        boolean restart = internetSettings.enabled() != next.enabled()
                || !internetSettings.transmit() && next.transmit()
                || !internetSettings.host().equals(next.host()) || internetSettings.port() != next.port()
                || next.transmit() && !internetSettings.passcode().equals(next.passcode());
        if (restart) {
            closeInternet();
        }
        if (!next.enabled()) {
            internetRequested = false;
        }
        if (!next.transmit() && internet != null) {
            internet.suppressTransmission();
        }
        internetSettings = next;
        next.save(internetFile);
        internetTick(ownPosition);
    }

    synchronized void connectInternet() {
        if (!internetSettings.enabled()) {
            throw new IllegalStateException("Enable APRS-IS first");
        }
        internetRequested = true;
        internetTick(ownPosition);
    }

    synchronized void disconnectInternet() {
        internetRequested = false;
        closeInternet();
    }

    private void closeInternet() {
        var previous = internet;
        internet = null;
        if (previous != null) {
            previous.close();
        }
    }

    synchronized String internetStatus() {
        if (!internetSettings.enabled()) return "Disabled";
        if (internet != null) return internet.state().status();
        if (!internetRequested) return "Disconnected";
        if (messageRoute() == null) return "Configure the beacon callsign and SSID";
        return "A valid TAK-X position or manual center is required";
    }

    synchronized AprsIsClient.State internetState() {
        return internet == null ? new AprsIsClient.State(internetStatus(), false, 0, 0, null) : internet.state();
    }

    synchronized RangeFilter internetFilter() {
        Coordinates center = ownPosition == null ? internetSettings.fallback() : ownPosition;
        return center == null ? null : new RangeFilter(center, internetSettings.radiusKm());
    }

    synchronized void internetTick(Coordinates position) {
        ownPosition = position;
        if (!running || !internetSettings.enabled() || !internetRequested) return;
        var filter = internetFilter();
        var route = messageRoute();
        if (filter == null || route == null) return;
        if (internet == null) {
            var config = internetSettings.config(route.source());
            var clientRef = new java.util.concurrent.atomic.AtomicReference<AprsIsClient>();
            var next = new AprsIsClient(config, filter, line -> receiveInternet(clientRef.get(), line));
            clientRef.set(next);
            internet = next;
            nextFilterCheck = 0;
            next.connect();
        } else if (System.currentTimeMillis() >= nextFilterCheck) {
            nextFilterCheck = System.currentTimeMillis() + 30000;
            var active = internet;
            internetWriter.execute(() -> {
                try {
                    active.updateFilter(filter);
                } catch (IOException ignored) {
                    // The client closes the broken connection and reconnects with the latest filter.
                }
            });
        }
    }

    private synchronized void receiveInternet(AprsIsClient source, String line) {
        if (running && internetSettings.enabled() && internet == source) {
            var packet = AprsReceiver.decodeTnc2(clock.instant(), line);
            var envelope = new RfFrame(AprsIsClient.PROTOCOL, -1, new byte[0], packet.rawAx25());
            acceptPacket(packet, envelope, true);
        }
    }

    synchronized StationSettings stationSettings() { return stationSettings; }
    synchronized BeaconSettings beaconSettings() { return beaconSettings; }
    BeaconScheduler.State beaconState() { return beacons.state(); }

    synchronized void configureStations(StationSettings next) throws IOException {
        next.save(stationSettingsFile);
        stationSettings = next;
        stations.setRetention(next.staleAfter(), next.expireAfter());
        entities.setRetention(next.expireAfter());
        dirty |= stations.expire() > 0;
    }

    synchronized void configureBeacon(BeaconSettings next) throws IOException {
        next.save(beaconSettingsFile);
        if (!beaconSettings.callsign().equals(next.callsign()) || beaconSettings.ssid() != next.ssid()) {
            objectSchedule.reset();
            closeInternet();
        }
        beaconSettings = next;
        beacons.configure(next);
        internetTick(ownPosition);
    }

    MessageService messages() { return messages; }

    synchronized void queueMessage(Address recipient, String body) throws IOException {
        if (!running) {
            throw new IOException("APRS Client is stopped");
        }
        messages.queue(beaconSettings.content(), recipient, body);
    }

    synchronized void retryMessage(MessageService.Entry entry) throws IOException {
        if (!running) {
            throw new IOException("APRS Client is stopped");
        }
        messages.retry(beaconSettings.content(), entry);
    }

    private PositionBeacon.Content messageRoute() {
        return beaconSettings.callsign().isEmpty() ? null : beaconSettings.content();
    }

    private void messageTick() {
        PositionBeacon.Content route;
        RfTransport connection;
        synchronized (this) {
            if (!running) {
                return;
            }
            route = messageRoute();
            connection = client;
        }
        try {
            messages.tick(route, new MessageService.Link() {
                @Override public boolean ready() {
                    return connection != null && connection.status() == RfTransport.Status.CONNECTED;
                }

                @Override public boolean submit(byte[] frame, java.util.function.BooleanSupplier maySubmit) throws IOException {
                    return connection.sendRawFrame(frame, maySubmit);
                }
            });
        } catch (IOException failure) {
            synchronized (this) {
                if (running) {
                    warn("APRS message operation failed", failure);
                }
            }
        }
    }

    String objectStatus() { return objectStatus; }

    enum ObjectAction { CREATE, UPDATE, KILL, TRANSMIT }
    private record AutomaticAttempt(long revision) {}
    private RfTransport scheduledRf;
    private AprsIsClient scheduledInternet;
    private long scheduledRfSession;
    private long scheduledInternetSession;
    private long publicationEpoch;

    synchronized ObjectSettings objectSettings() { return objectSettings; }

    synchronized void configureObjects(ObjectSettings next) throws IOException {
        next.save(objectSettingsFile);
        if (objectSettings.automatic() != next.automatic() || !objectSettings.interval().equals(next.interval())) {
            objectSchedule.reset();
        }
        objectSettings = next;
    }

    synchronized List<PublishedObjects.Publication> publishedObjects() {
        var route = messageRoute();
        return route == null ? List.of() : publishedObjects.forSource(route.source());
    }

    synchronized List<PublishedObjects.Publication> allPublishedObjects() { return publishedObjects.all(); }

    synchronized Instant nextObjectTransmission(PublishedObjects.Publication publication) {
        var route = messageRoute();
        return route != null && route.source().equals(publication.packet().route().source())
                ? objectSchedule.next(publication.packet().name()) : null;
    }

    synchronized Instant nextObjectTransmission() {
        return publishedObjects().stream().map(this::nextObjectTransmission).filter(java.util.Objects::nonNull)
                .min(Instant::compareTo).orElse(null);
    }

    synchronized Instant lastObjectTransmission() {
        return publishedObjects().stream().map(PublishedObjects.Publication::submittedAt)
                .filter(java.util.Objects::nonNull).max(Instant::compareTo).orElse(null);
    }

    synchronized void setObjectAutomatic(PublishedObjects.Publication publication, boolean enabled) throws IOException {
        publishedObjects.setAutomatic(publication, enabled);
        var route = messageRoute();
        if (route != null && route.source().equals(publication.packet().route().source())) {
            objectSchedule.remove(publication.packet().name());
        }
        objectSchedule.refresh(client == null ? 0 : client.connectedSession(), clock.instant(),
                objectSettings, publishedObjects());
    }

    synchronized void setObjectInterval(PublishedObjects.Publication publication, Integer minutes) throws IOException {
        publishedObjects.setInterval(publication, minutes);
        var route = messageRoute();
        if (route != null && route.source().equals(publication.packet().route().source())) {
            objectSchedule.remove(publication.packet().name());
        }
    }

    synchronized void deletePublication(PublishedObjects.Publication publication) throws IOException {
        if (objectPending) {
            throw new IllegalStateException("Wait for the current object submission");
        }
        publishedObjects.delete(publication);
        var packet = publication.packet();
        var route = messageRoute();
        if (route != null && route.source().equals(packet.route().source())) {
            objectSchedule.remove(packet.name());
        }
        entities.forgetObject(packet.route().source(), packet.name());
    }

    synchronized ObjectPacket objectPacket(String name, Coordinates point, Symbol symbol, String comment) {
        var route = beaconSettings.content();
        return new ObjectPacket(name, new PositionBeacon.Content(route.source(), route.destination(),
                route.path(), symbol, comment), point);
    }

    private synchronized void objectTick() {
        if (!running) {
            return;
        }
        long connectedSession = scheduledPublicationConnection();
        var now = clock.instant();
        objectSchedule.refresh(connectedSession, now, objectSettings, publishedObjects());
        if (objectPending || automaticPending) {
            return;
        }
        String name = objectSchedule.reserve(now);
        if (name == null) {
            return;
        }
        var connection = client;
        var packet = reroute(publishedObjects.find(messageRoute().source(), name).packet());
        var attempt = new AutomaticAttempt(objectSchedule.revision());
        automaticPending = true;
        beaconWorker.execute(() -> {
            try {
                objectStatus = sendObject(connection, packet, ObjectAction.TRANSMIT, attempt);
            } finally {
                synchronized (this) {
                    automaticPending = false;
                }
            }
        });
    }

    private ObjectPacket reroute(ObjectPacket packet) {
        return objectPacket(packet.name(), packet.position(), packet.route().symbol(), packet.route().comment());
    }

    synchronized CompletableFuture<String> submitObject(ObjectPacket packet, ObjectAction action) {
        var route = messageRoute();
        if (route == null || !route.source().equals(packet.route().source())) {
            throw new IllegalStateException("The configured APRS identity changed");
        }
        if (!publishedObjects.writable()) {
            throw new IllegalStateException("The published APRS object history is unavailable");
        }
        var current = publishedObjects.find(packet.route().source(), packet.name());
        boolean active = current != null && current.active();
        if (action == ObjectAction.KILL ? current == null : active == (action == ObjectAction.CREATE)) {
            throw new IllegalStateException("The object publication state changed. Reopen the editor.");
        }
        if (!running || objectPending) {
            throw new IllegalStateException("Object submission is unavailable or already pending");
        }
        if (action == ObjectAction.KILL) {
            objectSchedule.remove(packet.name());
            try {
                publishedObjects.stop(packet);
            } catch (IOException failure) {
                throw new IllegalStateException("Automatic retransmission stopped, but the kill could not be saved", failure);
            }
        }
        if (!publicationReady()) {
            if (action == ObjectAction.KILL) {
                objectStatus = "Object marked killed locally. No publication transport available. Kill delivery unconfirmed.";
                return CompletableFuture.completedFuture(objectStatus);
            }
            throw new IllegalStateException("No publication transport available");
        }
        var frame = reroute(packet);
        objectPending = true;
        objectStatus = "Submitting " + packet.name() + "…";
        var connection = client;
        return CompletableFuture.supplyAsync(() -> {
            try {
                String result = sendObject(connection, frame, action, null);
                objectStatus = result;
                return result;
            } finally {
                synchronized (this) {
                    objectPending = false;
                }
            }
        }, beaconWorker);
    }

    private boolean publicationReady() {
        return client != null && client.connectedSession() != 0 || internet != null && internet.authorized();
    }

    private long scheduledPublicationConnection() {
        long rf = client == null ? 0 : client.connectedSession();
        long online = internet != null && internet.authorized() ? internet.state().session() : 0;
        boolean continuous = rf != 0 && client == scheduledRf && rf == scheduledRfSession
                || online != 0 && internet == scheduledInternet && online == scheduledInternetSession;
        scheduledRf = client;
        scheduledInternet = internet;
        scheduledRfSession = rf;
        scheduledInternetSession = online;
        if (rf == 0 && online == 0) return 0;
        if (!continuous) publicationEpoch++;
        return publicationEpoch;
    }

    private synchronized boolean mayPublish(ObjectPacket packet, ObjectAction action, AutomaticAttempt attempt) {
        var route = messageRoute();
        var current = publishedObjects.find(packet.route().source(), packet.name());
        boolean active = current != null && current.active();
        return running && route != null && route.source().equals(packet.route().source())
                && (action == ObjectAction.KILL ? current != null && !active
                        : action == ObjectAction.CREATE ? !active : active)
                && (attempt == null || objectSchedule.revision() == attempt.revision()
                        && objectSettings.automatic() && !objectPending && current != null && current.automatic());
    }

    private String sendObject(RfTransport connection, ObjectPacket packet, ObjectAction action, AutomaticAttempt attempt) {
        boolean live = action != ObjectAction.KILL;
        var sentAt = clock.instant();
        var wire = packet.encode(sentAt, live);
        AprsIsClient online;
        boolean internetRequested;
        synchronized (this) {
            online = internet;
            internetRequested = internetSettings.transmit();
        }
        var result = PublicationDispatch.send(connection == null || connection.status() != RfTransport.Status.CONNECTED ? null
                        : () -> connection.sendRawFrame(wire,
                                () -> currentRf(connection) && mayPublish(packet, action, attempt)),
                online == null ? null : () -> online.sendPublishedObject(packet, sentAt, live,
                        () -> internet == online && mayPublish(packet, action, attempt)),
                internetRequested, internetWriter, online == null ? () -> {} : online::abortWrite);
        if (!result.submitted()) {
            return (live ? "" : "Object marked killed locally. ") + result.detail();
        }
        synchronized (this) {
            var submittedAt = clock.instant();
            if (result.radio()) {
                monitor.submitted(AprsReceiver.decode(submittedAt, connection.transmitPort(), wire),
                        action, connection.protocol());
            }
            if (result.internet()) {
                var line = packet.route().source() + ">" + packet.route().destination()
                        + ",TCPIP*:" + packet.information(sentAt, live);
                monitor.submitted(AprsReceiver.decodeTnc2(submittedAt, line), action, AprsIsClient.PROTOCOL);
            }
            var latest = publishedObjects.find(packet.route().source(), packet.name());
            if (attempt != null && (latest == null || !latest.active())) {
                return "An earlier object frame was already written. " + result.detail();
            }
            try {
                publishedObjects.record(packet, live, submittedAt, action == ObjectAction.TRANSMIT);
            } catch (IOException failure) {
                warn("Object publication history could not be saved", failure);
                return result.detail() + " · publication history could not be saved";
            }
            if (live) objectSchedule.submitted(packet.name(), submittedAt);
        }
        return result.detail() + " · delivery unconfirmed";
    }

    private synchronized boolean currentRf(RfTransport connection) {
        return running && client == connection;
    }

    synchronized void beaconTick(Coordinates position) {
        if (running && beaconSettings.automatic()) {
            beacons.tick(position, link());
        }
    }

    synchronized void sendBeaconNow(Coordinates position) {
        if (running) {
            beacons.sendNow(position, link());
        }
    }

    private BeaconScheduler.Link link() {
        RfTransport connection = client;
        AprsIsClient online = internet;
        boolean transmit = internetSettings.transmit();
        return new BeaconScheduler.Link() {
            private String outcome;

            @Override public boolean ready() {
                return connection != null && connection.status() == RfTransport.Status.CONNECTED
                        || online != null && online.authorized();
            }

            @Override public void submit(PositionBeacon frame) throws IOException {
                var result = PublicationDispatch.send(connection == null || connection.status() != RfTransport.Status.CONNECTED ? null
                                : () -> connection.sendRawFrame(frame.frame(), () -> currentRf(connection)),
                        online == null ? null : () -> online.sendBeacon(frame, () -> internet == online),
                        transmit, internetWriter, online == null ? () -> {} : online::abortWrite);
                var submittedAt = clock.instant();
                if (result.radio()) {
                    monitor.submittedBeacon(AprsReceiver.decode(submittedAt, connection.transmitPort(), frame.frame()),
                            connection.protocol());
                }
                if (result.internet()) {
                    var line = frame.content().source() + ">" + frame.content().destination()
                            + ",TCPIP*:" + frame.information();
                    monitor.submittedBeacon(AprsReceiver.decodeTnc2(submittedAt, line), AprsIsClient.PROTOCOL);
                }
                outcome = result.detail() + " · delivery unconfirmed";
                if (!result.submitted()) throw new IOException(result.detail());
            }

            @Override public String result() { return outcome; }

            @Override public String unavailable() {
                return "RF: disconnected" + (transmit ? " · APRS-IS: unavailable or unauthorized" : "");
            }
        };
    }

    private boolean rfEnabled(boolean startup) {
        return manualRf == null ? startup : manualRf;
    }

    private void restartConnection() {
        if (internet == null || !internet.authorized()) {
            objectSchedule.reset();
        }
        long generation = ++connectionGeneration;
        if (client != null) {
            client.close();
            client = null;
        }
        java.util.function.Consumer<RfFrame> receiver = frame -> receiveRf(generation, frame);
        client = switch (rfSettings.mode()) {
            case AGWPE -> rfEnabled(settings.enabled()) ? new AgwpeTransport(settings.config(), receiver) : null;
            case KISS_TCP -> rfEnabled(rfSettings.enabled()) ? new KissTcpClient(rfSettings.kissConfig(), receiver) : null;
            case BLUETOOTH_KISS -> rfEnabled(bluetoothSettings.enabled())
                    ? new BluetoothKissClient(bluetoothSettings.config(), receiver) : null;
        };
        if (client != null) {
            client.connect();
        }
    }

    void receiveRf(long generation, RfFrame frame) {
        receivePacket(generation, AprsReceiver.decode(clock.instant(), frame.port(), frame.ax25()), frame);
    }

    synchronized void receive(long generation, PacketEvent packet) {
        receive(generation, packet, null);
    }

    synchronized void receive(long generation, PacketEvent packet, AgwpeFrame frame) {
        var rf = frame == null ? null : new RfFrame(AgwpeTransport.PROTOCOL, frame.port(),
                frame.ax25Bytes(), frame.wireBytes());
        receivePacket(generation, packet, rf);
    }

    private synchronized void receivePacket(long generation, PacketEvent packet, RfFrame frame) {
        if (running && generation == connectionGeneration) {
            acceptPacket(packet, frame, false);
        }
    }

    private void acceptPacket(PacketEvent packet, RfFrame frame, boolean fromInternet) {
        String decision = null;
        var route = messageRoute();
        entities.accept(packet);
        if (packet.type() == PacketEvent.Type.MESSAGE) {
            try {
                decision = fromInternet ? messages.receiveInternet(packet, route) : messages.receive(packet, route);
            } catch (IOException failure) {
                decision = "Persistence failed: " + failure.getClass().getSimpleName();
                warn("APRS message could not be saved", failure);
            }
        }
        monitor.receiveRf(packet, frame, receiveDiagnostics, decision, route == null ? null : route.source());
        if (stations.accept(packet) != StationRepository.Update.IGNORED) {
            dirty = true;
        }
    }

    synchronized ConnectionSettings settings() { return settings; }
    PacketMonitor monitor() { return monitor; }
    synchronized List<Station> snapshots() {
        dirty |= stations.expire() > 0;
        return stations.snapshots(true);
    }

    synchronized List<EntityStore.Entity> entities() {
        return entities.forDisplay().stream().filter(entity -> !localObject(entity.packet()))
                .filter(entity -> stationSettings.showStaleList() || !staleEntity(entity)).toList();
    }

    synchronized boolean staleEntity(EntityStore.Entity entity) {
        return java.time.Duration.between(entity.packet().receivedAt(), clock.instant())
                .compareTo(stationSettings.staleAfter()) > 0;
    }

    synchronized PublishedObjects.Publication publication(EntityStore.Key key) {
        return key.localOwner() == null ? null : publishedObjects.find(key.localOwner(), key.name());
    }

    private boolean localObject(PacketEvent packet) {
        return packet.report() != null && packet.report().kind() == org.takx.aprs.core.AprsDecoder.Kind.OBJECT
                && publishedObjects.find(packet.source(), packet.report().entity().name()) != null;
    }

    synchronized List<EntityStore.Entity> mapEntities() {
        return entities.active().stream()
                .filter(entity -> !stationSettings.hideStaleMap() || !staleEntity(entity))
                .filter(entity -> !localObject(entity.packet()) || !objectSettings.hideLocal()
                        && publishedObjects.active(entity.source(), entity.key().name()))
                .toList();
    }

    Station findStation(Address address) {
        // Resolve against current repository state instead of the table or a captured marker snapshot.
        return stations.find(address).orElse(null);
    }

    java.time.Instant now() {
        return clock.instant();
    }

    synchronized String status() {
        String connection = client == null ? "Disabled" : switch (client.status()) {
            case CONNECTING -> "Connecting";
            case CONNECTED -> "Connected";
            case RETRY_WAIT -> "Waiting to reconnect";
            case DISCONNECTED -> "Disconnected";
        };
        String error = client == null ? "" : client.lastError();
        if (!error.isEmpty()) {
            connection += " · " + error;
        }
        return warning.isEmpty() ? connection : connection + " · " + warning;
    }

    private synchronized void persist() {
        try {
            entities.persist();
        } catch (IOException failure) {
            warn("APRS objects and items could not be saved", failure);
        }
        try {
            publishedObjects.persist();
        } catch (IOException failure) {
            warn("Published APRS objects could not be saved", failure);
        }
        if (!dirty) {
            return;
        }
        try {
            store.save(stations);
            dirty = false;
        } catch (IOException failure) {
            warn("Station cache could not be saved", failure);
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            running = false;
            connectionGeneration++;
            beacons.close();
            closeInternet();
            internetWriter.shutdownNow();
            if (client != null) {
                client.close();
                client = null;
            }
            beaconWorker.shutdownNow();
            messageWorker.shutdownNow();
            persistence.shutdownNow();
        }
        // Socket close releases stalled writes. Let completed transmissions finish updating their history.
        try {
            if (!beaconWorker.awaitTermination(1, TimeUnit.SECONDS)
                    || !messageWorker.awaitTermination(1, TimeUnit.SECONDS)) {
                LOG.log(System.Logger.Level.WARNING, "APRS transmit workers did not stop promptly");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        persist();
    }

    private void warn(String message, IOException failure) {
        warning = message;
        LOG.log(System.Logger.Level.WARNING, message, failure);
    }
}
