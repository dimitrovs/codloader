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

package net.rim.device.api.ui;

import java.awt.FontMetrics;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.Map;

public class Font {
    // values match the documented RIM constants (apps inline them)
    public static final int PLAIN = 0;
    public static final int BOLD = 1;
    public static final int ITALIC = 2;
    public static final int UNDERLINED = 4;
    public static final int DOTTED_UNDERLINED = 8;
    public static final int BROKEN_LINE_UNDERLINED = 16;
    public static final int STRIKE_THROUGH = 32;
    public static final int EXTRA_BOLD = 64;
    public static final int WAVY_UNDERLINED = 128;

    public static final int ANTIALIAS_DEFAULT = 0;
    public static final int ANTIALIAS_NONE = 1;
    public static final int ANTIALIAS_STANDARD = 2;
    public static final int ANTIALIAS_SUBPIXEL = 3;
    public static final int ANTIALIAS_LOW_RES = 4;

    // height units for derive(style, height, units); real API uses Ui.UNITS_*
    public static final int UNITS_px = Ui.UNITS_px;
    public static final int UNITS_pt = Ui.UNITS_pt;

    private static final BufferedImage SCRATCH = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
    private static Font defaultFont;

    /** Default system font height on the 9930 (8 pt at its 287 dpi). */
    private static final int DEFAULT_HEIGHT = 32;
    /**
     * A BlackBerry font "height" is the full line height; the em size the
     * rasterizer uses is 5/6 of it (a 36 px font draws 30 px-em glyphs).
     */
    private static final float EM_PER_HEIGHT = 1 / 1.2f;

    final java.awt.Font awtFont;
    private final FontMetrics metrics;
    private final int style;
    private final String family;
    /** Requested BlackBerry height, or 0 when using plain AWT metrics (no system fonts). */
    private final int height;

    private static final Map<String, Font> cache = new HashMap<>();

    Font(java.awt.Font awtFont, int style, String family, int height) {
        this.awtFont = awtFont;
        this.style = style;
        this.family = family;
        this.height = height;
        java.awt.Graphics2D g = SCRATCH.createGraphics();
        this.metrics = g.getFontMetrics(awtFont);
        g.dispose();
    }

    public static synchronized Font getDefault() {
        if (defaultFont == null) {
            defaultFont = dev.codloader.runtime.SystemAssets.available()
                    ? create("BBAlpha Sans", PLAIN, DEFAULT_HEIGHT)
                    : new Font(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, 16), PLAIN,
                            java.awt.Font.SANS_SERIF, 0);
        }
        return defaultFont;
    }

    /**
     * Bundled font for a family/style. Everything maps onto Noto Sans, the
     * closest openly licensed match for the device's sans-serif; "Condensed"
     * families use its condensed width.
     */
    private static java.awt.Font systemFont(String family, int style) {
        String f = family == null ? "" : family.toLowerCase();
        boolean condensed = f.contains("condensed");
        boolean bold = (style & (BOLD | EXTRA_BOLD)) != 0, italic = (style & ITALIC) != 0;
        String name = condensed ? (bold && italic ? "NotoSans-CondensedBoldItalic" : bold ? "NotoSans-CondensedBold"
                        : italic ? "NotoSans-CondensedItalic" : "NotoSans-Condensed")
                : bold && italic ? "NotoSans-BoldItalic" : bold ? "NotoSans-Bold" : italic ? "NotoSans-Italic" : "NotoSans-Regular";
        java.awt.Font font = dev.codloader.runtime.SystemAssets.font(name);
        return font != null ? font : dev.codloader.runtime.SystemAssets.font("NotoSans-Regular");
    }

    static Font create(String family, int style, int height) {
        String key = style + "/" + height + "/" + family;
        synchronized (cache) {
            return cache.computeIfAbsent(key, k -> {
                java.awt.Font sys = systemFont(family, style);
                java.awt.Font f;
                if (sys != null) {
                    f = sys.deriveFont(height * EM_PER_HEIGHT);
                } else {
                    int awtStyle = 0;
                    if ((style & (BOLD | EXTRA_BOLD)) != 0) awtStyle |= java.awt.Font.BOLD;
                    if ((style & ITALIC) != 0) awtStyle |= java.awt.Font.ITALIC;
                    f = new java.awt.Font(family, awtStyle, height);
                }
                Map<java.awt.font.TextAttribute, Object> attrs = new HashMap<>();
                // the device rasterizer applies the fonts' kern tables
                if (sys != null) attrs.put(java.awt.font.TextAttribute.KERNING, java.awt.font.TextAttribute.KERNING_ON);
                if ((style & (UNDERLINED | DOTTED_UNDERLINED | BROKEN_LINE_UNDERLINED | WAVY_UNDERLINED)) != 0) {
                    attrs.put(java.awt.font.TextAttribute.UNDERLINE, java.awt.font.TextAttribute.UNDERLINE_ON);
                }
                if ((style & STRIKE_THROUGH) != 0) {
                    attrs.put(java.awt.font.TextAttribute.STRIKETHROUGH, java.awt.font.TextAttribute.STRIKETHROUGH_ON);
                }
                if (!attrs.isEmpty()) f = f.deriveFont(attrs);
                return new Font(f, style, family, sys != null ? height : 0);
            });
        }
    }

    public Font derive(int style) {
        return derive(style, getHeight());
    }

    /** codloader-internal: this font with its glyphs squeezed horizontally (banner clock). */
    public Font narrowed(float xScale) {
        String key = style + "/" + height + "/" + family + "/x" + xScale;
        synchronized (cache) {
            return cache.computeIfAbsent(key, k -> new Font(
                    awtFont.deriveFont(java.awt.geom.AffineTransform.getScaleInstance(xScale, 1)), style, family, height));
        }
    }

    public Font derive(int style, int height) {
        return create(family, style, height);
    }

    public Font derive(int style, int height, int units) {
        return derive(style, Ui.convertSize(height, units, Ui.UNITS_px));
    }

    public Font derive(int style, int height, int units, int antialiasMode, int effects) {
        return derive(style, height, units);
    }

    /** Sets the application default font (deprecated in the real API). */
    public static synchronized void setDefaultFont(Font font) {
        if (font != null) defaultFont = font;
    }

    public int getStyle() { return style; }
    public boolean isBold() { return (style & BOLD) != 0; }
    public boolean isItalic() { return (style & ITALIC) != 0; }
    public boolean isPlain() { return style == PLAIN; }
    public boolean isUnderlined() {
        return (style & (UNDERLINED | DOTTED_UNDERLINED | BROKEN_LINE_UNDERLINED | WAVY_UNDERLINED)) != 0;
    }
    public int getAntialiasMode() { return ANTIALIAS_DEFAULT; }

    public int getHeight() { return height > 0 ? height : metrics.getHeight(); }
    /**
     * Baseline offset. The system fonts carry inconsistent ascent metrics
     * (regular and bold differ), so for them it is derived from the font
     * height the way the device rasterizer places text: 4/5 of the height.
     */
    public int getAscent() { return height > 0 ? Math.round(height * 0.8f) : metrics.getAscent(); }
    public int getDescent() { return height > 0 ? height - getAscent() : metrics.getDescent(); }
    public int getLeading() { return height > 0 ? 0 : metrics.getLeading(); }
    /** Baseline position in pixels from the top: getBaseline() - getAscent() = top leading. */
    public int getBaseline() { return getLeading() + getAscent(); }

    // getBounds = max(advance width, inked width); the advance is a close approximation here
    public int getBounds(String text) { return getAdvance(text); }
    public int getBounds(String text, int start, int length) { return getAdvance(text, start, length); }
    public int getBounds(StringBuffer text) { return text == null ? 0 : getAdvance(text.toString()); }
    public int getBounds(StringBuffer text, int start, int length) { return getAdvance(text, start, length); }
    public int getBounds(char c) { return getAdvance(c); }
    public int getBounds(char[] text, int start, int length) { return getAdvance(text, start, length); }

    public int getHeight(int units) { return getHeight(); }

    public int getAdvance(String text) {
        if (text == null) return 0;
        return deviceLayout() ? run(text).advance : metrics.stringWidth(text);
    }
    public int getAdvance(String text, int start, int length) {
        return getAdvance(text.substring(start, start + length));
    }
    public int getAdvance(StringBuffer text, int start, int length) {
        return getAdvance(text.substring(start, start + length));
    }
    public int getAdvance(char c) { return getAdvance(String.valueOf(c)); }
    public int getAdvance(char[] text, int start, int length) {
        return getAdvance(new String(text, start, length));
    }

    public FontFamily getFontFamily() {
        try {
            return FontFamily.forName(family);
        } catch (ClassNotFoundException e) {
            return null;   // never thrown by the shim
        }
    }

    public String toString() { return family; }

    java.awt.FontMetrics metrics() { return metrics; }

    // ---- device-style text layout (system fonts only) ----
    // The device positions glyphs on whole pixels using hinted advances plus
    // kerning, but draws the glyph shapes unhinted. Java2D ties hinting to
    // fractional metrics, so the two are combined by hand: positions from a
    // hinted layout are applied to an unhinted glyph vector.

    static final java.awt.font.FontRenderContext HINTED =
            new java.awt.font.FontRenderContext(null, true, false);
    static final java.awt.font.FontRenderContext UNHINTED =
            new java.awt.font.FontRenderContext(null, true, true);

    static final class Run {
        final java.awt.font.GlyphVector glyphs;
        final int advance;
        Run(java.awt.font.GlyphVector glyphs, int advance) { this.glyphs = glyphs; this.advance = advance; }
    }

    private final Map<String, Run> runs = new HashMap<>();

    /** True when text should be drawn through {@link #run}. */
    boolean deviceLayout() { return height > 0; }

    Run run(String text) {
        synchronized (runs) {
            Run r = runs.get(text);
            if (r != null) return r;
            char[] chars = text.toCharArray();
            java.awt.font.GlyphVector hinted = awtFont.layoutGlyphVector(HINTED, chars, 0, chars.length,
                    java.awt.Font.LAYOUT_LEFT_TO_RIGHT);
            java.awt.font.GlyphVector shapes = awtFont.layoutGlyphVector(UNHINTED, chars, 0, chars.length,
                    java.awt.Font.LAYOUT_LEFT_TO_RIGHT);
            int n = Math.min(hinted.getNumGlyphs(), shapes.getNumGlyphs());
            for (int i = 0; i < n; i++) {
                java.awt.geom.Point2D p = hinted.getGlyphPosition(i);
                shapes.setGlyphPosition(i, new java.awt.geom.Point2D.Float(Math.round(p.getX()), 0));
            }
            int advance = (int) Math.round(hinted.getGlyphPosition(hinted.getNumGlyphs()).getX());
            r = new Run(shapes, advance);
            if (runs.size() >= 512) runs.clear();
            runs.put(text, r);
            return r;
        }
    }
}
