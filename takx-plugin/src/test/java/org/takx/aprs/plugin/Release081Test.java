package org.takx.aprs.plugin;

import java.io.DataOutputStream;
import java.nio.file.Files;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsBroadcast.Bulletin;
import org.takx.aprs.core.AprsBroadcast.Kind;
import org.takx.aprs.receive.AprsReceiver;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.AprsNotifications.Category.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class Release081Test {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private final Clock clock = Clock.fixed(START, ZoneOffset.UTC);
    private final BeaconSettings beacon = new BeaconSettings("N1OWN", 15, false, 600,
            '/', '>', null, "", "APZTKX", "WIDE1-1");

    @Test
    public void freshDefaultsAreEnabledAndDeletedDefaultsStayDeleted() throws Exception {
        var file = folder.getRoot().toPath().resolve("broadcasts.properties");
        var store = new BroadcastStore(file, clock);
        store.restore();
        assertEquals(Map.of("ALL", true, "CQ", true, "QST", true), store.snapshot().groups());
        store.configureGroup("CQ", null, false);
        store.configureGroup("ALL", "ALL", false);
        for (int i = 0; i < 2; i++) {
            var reopened = new BroadcastStore(file, clock);
            reopened.restore();
            assertEquals(Map.of("ALL", false, "QST", true), reopened.snapshot().groups());
        }
    }

    @Test
    public void upgradesLegacyGroupSettingsAndRestoresHistoryAsRead() throws Exception {
        var file = folder.newFile().toPath();
        Files.writeString(file, """
                format=1
                retention=30
                bulletinGroups=
                groups=3
                groups.0.name=cq
                groups.0.enabled=false
                groups.1.name=CQ
                groups.1.enabled=true
                groups.2.name=Skywarn
                groups.2.enabled=true
                history=1
                history.0.group=CQ
                history.0.sender=N0PEER
                history.0.text=Legacy
                history.0.number=
                history.0.time=%s
                history.0.outgoing=false
                received=0
                outgoing=0
                """.formatted(START));
        var alerts = new ArrayList<AprsNotifications.Alert>();
        var store = new BroadcastStore(file, clock, alerts::add);
        store.restore();
        assertEquals(Map.of("ALL", true, "CQ", false, "QST", true, "SKYWARN", true), store.snapshot().groups());
        assertFalse(store.snapshot().history().get(0).unread());
        assertTrue(alerts.isEmpty());
        assertThrows(IllegalArgumentException.class, () -> store.configureGroup(null, "qst", true));
    }

    @Test
    public void personalNotificationsFollowAcceptedTextAndPersistWithoutReplaying() throws Exception {
        var file = folder.getRoot().toPath().resolve("messages.bin");
        var events = new ArrayList<MessageService.Entry>();
        var service = new MessageService(file, clock, events::add);
        var route = beacon.content();
        var bot = packet(START, "}ANSRVR>APRS,TCPIP,IGATE*::N1OWN-15 :Member Of HOTG{7");
        service.receiveInternet(bot, route);
        service.receive(bot, route);
        service.receive(packet(START, ":N1OWN-15 :ack7"), route);
        service.receive(packet(START, ":N1OWN-15 :rej7"), route);
        service.receive(packet(START, "}N1OWN-15>APRS,TCPIP,IGATE*::N1OWN-15 :Echo"), route);
        service.receive(packet(START, ":N0OTHER  :Wrong station"), route);
        assertEquals(1, events.size());
        assertEquals("ANSRVR", events.get(0).sender().toString());
        assertTrue(service.history().get(0).unread());
        assertEquals(MessageService.Status.ACK_QUEUED, service.history().get(0).status());

        var reopened = new MessageService(file, clock, events::add);
        reopened.restore();
        assertEquals(1, events.size());
        assertTrue(reopened.history().get(0).unread());
        reopened.markRead(events);
        var cleared = new MessageService(file, clock, events::add);
        cleared.restore();
        assertFalse(cleared.history().get(0).unread());
        assertEquals(MessageService.Status.ACK_QUEUED, cleared.history().get(0).status());
        assertEquals(1, events.size());
    }

    @Test
    public void restoresTheExact080PersonalHistoryFormatWithoutAnIncomingEvent() throws Exception {
        var file = folder.newFile().toPath();
        try (var out = new DataOutputStream(Files.newOutputStream(file))) {
            out.writeInt(0x41504d03);
            out.writeInt(3);
            out.writeInt(60);
            out.writeInt(0);
            out.writeInt(1);
            out.writeBoolean(false);
            out.writeUTF("N0PEER");
            out.writeUTF("N1OWN-15");
            out.writeUTF("A historical text");
            out.writeUTF("");
            out.writeLong(START.toEpochMilli());
            out.writeUTF("RECEIVED");
            out.writeInt(0);
            out.writeLong(START.toEpochMilli());
            out.writeInt(0);
            out.writeInt(1);
            out.writeUTF("N2PEER");
        }
        var store = new MessageService(file, clock, entry -> fail("Restored message alerted"));
        store.restore();
        assertFalse(store.history().get(0).unread());
        assertEquals("A historical text", store.history().get(0).text());
        assertEquals(2, store.conversations().size());
    }

    @Test
    public void groupAndBulletinUnreadFollowExistingDeduplicationAndSubscriptions() throws Exception {
        var file = folder.getRoot().toPath().resolve("broadcasts.properties");
        var alerts = new ArrayList<AprsNotifications.Alert>();
        var store = new BroadcastStore(file, clock, alerts::add);
        store.restore();
        var group = AprsReceiver.decodeTnc2(START, "N0PEER>APRS::CQ       :Test").messageEnvelope();
        store.receiveGroup(group, START);
        store.receiveGroup(group, START.plusSeconds(1));
        store.receiveGroup(group, START.plusSeconds(61));
        store.receiveGroup(AprsReceiver.decodeTnc2(START, "N0PEER>APRS::OTHER    :Test").messageEnvelope(), START);
        var news = new Bulletin(Kind.GENERAL, "1", "", "Net opens at 8");
        store.receive(news, "N0PEER", START, "KISS TCP");
        store.receive(news, "N0PEER", START.plusSeconds(1), "APRS-IS");
        store.receive(news, "N1OWN-15", START, "AGWPE", false);
        var named = new Bulletin(Kind.GROUP, "2", "WX", "Forecast");
        store.receive(named, "N0PEER", START, "AGWPE");
        store.configureBulletins(30, "WX");
        store.receive(new Bulletin(Kind.GROUP, "2", "WX", "New forecast"), "N0PEER", START.plusSeconds(2), "AGWPE");
        assertEquals(List.of(GROUP, GROUP, BULLETIN, BULLETIN), alerts.stream().map(AprsNotifications.Alert::category).toList());
        assertEquals(2, store.snapshot().history().stream().filter(BroadcastStore.GroupMessage::unread).count());
        assertEquals(2, store.snapshot().received().stream().filter(BroadcastStore.Received::unread).count());
        store.markBulletinsRead(store.snapshot().received());
        store.receive(news, "N0PEER", START.plusSeconds(3), "AGWPE");
        assertEquals(0, store.snapshot().received().stream().filter(BroadcastStore.Received::unread).count());
        store.receive(new Bulletin(Kind.GENERAL, "1", "", "Net opens at 9"), "N0PEER", START.plusSeconds(4), "AGWPE");
        var reopened = new BroadcastStore(file, clock, alert -> fail("Restored broadcast alerted"));
        reopened.restore();
        assertEquals(2, reopened.snapshot().history().stream().filter(BroadcastStore.GroupMessage::unread).count());
        assertEquals(1, reopened.snapshot().received().stream().filter(BroadcastStore.Received::unread).count());
        reopened.markGroupsRead(reopened.snapshot().history());
        assertFalse(reopened.snapshot().history().stream().anyMatch(BroadcastStore.GroupMessage::unread));
    }

    @Test
    public void hiddenConversationRemainsUnreadAcrossPluginSessionRestart() throws Exception {
        var directory = folder.getRoot().toPath();
        beacon.save(directory.resolve("beacon.properties"));
        try (var session = new PluginSession(directory, clock)) {
            session.start();
            session.broadcastAction(() -> "").get(5, TimeUnit.SECONDS);
            SwingUtilities.invokeAndWait(() -> {
                var panel = new AprsMessagesPanel(session, () -> {});
                panel.openManualConversation("N0CALL-9");
                session.receive(1, packet(START, ":N1OWN-15 :New personal"));
                session.receive(1, packet(START, ":CQ       :New group"));
                session.receive(1, packet(START, ":BLN1     :New bulletin"));
                panel.refresh();
            });
            session.broadcastAction(() -> "").get(5, TimeUnit.SECONDS);
            assertEquals(2, session.unreadMessages());
            assertEquals(1, session.unreadBulletins());
        }
        try (var reopened = new PluginSession(directory, clock)) {
            reopened.start();
            reopened.broadcastAction(() -> "").get(5, TimeUnit.SECONDS);
            assertEquals(2, reopened.unreadMessages());
            assertEquals(1, reopened.unreadBulletins());
            var popups = new ArrayList<AprsNotifications.Alert>();
            reopened.notifications.showPending(popups::add);
            assertTrue(popups.isEmpty());
        }
    }

    @Test
    public void notificationPreferencesAreIndependentAndPersist() throws Exception {
        var file = folder.getRoot().toPath().resolve("notifications.properties");
        var sound = new LinkedBlockingQueue<>();
        var popups = new ArrayList<AprsNotifications.Alert>();
        var personal = new AprsNotifications.Alert(PERSONAL, "N0PEER", "N1OWN-15", "Hello", START);
        var group = new AprsNotifications.Alert(GROUP, "N0PEER", "CQ", "Hello group", START);
        var bulletin = new AprsNotifications.Alert(BULLETIN, "N0PEER", "BLN1", "Board", START);
        try (var notifications = new AprsNotifications(file, () -> sound.add(true), new LinuxDesktopNotifications())) {
            assertEquals(new AprsNotifications.Options(true, false, true), notifications.options(PERSONAL));
            assertEquals(new AprsNotifications.Options(false, false, false), notifications.options(GROUP));
            notifications.configure(Map.of(PERSONAL, new AprsNotifications.Options(true, false, true),
                    GROUP, new AprsNotifications.Options(false, true, false), BULLETIN, new AprsNotifications.Options(false, false, false)));
            notifications.accepted(personal);
            notifications.accepted(group);
            notifications.accepted(bulletin);
            notifications.showPending(popups::add);
            assertEquals(List.of(group), popups);
            assertEquals(true, sound.poll(3, TimeUnit.SECONDS));
            assertNull(sound.poll(100, TimeUnit.MILLISECONDS));
        }
        try (var restored = new AprsNotifications(file, () -> fail("Restoring preferences played a sound"), new LinuxDesktopNotifications())) {
            restored.restore();
            assertTrue(restored.options(GROUP).popup());
            assertFalse(restored.options(PERSONAL).popup());
            restored.showPending(alert -> fail("Restoring preferences replayed a popup"));
        }
    }

    @Test
    public void objectDividersRestoreIndependentlyAndIgnoreInvalidOrTinyLayouts() throws Exception {
        var receivedFile = folder.getRoot().toPath().resolve("received.properties");
        var publishedFile = folder.getRoot().toPath().resolve("published.properties");
        Files.writeString(publishedFile, "divider=NaN\n");
        SwingUtilities.invokeAndWait(() -> {
            var received = new ObjectDivider(receivedFile, new JPanel(), new JPanel());
            received.setSize(350, 500);
            received.doLayout();
            assertEquals(294, received.getTopComponent().getHeight(), 4);
            received.setDividerLocation(350);
            received.doLayout();
            int preferred = received.getDividerLocation();
            received.doLayout();
            assertEquals(preferred, received.getDividerLocation());

            var restored = new ObjectDivider(receivedFile, new JPanel(), new JPanel());
            restored.setSize(350, 500);
            restored.doLayout();
            assertEquals(preferred, restored.getDividerLocation());

            var published = new ObjectDivider(publishedFile, new JPanel(), new JPanel());
            published.setSize(30, 5);
            published.doLayout();
            published.setSize(350, 500);
            published.doLayout();
            assertEquals(294, published.getTopComponent().getHeight(), 4);
        });
    }
}
