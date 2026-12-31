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

import dev.codloader.runtime.SystemAssets;

import java.awt.image.BufferedImage;

/**
 * The BlackBerry 7 look for the standard controls, drawn with the real theme
 * artwork (see {@link SystemAssets}). codloader-internal, not part of the RIM
 * API. All measurements were taken from the 9930 simulator (640x480).
 */
public final class Theme {
    /** Popup box: screen margin, and content inset from the box image's edge. */
    public static final int POPUP_SCREEN_MARGIN = 32;
    public static final int POPUP_LEFT = 20, POPUP_TOP = 20, POPUP_RIGHT = 20, POPUP_BOTTOM = 23;
    public static final int POPUP_TEXT = 0xFFFFFF;
    public static final int SEPARATOR = 0x878787;

    /** Button image: text sits this far inside the image rect. */
    public static final int BUTTON_PAD_X = 20, BUTTON_PAD_TOP = 12, BUTTON_PAD_BOTTOM = 13;
    public static final int BUTTON_TEXT = 0x202121, BUTTON_TEXT_FOCUS = 0xFFFFFF;
    public static final int ARROW_WIDTH = 20;

    /** Row highlight behind a focused checkbox / list row. */
    public static final int FOCUS_TOP = 0x088FF0, FOCUS_BOTTOM = 0x1666DC;

    /** Fill a rect with the vertical focus gradient. */
    public static void fillFocus(Graphics g, int x, int y, int w, int h) {
        int saved = g.getColor();
        for (int i = 0; i < h; i++) {
            int t = h > 1 ? i * 256 / (h - 1) : 0;
            int c = 0;
            for (int shift = 16; shift >= 0; shift -= 8) {
                int a = (FOCUS_TOP >> shift) & 0xFF, b = (FOCUS_BOTTOM >> shift) & 0xFF;
                c |= ((a * (256 - t) + b * t) >> 8) << shift;
            }
            g.setColor(c);
            g.fillRect(x, y + i, w, 1);
        }
        g.setColor(saved);
    }

    /** The drop-down arrow sits this far below the top of a button image. */
    public static final int ARROW_TOP = 24;

    private static Boolean on;

    /** True when the bundled fonts are available; otherwise controls draw plainly. */
    public static synchronized boolean on() {
        if (on == null) on = SystemAssets.available();
        return on;
    }

    public static BufferedImage image(String name) { return SystemAssets.image(name); }

    /** Height of a one-line button or choice row for a font. */
    public static int buttonHeight(Font font) {
        return font.getHeight() + BUTTON_PAD_TOP + BUTTON_PAD_BOTTOM;
    }

    /**
     * Button, popup and menu frames use the theme module's artwork when it has
     * been extracted, and are otherwise drawn in code to the same shape.
     */
    public static void drawButton(Graphics g, int x, int y, int w, int h, boolean focus) {
        BufferedImage img = image(focus ? "border_button~focus.png" : "border_button.png");
        if (img != null) { g.drawNinePatch(img, x, y, w, h, 14, 30, 14, 12); return; }
        g.drawAwtImage(shape(w, h, 3, 8, focus ? 0xFF098CEE : 0xFFEDEDEE, focus ? 0xFF1766DB : 0xFFB9BBBD,
                focus ? 0xFF004099 : 0xFF666A70), x, y, 0, 0, w, h);
    }

    public static void drawPopup(Graphics g, int w, int h) {
        BufferedImage img = image("border_popup.png");
        if (img != null) { g.drawNinePatch(img, 0, 0, w, h, 16, 14, 16, 18); return; }
        g.drawAwtImage(shape(w, h, 4, 12, 0xFF212429, 0xFF212429, 0xFF4D5154), 0, 0, 0, 0, w, h);
    }

    public static void drawInplaceFrame(Graphics g, int w, int h) {
        BufferedImage frame = image("border_inplace.png");
        if (frame != null) g.drawNinePatch(frame, 0, 0, w, h, 9, 9, 9, 9);
        else drawPanel(g, 0, 0, w, h, 6);
    }

    public static void drawMenuFrame(Graphics g, int w, int h) {
        BufferedImage frame = image("border_menu.png");
        if (frame != null) g.drawNinePatch(frame, -4, -2, w + 7, h + 40, 16, 16, 16, 16);
        else drawPanel(g, -12, 0, w + 12, h + 40, 12);
    }

    public static net.rim.device.api.system.Bitmap dialogIcon(String name) {
        BufferedImage img = on() ? SystemAssets.icon(name) : null;
        if (img == null) return null;
        BufferedImage box = new BufferedImage(80, 80, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = box.createGraphics();
        g.drawImage(img, (80 - img.getWidth()) / 2, (80 - img.getHeight()) / 2, null);
        g.dispose();
        return new net.rim.device.api.system.Bitmap(box);
    }

    /** A panel like the menu's: dark, with a light edge (drawn in code). */
    public static void drawPanel(Graphics g, int x, int y, int w, int h, int radius) {
        g.drawAwtImage(shape(w, h, 0, radius, 0xFF212429, 0xFF212429, 0xFF4D5154), x, y, 0, 0, w, h);
    }

    /** Rounded highlight in the focus gradient (drawn in code). */
    public static void drawFocus(Graphics g, int x, int y, int w, int h, int radius) {
        g.drawAwtImage(shape(w, h, 0, radius, 0xFF000000 | FOCUS_TOP, 0xFF000000 | FOCUS_BOTTOM, 0), x, y, 0, 0, w, h);
    }

    private static final java.util.Map<String, BufferedImage> shapes = new java.util.HashMap<>();

    /** A rounded rectangle with a vertical gradient and optional 1 px edge, inset from the image box. */
    private static synchronized BufferedImage shape(int w, int h, int inset, int radius, int top, int bottom, int edge) {
        String key = w + "x" + h + "/" + inset + "/" + radius + "/" + top + "/" + bottom + "/" + edge;
        return shapes.computeIfAbsent(key, k -> {
            if (shapes.size() > 64) shapes.clear();
            BufferedImage img = new BufferedImage(Math.max(1, w), Math.max(1, h), BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = img.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            java.awt.geom.RoundRectangle2D r = new java.awt.geom.RoundRectangle2D.Float(
                    inset + 0.5f, inset + 0.5f, w - 2 * inset - 1, h - 2 * inset - 1, radius * 2, radius * 2);
            g.setPaint(new java.awt.GradientPaint(0, inset, new java.awt.Color(top, true), 0, h - inset, new java.awt.Color(bottom, true)));
            g.fill(r);
            if (edge != 0) { g.setPaint(new java.awt.Color(edge, true)); g.draw(r); }
            g.dispose();
            return img;
        });
    }

    public static final int CHECK_SIZE = 32;

    /** Checkbox, drawn in code: a rounded box (blue when focused) with a tick when checked. */
    public static void drawCheck(Graphics g, int x, int y, boolean checked, boolean focus) {
        String key = "check/" + checked + "/" + focus;
        BufferedImage img;
        synchronized (Theme.class) {
            img = shapes.computeIfAbsent(key, k -> {
                BufferedImage b = new BufferedImage(CHECK_SIZE, CHECK_SIZE, BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D d = b.createGraphics();
                d.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                java.awt.geom.RoundRectangle2D box = new java.awt.geom.RoundRectangle2D.Float(2.5f, 2.5f, 26, 26, 7, 7);
                d.setPaint(new java.awt.GradientPaint(0, 3, new java.awt.Color(focus ? 0x1A8DEE : 0xF2F3F3), 0, 29,
                        new java.awt.Color(focus ? 0x1766DB : 0xC2C4C6)));
                d.fill(box);
                d.setPaint(new java.awt.Color(focus ? 0x004099 : 0x7C8086));
                d.draw(box);
                if (checked) {
                    d.setStroke(new java.awt.BasicStroke(3.4f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND));
                    d.setPaint(new java.awt.Color(focus ? 0xFFFFFF : 0x0A52B8));
                    java.awt.geom.Path2D tick = new java.awt.geom.Path2D.Float();
                    tick.moveTo(8.5, 16.5); tick.lineTo(13.5, 21.5); tick.lineTo(23, 10);
                    d.draw(tick);
                }
                d.dispose();
                return b;
            });
        }
        g.drawAwtImage(img, x, y, 0, 0, CHECK_SIZE, CHECK_SIZE);
    }

    /** Drop-down arrow, drawn in code: a small downward triangle in the 20x8 arrow box. */
    public static void drawArrow(Graphics g, int x, int y, boolean focus) {
        String key = "arrow/" + focus;
        BufferedImage img;
        synchronized (Theme.class) {
            img = shapes.computeIfAbsent(key, k -> {
                BufferedImage b = new BufferedImage(ARROW_WIDTH, 8, BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D d = b.createGraphics();
                d.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                java.awt.geom.Path2D t = new java.awt.geom.Path2D.Float();
                t.moveTo(8, 0.5); t.lineTo(20, 0.5); t.lineTo(14, 6.5); t.closePath();
                d.setPaint(new java.awt.Color(focus ? 0xFFFFFF : 0x202121));
                d.fill(t);
                d.dispose();
                return b;
            });
        }
        g.drawAwtImage(img, x, y, 0, 0, ARROW_WIDTH, 8);
    }

    /** Labels of choice-style rows are shown with a trailing colon on the device. */
    public static String fieldLabel(String label) {
        if (label == null || label.isEmpty() || label.endsWith(":")) return label == null ? "" : label;
        return label + ":";
    }

    /** Draw text centred in [x, x+width); control labels round the odd pixel to the right. */
    public static void drawCentered(Graphics g, String text, int x, int y, int width) {
        g.drawText(text, x + (width - g.getFont().getAdvance(text) + 1) / 2, y);
    }

    private Theme() {}
}
