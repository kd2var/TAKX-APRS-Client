package org.takx.aprs.plugin;

import java.awt.EventQueue;
import java.awt.FlowLayout;
import java.util.concurrent.CompletableFuture;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;

final class BroadcastUi {
    static JPanel row() { return new JPanel(new FlowLayout(FlowLayout.LEADING)); }

    static JButton button(JPanel row, String label, Runnable action) {
        var button = new JButton(label);
        button.addActionListener(event -> action.run());
        row.add(button);
        return button;
    }

    static void report(CompletableFuture<String> operation, JLabel status, Runnable done) {
        operation.whenComplete((result, failure) -> EventQueue.invokeLater(() -> {
            Throwable problem = failure;
            while (problem != null && problem.getCause() != null) problem = problem.getCause();
            status.setText(problem == null ? result : problem.getMessage());
            if (problem == null) done.run();
        }));
    }

    private BroadcastUi() {}
}
