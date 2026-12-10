package org.takx.aprs.plugin;

import java.awt.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import javax.swing.JSplitPane;

final class ObjectDivider extends JSplitPane {
    private final Path file;
    private final double initial;
    private boolean initialized;
    private boolean layingOut;

    ObjectDivider(Path file, Component list, Component details) {
        super(VERTICAL_SPLIT, list, details);
        this.file = file;
        initial = load(file);
        setResizeWeight(initial);
        setContinuousLayout(false);
        addPropertyChangeListener(DIVIDER_LOCATION_PROPERTY, event -> {
            int span = span();
            int location = getDividerLocation();
            if (initialized && !layingOut && span >= 120 && location >= 0) {
                double ratio = (location - getInsets().top) / (double) span;
                if (ratio >= 0.05 && ratio <= 0.95) save(ratio);
            }
        });
    }

    @Override public void doLayout() {
        layingOut = true;
        try {
            int span = span();
            if (!initialized && span > 0) {
                setDividerLocation(getInsets().top + (int) Math.round(initial * span));
                initialized = true;
            }
            super.doLayout();
        } finally {
            layingOut = false;
        }
    }

    private int span() { return getHeight() - getInsets().top - getInsets().bottom - getDividerSize(); }

    private static double load(Path file) {
        if (Files.exists(file)) {
            var settings = new Properties();
            try (var input = Files.newInputStream(file)) {
                settings.load(input);
                double ratio = Double.parseDouble(settings.getProperty("divider", ""));
                if (ratio >= 0.05 && ratio <= 0.95) return ratio;
            } catch (IOException | IllegalArgumentException ignored) {
                // Use the default when a saved divider cannot be read.
            }
        }
        return 0.60;
    }

    private void save(double ratio) {
        var settings = new Properties();
        settings.setProperty("divider", Double.toString(ratio));
        try {
            AtomicFile.write(file, output -> settings.store(output, "APRS object divider"));
            setResizeWeight(ratio);
        } catch (IOException failure) {
            System.getLogger(ObjectDivider.class.getName()).log(System.Logger.Level.WARNING,
                    "Could not save APRS object divider", failure);
        }
    }
}
