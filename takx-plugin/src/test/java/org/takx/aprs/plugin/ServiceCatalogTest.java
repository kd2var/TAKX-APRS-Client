package org.takx.aprs.plugin;

import java.awt.Component;
import java.awt.Container;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.takx.aprs.core.AprsMessage;
import org.takx.aprs.core.Ax25Decoder;

import static org.junit.Assert.*;
import static org.takx.aprs.plugin.Phase4DataTest.START;
import static org.takx.aprs.plugin.Phase4DataTest.packet;

public class ServiceCatalogTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void selectorPopulatesExistingConversationAndPreservesDraftAcrossModes() throws Exception {
        try (var session = new PluginSession(folder.getRoot().toPath(), Clock.fixed(START, ZoneOffset.UTC))) {
            session.start();
            SwingUtilities.invokeAndWait(() -> {
                var panel = new AprsMessagesPanel(session, () -> {});
                var combos = children(panel, JComboBox.class);
                var service = combos.stream().filter(combo -> "Manual messaging".equals(combo.getItemAt(0)))
                        .findFirst().orElseThrow();
                var destination = combos.stream().filter(combo -> combo.getItemCount() == 0).findFirst().orElseThrow();
                var draft = children(panel, JTextField.class).stream().filter(field ->
                        "APRS message text".equals(field.getAccessibleContext().getAccessibleName())).findFirst().orElseThrow();
                panel.openManualConversation("N0CALL-9");
                draft.setText("Unsent text");
                for (var entry : ServiceCatalog.SERVICES) {
                    service.setSelectedItem(entry);
                    assertEquals(entry.destination(), destination.getSelectedItem().toString());
                    assertEquals("Unsent text", draft.getText());
                    assertTrue(entry.help().contains("RF"));
                    assertTrue(entry.documentation().startsWith("https://"));
                }
                service.setSelectedIndex(0);
                assertEquals("N0CALL-9", destination.getSelectedItem().toString());
                assertEquals("Unsent text", draft.getText());
                draft.setText("");
                var weather = ServiceCatalog.SERVICES.get(0);
                service.setSelectedItem(weather);
                assertTrue(panel.insertServiceExample("KSFO metar"));
                draft.setText("KJFK metar");
                assertEquals("KJFK metar", draft.getText());
                var announcement = ServiceCatalog.SERVICES.stream().filter(entry -> entry.destination().equals("ANSRVR"))
                        .findFirst().orElseThrow();
                service.setSelectedItem(announcement);
                assertEquals("ANSRVR", destination.getSelectedItem().toString());
                assertEquals(List.of("?", "? HOTG", "L", "D", "J HOTG", "K HOTG", "U HOTG",
                        "CQ HOTG Checking in from my station"), announcement.examples());
                draft.setText("");
                assertTrue(panel.insertServiceExample("K HOTG"));
                assertEquals("K HOTG", draft.getText());
                var find = ServiceCatalog.SERVICES.stream().filter(entry -> entry.destination().equals("FIND")).findFirst().orElseThrow();
                service.setSelectedItem(find);
                assertEquals("FIND", destination.getSelectedItem().toString());
                assertEquals(List.of("KD2VAR-9"), find.examples());
                draft.setText("");
                assertTrue(panel.insertServiceExample(find.examples().get(0)));
                assertEquals("KD2VAR-9", draft.getText());
                assertTrue(session.messages().history().isEmpty());
                assertTrue(session.broadcasts().history().isEmpty());
            });
        }
    }

    @Test
    public void verifiedServiceTemplatesUseNumberedPersonalWireAndExistingWxbotReplyHandling() throws Exception {
        var service = new MessageService(folder.getRoot().toPath().resolve("messages.bin"),
                Clock.fixed(START, ZoneOffset.UTC));
        var route = new BeaconSettings("N1OWN", 15, false, 600, '/', '>', null, "", "APZTKX", "").content();
        var frames = new ArrayList<String>();
        for (var definition : ServiceCatalog.SERVICES) {
            var to = AprsMessage.stationAddress(definition.destination());
            for (String example : definition.examples()) AprsMessage.encodeText(route, to, example, "99");
            service.queue(route, to, definition.examples().get(0));
        }
        var link = new MessageService.Link() {
            @Override public boolean ready() { return true; }
            @Override public boolean submit(byte[] frame, BooleanSupplier maySubmit) {
                assertTrue(maySubmit.getAsBoolean());
                frames.add(Ax25Decoder.decode(frame).informationText());
                return true;
            }
        };
        for (var definition : ServiceCatalog.SERVICES) service.tick(route, link);
        assertEquals(List.of(":WXBOT    :Boston,MA Saturday full{1", ":WHOIS    :W1AW{2",
                ":SMS      :@2025550142 Meet at the trailhead.{3", ":WLNK-1   :H{4",
                ":REPEAT   :n{5", ":MPAD     :whereami{6", ":ANSRVR   :?{7", ":FIND     :KD2VAR-9{8"), frames);
        service.receive(packet(START, "}WXBOT>APRS,TCPIP,IGATE*::N1OWN-15 :ack1"), route);
        service.receive(packet(START, "}WXBOT>APRS,TCPIP,IGATE*::N1OWN-15 :Weather report"), route);
        assertEquals(MessageService.Status.ACKNOWLEDGED, service.history().get(0).status());
        assertEquals("Weather report", service.history().get(service.history().size() - 1).text());
        service.receive(packet(START, "}FIND>APRS,TCPIP,IGATE*::N1OWN-15 :KD2VAR-9: 8m ago Via N0IGATE"), route);
        var reply = service.history().get(service.history().size() - 1);
        assertEquals("FIND", reply.sender().toString());
        assertTrue(reply.unread());
    }

    private static <T extends Component> List<T> children(Container container, Class<T> type) {
        var result = new ArrayList<T>();
        for (Component child : container.getComponents()) {
            if (type.isInstance(child)) result.add(type.cast(child));
            if (child instanceof Container branch) result.addAll(children(branch, type));
        }
        return result;
    }
}
