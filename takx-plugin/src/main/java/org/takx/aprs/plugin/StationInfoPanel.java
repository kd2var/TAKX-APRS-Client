package org.takx.aprs.plugin;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

import org.takx.aprs.core.Ax25Decoder.Address;
import org.takx.aprs.receive.PacketEvent.WeatherField;
import org.takx.aprs.station.StationRepository.Station;

final class StationInfoPanel extends JPanel {
    private static final long serialVersionUID = 1L;
    private static final String UNREPORTED = "Not reported";
    private static final Duration WEATHER_STALE_AFTER = Duration.ofHours(1);
    private final PluginSession session;
    private final AprsIcons icons;
    private final Function<Station, Double> distance;
    private final Predicate<Station> center;
    private final JLabel heading = new JLabel();
    private final JLabel feedback = new JLabel();
    private final JButton centerButton = new JButton("Center map");
    private final JTextArea details = new JTextArea(22, 44);
    private final JButton messageButton = new JButton("APRS Message");
    private Address selected;

    StationInfoPanel(PluginSession session, AprsIcons icons, Runnable close,
                     Predicate<Station> center, Function<Station, Double> distance) {
        super(new BorderLayout());
        this.session = session;
        this.icons = icons;
        this.center = center;
        this.distance = distance;
        add(heading, BorderLayout.NORTH);
        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        add(new JScrollPane(details));
        var controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        var back = new JButton("Back to stations");
        back.addActionListener(event -> close.run());
        centerButton.addActionListener(event -> {
            var station = session.findStation(selected);
            feedback.setText(station != null && station.position() != null && this.center.test(station)
                    ? "" : "Map view unavailable");
        });
        controls.add(back);
        controls.add(centerButton);
        controls.add(feedback);
        var footer = new JPanel(new BorderLayout());
        var messageActions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        messageButton.setVisible(false);
        messageActions.add(messageButton);
        footer.add(messageActions, BorderLayout.NORTH);
        footer.add(controls, BorderLayout.SOUTH);
        add(footer, BorderLayout.SOUTH);
    }

    void setMessageAction(Consumer<Address> action) {
        messageButton.addActionListener(event -> {
            if (selected != null) {
                action.accept(selected);
            }
        });
        messageButton.setVisible(true);
    }

    void open(Address address) {
        selected = address;
        heading.setText("Station Info — " + address);
        feedback.setText("");
        refresh();
        details.setCaretPosition(0);
    }

    void refresh() {
        if (selected == null) {
            return;
        }
        Station station = session.findStation(selected);
        boolean positioned = station != null && station.position() != null;
        centerButton.setEnabled(positioned);
        heading.setIcon(positioned ? new ImageIcon(icons.image(station.position().symbol())) : null);
        String text = station == null ? "This station is no longer in the retained station list."
                : format(station, session.now(), distance.apply(station), session.stationSettings().units());
        if (!text.equals(details.getText())) {
            int caret = details.getCaretPosition();
            details.setText(text);
            details.setCaretPosition(Math.min(caret, text.length()));
        }
    }

    String currentText() {
        return details.getText();
    }

    static String format(Station station, Instant now, Double miles, StationSettings.Units displayUnits) {
        var output = new StringBuilder("Station identity\n");
        line(output, "Callsign", station.address().callsign());
        line(output, "SSID", station.address().ssid());
        var position = station.position();
        var symbol = position == null ? null : position.symbol();
        line(output, "Classification", symbol != null && symbol.code() == '_'
                || station.weatherTiming().lastReceivedAt() != null || !station.weather().isEmpty() ? "Weather station" : null);
        line(output, "Symbol", symbol == null ? null
                : (symbol.table() == '/' ? "Primary " : "Alternate ") + symbol.table() + symbol.code());
        line(output, "Overlay", symbol == null ? null : symbol.overlay());

        output.append("\nPosition and movement\n");
        line(output, "Latitude", position == null ? null : units(position.latitude(), "%.6f°"));
        line(output, "Longitude", position == null ? null : units(position.longitude(), "%.6f°"));
        line(output, "Position ambiguity", position == null || position.ambiguity() == 0 ? null : position.ambiguity());
        if (miles != null) {
            line(output, "Distance from self", units(miles, "%.1f mi"));
        }
        line(output, "Altitude", units(station.motion().altitudeMetres(), "%.1f m"));
        line(output, "Speed", displayUnits.formatSpeed(station.motion().speedKnots()));
        line(output, "Course", station.motion().courseDegrees() == null ? null : station.motion().courseDegrees() + "°");
        line(output, "Last position received", station.lastPositionAt() == null ? null : LocalTimeDisplay.format(station.lastPositionAt()));
        line(output, "Last heard", LocalTimeDisplay.format(station.lastHeard()));

        output.append("\nWeather\n");
        var timing = station.weatherTiming();
        line(output, "Transmitted timestamp", weatherTime(timing.transmittedTimestamp()));
        line(output, "Latest weather reception", observed(timing.lastReceivedAt(), now));
        weather(output, station, now, WeatherField.TEMPERATURE, "Temperature", 1, "%.0f °F");
        String windUnit = station.weather().get(WeatherField.WIND_SPEED_UNIT);
        weather(output, station, now, WeatherField.WIND_SPEED, "Wind speed", 1,
                windUnit == null ? "%.1f (unit not recorded)" : "kn".equals(windUnit) ? "%.1f kn" : "%.1f mph");
        weather(output, station, now, WeatherField.WIND_DIRECTION, "Wind direction", 1, "%.0f°");
        weather(output, station, now, WeatherField.WIND_GUST, "Wind gust", 1, "%.0f mph");
        weather(output, station, now, WeatherField.HUMIDITY, "Humidity", 1, "%.0f%%");
        weather(output, station, now, WeatherField.BAROMETER, "Barometric pressure", 0.1, "%.1f hPa");
        weather(output, station, now, WeatherField.RAIN_1_HOUR, "Rain in last hour", 0.01, "%.2f in");
        weather(output, station, now, WeatherField.RAIN_24_HOURS, "Rain in last 24 hours", 0.01, "%.2f in");
        weather(output, station, now, WeatherField.RAIN_SINCE_MIDNIGHT, "Rain since midnight", 0.01, "%.2f in");
        weather(output, station, now, WeatherField.LUMINOSITY, "Luminosity", 1, "%.0f W/m²");
        weather(output, station, now, WeatherField.SNOW_24_HOURS, "Snow in last 24 hours", 1, "%.0f in");
        weather(output, station, now, WeatherField.RAW_RAIN_COUNTER, "Raw rain counter", 1, "%.0f counts");

        output.append("\nPacket and digipeater information\n");
        var reception = station.reception();
        line(output, "Destination", reception == null ? null : reception.destination());
        String path = station.path().stream().map(hop -> hop.address().toString() + (hop.repeated() ? "*" : ""))
                .collect(Collectors.joining(", "));
        line(output, "Digipeater path", path.isEmpty() && reception != null ? "Direct" : path);
        line(output, "Last packet type", reception == null ? null : reception.type());
        line(output, "Last packet received", reception == null ? null : LocalTimeDisplay.format(reception.receivedAt()));

        output.append("\nComments and metadata\n");
        line(output, "APRS comment", PacketMonitor.displayText(station.comment()));
        if (station.micE() != null) {
            line(output, "Mic-E status", station.micE().message().name().replace('_', ' '));
            line(output, "Mic-E locator", station.micE().maidenhead());
        }
        if (!station.micETelemetry().isEmpty()) {
            line(output, "Mic-E telemetry", station.micETelemetry());
        }
        if (station.rawTelemetryReport() != null) {
            line(output, "Raw telemetry", PacketMonitor.displayText(station.rawTelemetryReport()));
        }
        return output.toString();
    }

    private static void weather(StringBuilder output, Station station, Instant now, WeatherField field,
                                String label, double scale, String format) {
        String raw = station.weather().get(field);
        String display = null;
        if (raw != null) {
            try {
                double value = Double.parseDouble(raw);
                if (field == WeatherField.HUMIDITY && "00".equals(raw)) {
                    value = 100;
                }
                display = units(value * scale, format);
            } catch (NumberFormatException invalid) {
                display = PacketMonitor.displayText(raw);
            }
            Instant time = station.weatherTiming().fieldTimes().get(field);
            display += time == null ? " — reception time not recorded" : " — " + observed(time, now);
        }
        line(output, label, display);
    }

    private static String observed(Instant time, Instant now) {
        if (time == null) {
            return null;
        }
        return time + (Duration.between(time, now).compareTo(WEATHER_STALE_AFTER) > 0 ? " (stale)" : "");
    }

    private static String weatherTime(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length() == 8) {
            return raw + " (MMDDHHMM UTC)";
        }
        return raw + switch (raw.charAt(raw.length() - 1)) {
            case 'z' -> " (DDHHMM UTC)";
            case '/' -> " (DDHHMM local)";
            case 'h' -> " (HHMMSS UTC)";
            default -> "";
        };
    }

    private static String units(Double value, String format) {
        return value == null ? null : String.format(Locale.ROOT, format, value);
    }

    private static void line(StringBuilder output, String label, Object value) {
        String text = Objects.toString(value, "");
        output.append(label).append(": ").append(text.isBlank() ? UNREPORTED : text).append('\n');
    }
}
