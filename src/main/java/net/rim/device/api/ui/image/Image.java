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

package net.rim.device.api.ui.image;

import net.rim.device.api.system.Bitmap;
import net.rim.device.api.ui.Graphics;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

/**
 * Type-agnostic paintable image. Abstract in the real API (instances come from
 * {@link ImageFactory}); this shim wraps a Bitmap directly.
 */
public class Image {
    // real RIM values, same packed-enum scheme as DrawStyle (apps inline these)
    public static final int HCENTER = 4;
    public static final int RIGHT = 5;
    public static final int LEFT = 6;
    public static final int VCENTER = 32;
    public static final int BOTTOM = 40;
    public static final int TOP = 48;

    private final Bitmap bitmap;
    private Bitmap scaled;   // last paint scale cache

    public Image(Bitmap bitmap) {
        this.bitmap = bitmap;
    }

    public Bitmap getBitmap() {
        return bitmap;
    }

    /** codloader-only convenience: intrinsic size. */
    public int getWidth() {
        return bitmap == null ? 0 : bitmap.getWidth();
    }

    public int getHeight() {
        return bitmap == null ? 0 : bitmap.getHeight();
    }

    /** Width of the painted image scaled (aspect-preserving) into the region. */
    public int getWidth(int width, int height) {
        if (width < 1 || height < 1) throw new IllegalArgumentException("region < 1x1");
        int bw = getWidth(), bh = getHeight();
        if (bw <= 0 || bh <= 0) return 0;
        return Math.max(1, (int) Math.round(bw * scale(bw, bh, width, height)));
    }

    /** Height of the painted image scaled (aspect-preserving) into the region. */
    public int getHeight(int width, int height) {
        if (width < 1 || height < 1) throw new IllegalArgumentException("region < 1x1");
        int bw = getWidth(), bh = getHeight();
        if (bw <= 0 || bh <= 0) return 0;
        return Math.max(1, (int) Math.round(bh * scale(bw, bh, width, height)));
    }

    /** Scale to fit (aspect preserved), centered both ways. */
    public void paint(Graphics graphics, int x, int y, int width, int height) {
        paint(graphics, x, y, width, height, HCENTER | VCENTER);
    }

    /** Scale to fit (aspect preserved), aligned per style (TOP/VCENTER/BOTTOM | LEFT/HCENTER/RIGHT). */
    public void paint(Graphics graphics, int x, int y, int width, int height, int style) {
        if (bitmap == null || width < 1 || height < 1) return;
        int bw = bitmap.getWidth(), bh = bitmap.getHeight();
        if (bw <= 0 || bh <= 0) return;
        int sw = getWidth(width, height), sh = getHeight(width, height);
        int dx, dy;
        switch (style & 7) {              // horizontal (DrawStyle packed enum)
            case LEFT: dx = x; break;
            case RIGHT: dx = x + width - sw; break;
            default: dx = x + (width - sw) / 2;
        }
        switch (style & 56) {             // vertical
            case TOP: dy = y; break;
            case BOTTOM: dy = y + height - sh; break;
            default: dy = y + (height - sh) / 2;
        }
        Bitmap src = (sw == bw && sh == bh) ? bitmap : scaled(sw, sh);
        graphics.drawBitmap(dx, dy, sw, sh, src, 0, 0);
    }

    private static double scale(int bw, int bh, int width, int height) {
        return Math.min((double) width / bw, (double) height / bh);
    }

    private Bitmap scaled(int sw, int sh) {
        Bitmap c = scaled;
        if (c == null || c.getWidth() != sw || c.getHeight() != sh) {
            BufferedImage out = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g2 = out.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.drawImage(bitmap.awt(), 0, 0, sw, sh, null);
            g2.dispose();
            scaled = c = new Bitmap(out);
        }
        return c;
    }
}
