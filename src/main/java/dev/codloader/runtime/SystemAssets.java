/*
 * This file is part of codloader, a compatibility layer for running
 * BlackBerry OS 7 .cod applications on the JVM.
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details: <https://www.gnu.org/licenses/>.
 */
package dev.codloader.runtime;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Artwork and fonts for the system look. Fonts, icons and the wallpaper are
 * open-source and bundled with codloader. The frames of popups, menus and
 * buttons are optionally taken from the BlackBerry 7 theme module in the
 * library directory, extracted once into a cache directory
 * (-Dcodloader.assets, default ~/.codloader/assets) by a child JVM running
 * {@link ResourceDumpTool}, so nothing of the 10 MB of theme data stays in
 * this process; without it those frames are drawn in code.
 */
public final class SystemAssets {
    private static final String THEME_COD = "net_rim_theme_BlackBerry7_640x480_b.cod";
    /** The same theme's second module: the remaining browser artwork (history icon, focused buttons). */
    private static final String THEME_COD_2 = "net_rim_theme_BlackBerry7_640x480_bs1.cod";
    private static final String STAMP = "extracted-v5";

    private static volatile Path dir;
    private static final Map<String, Object> images = new ConcurrentHashMap<>();
    private static final Map<String, Object> fonts = new ConcurrentHashMap<>();
    private static final Object MISSING = new Object();

    /** Locate (and on first use, build) the asset cache. Safe to call more than once. */
    public static synchronized void init(Path libDir) {
        if (dir != null) return;
        String prop = System.getProperty("codloader.assets");
        Path d = prop != null ? Path.of(prop) : Path.of(System.getProperty("user.home"), ".codloader", "assets");
        try {
            if (!Files.exists(d.resolve(STAMP))) extract(libDir, d);
        } catch (Exception e) {
            System.err.println("[codloader] system assets unavailable (" + e + "); using plain look");
        }
        dir = d;
    }

    private static void extract(Path libDir, Path d) throws Exception {
        long t0 = System.currentTimeMillis();
        Files.createDirectories(d);
        if (Files.exists(libDir.resolve(THEME_COD))) {
            dump(libDir, d.resolve("theme"), libDir.resolve(THEME_COD));
        }
        if (Files.exists(libDir.resolve(THEME_COD_2))) {
            try {
                dump(libDir, d.resolve("theme"), libDir.resolve(THEME_COD_2));
            } catch (Exception e) {
                System.err.println("[codloader] " + THEME_COD_2 + ": " + e);
            }
        }
        Files.writeString(d.resolve(STAMP), libDir.toString());
        System.err.println("[codloader] extracted theme frames to " + d
                + " in " + (System.currentTimeMillis() - t0) + " ms");
    }

    private static void dump(Path libDir, Path out, Path cod) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m", "-Djava.awt.headless=true",
                "-cp", System.getProperty("java.class.path"),
                ResourceDumpTool.class.getName(), libDir.toString(), out.toString(), cod.toString()));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (p.waitFor() != 0) throw new IOException("extracting " + cod.getFileName() + " failed");
    }

    /** A theme image by file name (e.g. "border_button~focus.png"), or null. */
    public static BufferedImage image(String name) {
        Path d = dir;
        if (d == null) return null;
        Object v = images.computeIfAbsent(name, n -> {
            try {
                Path p = d.resolve("theme").resolve(n);
                if (!Files.isRegularFile(p)) return MISSING;
                BufferedImage raw = javax.imageio.ImageIO.read(p.toFile());
                if (raw == null) return MISSING;
                return toArgb(raw);
            } catch (IOException e) {
                return MISSING;
            }
        });
        return v == MISSING ? null : (BufferedImage) v;
    }

    /**
     * Copy a decoded image to ARGB. Greyscale PNGs are copied sample by
     * sample: Java2D treats their grey values as linear light and would
     * brighten them when converting (a dark icon turns mid-grey).
     */
    public static BufferedImage toArgb(BufferedImage raw) {
        int w = raw.getWidth(), h = raw.getHeight();
        BufferedImage argb = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        java.awt.image.ColorModel cm = raw.getColorModel();
        boolean grey = cm.getColorSpace().getType() == java.awt.color.ColorSpace.TYPE_GRAY
                && !(cm instanceof java.awt.image.IndexColorModel) && cm.getComponentSize(0) == 8;
        if (grey) {
            java.awt.image.Raster r = raw.getRaster();
            boolean alpha = r.getNumBands() > 1;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int v = r.getSample(x, y, 0), a = alpha ? r.getSample(x, y, 1) : 255;
                    argb.setRGB(x, y, a << 24 | v << 16 | v << 8 | v);
                }
            }
        } else {
            java.awt.Graphics2D g = argb.createGraphics();
            g.drawImage(raw, 0, 0, null);
            g.dispose();
        }
        return argb;
    }

    /** Decode an image shipped on the classpath (not cached); null if absent. */
    public static BufferedImage bundledImage(String resource) {
        try (java.io.InputStream in = SystemAssets.class.getResourceAsStream(resource)) {
            return in == null ? null : javax.imageio.ImageIO.read(in);
        } catch (IOException e) {
            return null;
        }
    }

    private static final Map<String, Object> bundled = new ConcurrentHashMap<>();

    /**
     * An icon shipped with codloader (the open-source Papirus set under
     * dev/codloader/home/icons), by name without extension; null if absent.
     * No BlackBerry artwork is used for icons.
     */
    public static BufferedImage icon(String name) {
        Object v = bundled.computeIfAbsent(name, n -> {
            try (java.io.InputStream in = SystemAssets.class.getResourceAsStream("/dev/codloader/home/icons/" + n + ".png")) {
                if (in == null) return MISSING;
                BufferedImage raw = javax.imageio.ImageIO.read(in);
                return raw == null ? MISSING : toArgb(raw);
            } catch (IOException e) {
                return MISSING;
            }
        });
        return v == MISSING ? null : (BufferedImage) v;
    }

    /**
     * A bundled font by file base name (e.g. "NotoSans-Bold"), or null. The
     * fonts are Noto Sans, under the SIL Open Font License (see
     * dev/codloader/fonts/OFL.txt); no BlackBerry fonts are used.
     */
    public static java.awt.Font font(String baseName) {
        Object v = fonts.computeIfAbsent(baseName, n -> {
            try (java.io.InputStream in = SystemAssets.class.getResourceAsStream("/dev/codloader/fonts/" + n + ".ttf")) {
                if (in == null) return MISSING;
                return java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, in);
            } catch (Exception e) {
                return MISSING;
            }
        });
        return v == MISSING ? null : (java.awt.Font) v;
    }

    /** True when the bundled fonts can be loaded. */
    public static boolean available() {
        return font("NotoSans-Regular") != null;
    }

    private SystemAssets() {}
}
