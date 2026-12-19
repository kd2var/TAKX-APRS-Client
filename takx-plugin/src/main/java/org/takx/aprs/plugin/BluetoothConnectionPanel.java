package org.takx.aprs.plugin;

import java.awt.GridLayout;
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingWorker;

import org.takx.aprs.bluetooth.BluezDiscovery;

final class BluetoothConnectionPanel extends JPanel {
    private final JTextField address;
    private final JTextField channel;
    private final JTextField radioPort;
    private final JTextField retry;
    private final JTextField timeout;
    private final JCheckBox enabled;
    private final JCheckBox reconnect;
    private final JComboBox<BluezDiscovery.Device> devices = new JComboBox<>();
    private final JButton scan = new JButton("Discover Devices");
    private final JLabel status = new JLabel("Pair the TNC in Linux Bluetooth settings first.");

    private SwingWorker<List<BluezDiscovery.Device>, Void> discovery;
    private boolean disposed;

    void dispose() {
        disposed = true;
        if (discovery != null) discovery.cancel(true);
    }

    BluetoothConnectionPanel(BluetoothSettings settings) {
        super(new GridLayout(0, 2, 6, 6));
        address = new JTextField(settings.address());
        channel = new JTextField(Integer.toString(settings.channel()));
        radioPort = new JTextField(Integer.toString(settings.radioPort()));
        retry = new JTextField(Integer.toString(settings.retrySeconds()));
        timeout = new JTextField(Integer.toString(settings.timeoutMillis()));
        enabled = new JCheckBox("Connect Automatically", settings.enabled());
        reconnect = new JCheckBox("Reconnect automatically", settings.reconnect());
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        add(scan);
        add(devices);
        row("Bluetooth device address", address);
        row("RFCOMM channel (1–30)", channel);
        row("KISS radio port (0–15)", radioPort);
        row("Retry delay (seconds)", retry);
        row("Connect timeout (milliseconds)", timeout);
        add(enabled);
        add(reconnect);
        add(new JLabel("Classic Bluetooth SPP"));
        add(status);
        devices.addActionListener(event -> {
            if (devices.getSelectedItem() instanceof BluezDiscovery.Device device) {
                address.setText(device.address());
            }
        });
        scan.addActionListener(event -> discover());
    }

    boolean enabled() { return enabled.isSelected(); }

    void setEnabledOnStartup(boolean value) { enabled.setSelected(value); }

    BluetoothSettings settings(boolean active) {
        return new BluetoothSettings(address.getText(), number(channel), number(radioPort), active,
                reconnect.isSelected(), number(retry), number(timeout));
    }

    private static int number(JTextField field) { return Integer.parseInt(field.getText().strip()); }

    private void row(String text, JTextField field) {
        var label = new JLabel(text);
        label.setLabelFor(field);
        add(label);
        add(field);
    }

    private void discover() {
        scan.setEnabled(false);
        status.setText("Scanning for Classic Bluetooth devices…");
        discovery = new SwingWorker<>() {
            @Override protected List<BluezDiscovery.Device> doInBackground() throws Exception {
                return BluezDiscovery.scan();
            }

            @Override protected void done() {
                if (disposed || isCancelled()) return;
                try {
                    var found = get();
                    String previous = address.getText();
                    devices.setModel(new javax.swing.DefaultComboBoxModel<>(found.toArray(BluezDiscovery.Device[]::new)));
                    devices.setSelectedIndex(-1);
                    address.setText(previous);
                    status.setText(found.isEmpty() ? "No devices found. Make the TNC discoverable."
                            : "Select a device, or enter its address.");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    status.setText("Bluetooth discovery interrupted");
                } catch (ExecutionException failure) {
                    status.setText(failure.getCause().getMessage());
                } finally {
                    scan.setEnabled(true);
                }
            }
        };
        discovery.execute();
    }
}
