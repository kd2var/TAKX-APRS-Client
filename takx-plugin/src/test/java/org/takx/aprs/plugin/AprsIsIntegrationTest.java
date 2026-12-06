package org.takx.aprs.plugin;

import java.io.IOException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.JCheckBox;
import javax.swing.JPasswordField;
import javax.swing.SwingUtilities;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.receive.AprsReceiver;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;

public class AprsIsIntegrationTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void transmitMatrixNeverLetsOneFailurePreventTheOther() {
        var writes = new AtomicInteger();
        PublicationDispatch.Send send = () -> { writes.incrementAndGet(); return true; };
        PublicationDispatch.Send fail = () -> { throw new IOException(); };
        var disabled = PublicationDispatch.send(send, send, false, Runnable::run, () -> {});
        assertTrue(disabled.radio());
        assertFalse(disabled.internet());
        assertEquals(1, writes.get());
        var both = PublicationDispatch.send(send, send, true, Runnable::run, () -> {});
        assertTrue(both.radio() && both.internet());
        var onlineOnly = PublicationDispatch.send(fail, send, true, Runnable::run, () -> {});
        assertFalse(onlineOnly.radio());
        assertTrue(onlineOnly.internet());
        var offline = PublicationDispatch.send(send, fail, true, Runnable::run, () -> {});
        assertTrue(offline.radio());
        assertFalse(offline.internet());
        assertTrue(offline.detail().contains("APRS-IS: failed"));
        assertFalse(PublicationDispatch.send(send, () -> false, true, Runnable::run, () -> {}).internet());
    }

    @Test
    public void numberedInternetTextDoesNotQueueRfAckButLaterRfCopyDoes() throws Exception {
        var clock = Clock.fixed(START, ZoneOffset.UTC);
        var service = new MessageService(folder.getRoot().toPath().resolve("messages.bin"), clock);
        var beacon = new BeaconSettings("N1OWN", 15, false, 600, '/', '>', null, "", "APZTKX", "");
        String information = ":N1OWN-15 :Same text{42";
        var internet = AprsReceiver.decodeTnc2(START, "N0CALL-9>APRS,TCPIP*,qAC,SERVER:" + information);
        service.receiveInternet(internet, beacon.content());
        assertEquals(MessageService.Status.RECEIVED, service.history().get(0).status());
        service.receive(Phase4DataTest.packet(START, information), beacon.content());
        assertEquals(1, service.history().size());
        assertEquals(MessageService.Status.ACK_QUEUED, service.history().get(0).status());
    }

    @Test
    public void disabledOptInOverridesStartupAndPasswordVisibilityFollowsTransmit() throws Exception {
        var dir = folder.getRoot().toPath();
        var prefs = new AprsIsSettings(false, true, false, "noam.aprs2.net", 14580, "", 100, null);
        prefs.save(dir.resolve("aprs-is.properties"));
        try (var session = new PluginSession(dir, Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            assertEquals("Disabled", session.internetStatus());
            assertThrows(IllegalStateException.class, session::connectInternet);
            assertEquals(prefs, session.internetSettings());
            SwingUtilities.invokeAndWait(() -> {
                var panel = new AprsIsPanel(session);
                var password = find(panel, JPasswordField.class, "");
                var enabled = find(panel, JCheckBox.class, "Enable APRS-IS");
                var transmit = find(panel, JCheckBox.class, "Enable APRS-IS Transmit");
                assertFalse(transmit.isVisible());
                enabled.doClick(0);
                assertTrue(transmit.isVisible());
                assertFalse(password.getParent().isVisible());
                transmit.doClick(0);
                assertTrue(password.getParent().isVisible());
                assertTrue(session.internetSettings().automatic());
                transmit.doClick(0);
                assertFalse(password.getParent().isVisible());
            });
        }
    }

    private static <T extends java.awt.Component> T find(java.awt.Container container, Class<T> type, String label) {
        for (var child : container.getComponents()) {
            if (type.isInstance(child) && (!(child instanceof JCheckBox check) || label.equals(check.getText()))) {
                return type.cast(child);
            }
            if (child instanceof java.awt.Container nested) {
                var found = find(nested, type, label);
                if (found != null) return found;
            }
        }
        return null;
    }
}
