package org.takx.aprs.plugin;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import javax.imageio.ImageIO;

import org.takx.aprs.core.AprsDecoder.Symbol;
import gov.tak.api.icons.IUserIcon;

final class AprsIcons {
    private static final String ICON_SET_UID = "f392c210-fb7c-45aa-adf1-b85b9917adf4";
    private static final java.util.regex.Pattern FILENAME =
            java.util.regex.Pattern.compile("table([01])_symbol_([0-9]{2})\\.png");
    private record Key(int table, char code, Character overlay) {}
    private final Map<Key, BufferedImage> images = new HashMap<>();

    // Both caches share the normalized, finite image key space.
    private final Map<BufferedImage, javax.swing.ImageIcon> full = new java.util.IdentityHashMap<>();
    private final Map<BufferedImage, javax.swing.ImageIcon> small = new java.util.IdentityHashMap<>();

    javax.swing.ImageIcon icon(Symbol symbol) {
        return full.computeIfAbsent(image(symbol), javax.swing.ImageIcon::new);
    }

    javax.swing.ImageIcon smallIcon(Symbol symbol) {
        return small.computeIfAbsent(image(symbol), source -> new javax.swing.ImageIcon(
                source.getScaledInstance(24, 24, java.awt.Image.SCALE_SMOOTH)));
    }

    static URL pluginIcon() {
        return Objects.requireNonNull(AprsIcons.class.getResource("/aprs/table0/symbol_29.png"));
    }

    static Symbol pointDropperSymbol(IUserIcon icon) {
        if (icon == null || !ICON_SET_UID.equals(icon.getIconsetUid())) {
            return null;
        }
        return filenameSymbol(icon.getFileName());
    }

    private static Symbol filenameSymbol(String filename) {
        if (filename == null) {
            return null;
        }
        var match = FILENAME.matcher(filename);
        if (!match.matches()) {
            return null;
        }
        int slot = Integer.parseInt(match.group(2));
        if (slot >= 94) {
            return null;
        }
        char table = match.group(1).equals("0") ? '/' : '\\';
        return new Symbol(table, (char) ('!' + slot), null, table);
    }

    static boolean isAprsArchiveUri(java.net.URI uri) {
        return uri != null && "iconset".equals(uri.getScheme())
                && uri.getSchemeSpecificPart().startsWith(ICON_SET_UID + "/");
    }

    static Symbol uriSymbol(java.net.URI uri) {
        if (!isAprsArchiveUri(uri)) {
            return null;
        }
        String[] parts = uri.getSchemeSpecificPart().split("/", -1);
        if (parts.length != 3) {
            return null;
        }
        Symbol symbol = filenameSymbol(parts[2]);
        if (symbol == null) {
            return null;
        }
        String group = symbol.table() == '/' ? "Primary" : "Alternate";
        return group.equals(parts[1]) ? symbol : null;
    }

    static Symbol imageSymbol(BufferedImage image) {
        if (image == null) {
            return null;
        }
        String key = fingerprint(image);
        return Originals.BY_PIXELS.get(key);
    }

    private static final class Originals {
        private static final Map<String, Symbol> BY_PIXELS = load();

        private static Map<String, Symbol> load() {
            var matches = new HashMap<String, Symbol>();
            var seen = new java.util.HashSet<String>();
            for (int table = 0; table < 2; table++) {
                for (int index = 0; index < 96; index++) {
                    try {
                        String key = fingerprint(ImageIO.read(original(table, index)));
                        if (!seen.add(key)) {
                            matches.remove(key);
                        } else if (index < 94) {
                            char symbolTable = table == 0 ? '/' : '\\';
                            matches.put(key, new Symbol(symbolTable, (char) ('!' + index), null, symbolTable));
                        }
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }
            }
            return Map.copyOf(matches);
        }
    }

    private static String fingerprint(BufferedImage image) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            var dimensions = java.nio.ByteBuffer.allocate(8).putInt(image.getWidth()).putInt(image.getHeight());
            digest.update(dimensions.array());
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int pixel = image.getRGB(x, y);
                    if ((pixel >>> 24) == 0) {
                        pixel = 0;
                    }
                    digest.update((byte) (pixel >>> 24));
                    digest.update((byte) (pixel >>> 16));
                    digest.update((byte) (pixel >>> 8));
                    digest.update((byte) pixel);
                }
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    BufferedImage image(Symbol symbol) {
        boolean valid = symbol != null && (symbol.table() == '/' || symbol.table() == '\\')
                && symbol.code() >= '!' && symbol.code() <= '~';
        if (!valid) {
            return images.computeIfAbsent(new Key(0, '>', null), AprsIcons::render);
        }
        Character overlay = symbol.overlay();
        boolean overlayValid = overlay != null && ((overlay >= 'A' && overlay <= 'Z')
                || (overlay >= '0' && overlay <= '9'));
        int table = symbol.table() == '/' ? 0 : 1;
        return images.computeIfAbsent(new Key(table, symbol.code(), table == 1 && overlayValid ? overlay : null),
                AprsIcons::render);
    }

    static URL original(int table, int index) {
        String path = String.format(Locale.ROOT, "/aprs/table%d/symbol_%02d.png", table, index);
        return Objects.requireNonNull(AprsIcons.class.getResource(path), path);
    }

    private static BufferedImage render(Key key) {
        URL path = original(key.table(), key.code() - 33);
        try (var input = path.openStream()) {
            var base = ImageIO.read(input);
            if (base == null) {
                throw new IOException("Invalid APRS icon " + path);
            }
            var image = new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB);
            var graphics = image.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                graphics.drawImage(base, 0, 0, 48, 48, null);
                if (key.overlay() != null) {
                    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    var font = new Font(Font.SANS_SERIF, Font.BOLD, 27);
                    var glyph = font.createGlyphVector(graphics.getFontRenderContext(), key.overlay().toString());
                    var box = glyph.getVisualBounds();
                    var shape = glyph.getOutline((float) (24 - box.getCenterX()), (float) (24 - box.getCenterY()));
                    graphics.setStroke(new BasicStroke(3, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    graphics.setColor(Color.BLACK);
                    graphics.draw(shape);
                    graphics.setColor(Color.WHITE);
                    graphics.fill(shape);
                }
            } finally {
                graphics.dispose();
            }
            return image;
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
