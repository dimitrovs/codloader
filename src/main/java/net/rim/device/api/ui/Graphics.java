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

import dev.codloader.runtime.Device;
import net.rim.device.api.system.Bitmap;
import net.rim.device.api.system.Display;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.GeneralPath;
import java.awt.image.BufferedImage;
import java.util.ArrayDeque;

/** RIM 2D drawing API over Java2D. */
public class Graphics implements DrawStyle {
    // values match the documented RIM constants (apps inline them)
    public static final int BLACK = 0x101010;
    public static final int WHITE = 0xEBEBEB;
    public static final int FULL_BLACK = 0x000000;
    public static final int FULL_WHITE = 0xFFFFFF;

    public static final int ROP_SRC_COPY = -99;
    public static final int ROP_SRCMONOEXPAND_COPY = -98;
    public static final int ROP_SRC_ALPHA = -97;
    public static final int ROP_SRCMONOEXPAND_ALPHA = -96;
    public static final int ROP_CONST_GLOBALALPHA = -95;
    public static final int ROP_SRC_GLOBALALPHA = -94;
    public static final int ROP_SRC_ALPHA_GLOBALALPHA = -93;

    public static final int ROP2_0 = 0;
    public static final int ROP2_DSon = 1;
    public static final int ROP2_DSna = 2;
    public static final int ROP2_Sn = 3;
    public static final int ROP2_SDna = 4;
    public static final int ROP2_Dn = 5;
    public static final int ROP2_DSx = 6;
    public static final int ROP2_DSan = 7;
    public static final int ROP2_DSa = 8;
    public static final int ROP2_DSxn = 9;
    public static final int ROP2_D = 10;
    public static final int ROP2_DSno = 11;
    public static final int ROP2_S = 12;
    public static final int ROP2_SDno = 13;
    public static final int ROP2_DSo = 14;
    public static final int ROP2_1 = 15;

    public static final int DRAWSTYLE_AALINES = 1;
    public static final int DRAWSTYLE_AAPOLYGONS = 2;
    public static final int DRAWSTYLE_ANTIALIASED = 3;
    public static final int DRAWSTYLE_FOCUS = 8;
    public static final int DRAWSTYLE_SELECT = 16;

    public static final byte CURVEDPATH_END_POINT = 0;
    public static final byte CURVEDPATH_QUADRATIC_BEZIER_CONTROL_POINT = 1;
    public static final byte CURVEDPATH_CUBIC_BEZIER_CONTROL_POINT = 2;

    public static final int NO_ROUNDED_RECT_CORNERS = 0;
    public static final int TOP_LEFT_ROUNDED_RECT_CORNER = 1;
    public static final int TOP_RIGHT_ROUNDED_RECT_CORNER = 2;
    public static final int BOTTOM_LEFT_ROUNDED_RECT_CORNER = 4;
    public static final int BOTTOM_RIGHT_ROUNDED_RECT_CORNER = 8;
    public static final int TOP_ROUNDED_RECT_CORNERS = 3;
    public static final int BOTTOM_ROUNDED_RECT_CORNERS = 12;
    public static final int LEFT_ROUNDED_RECT_CORNERS = 5;
    public static final int RIGHT_ROUNDED_RECT_CORNERS = 10;
    public static final int ALL_ROUNDED_RECT_CORNERS = 15;

    // docs: false only for 7100/8700-series devices
    public static final boolean SCREEN_HAS_BORDER = true;

    private final BufferedImage target;
    private int color = 0x000000;
    private int backgroundColor = 0xFFFFFF;
    private int globalAlpha = 255;
    private int drawingStyles = 0;        // DRAWSTYLE_* bitmask
    private int stipple = 0xFFFFFFFF;     // solid lines
    private Font font = Font.getDefault();

    private static final class Ctx {
        int tx, ty;            // translation: field-local (0,0) in device coords
        int cx, cy, cw, ch;    // clip in device coords
        int alpha;             // global alpha saved at push time (popContext restores it)
        Ctx(int tx, int ty, int cx, int cy, int cw, int ch) {
            this.tx = tx; this.ty = ty; this.cx = cx; this.cy = cy; this.cw = cw; this.ch = ch;
        }
    }

    private final ArrayDeque<Ctx> stack = new ArrayDeque<>();
    private Ctx ctx;

    public Graphics(Bitmap bitmap) {
        this.target = bitmap.awt();
        this.ctx = new Ctx(0, 0, 0, 0, target.getWidth(), target.getHeight());
    }

    private Graphics(BufferedImage img) {
        this.target = img;
        this.ctx = new Ctx(0, 0, 0, 0, img.getWidth(), img.getHeight());
    }

    public static Graphics create(Bitmap bitmap) {
        return new Graphics(bitmap);
    }

    public static Graphics forDevice() {
        return new Graphics(Device.get().framebuffer);
    }

    private Graphics2D g2() {
        Graphics2D g = target.createGraphics();
        g.setClip(ctx.cx, ctx.cy, ctx.cw, ctx.ch);
        g.translate(ctx.tx, ctx.ty);
        g.setColor(new Color(color | 0xFF000000, true));
        if (globalAlpha < 255) {
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, globalAlpha / 255f));
        }
        if ((drawingStyles & DRAWSTYLE_ANTIALIASED) != 0) {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        }
        g.setFont(font.awtFont);
        return g;
    }

    // ---- codloader-internal helpers for theme artwork (not part of the RIM API) ----

    /** Draw a w x h region of an AWT image at (dx, dy), honouring clip, origin and global alpha. */
    public void drawAwtImage(java.awt.image.BufferedImage img, int dx, int dy, int sx, int sy, int w, int h) {
        if (img == null || w <= 0 || h <= 0) return;
        Graphics2D g = g2();
        g.drawImage(img, dx, dy, dx + w, dy + h, sx, sy, sx + w, sy + h, null);
        g.dispose();
    }

    /** Draw a whole AWT image scaled to w x h (smooth), honouring clip, origin and global alpha. */
    public void drawScaledAwtImage(java.awt.image.BufferedImage img, int dx, int dy, int w, int h) {
        if (img == null || w <= 0 || h <= 0) return;
        Graphics2D g = g2();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(img, dx, dy, w, h, null);
        g.dispose();
    }

    /**
     * Draw an image stretched to w x h keeping its four corners (l, t, r, b
     * pixels from each edge) unscaled, the way theme borders are drawn.
     */
    public void drawNinePatch(java.awt.image.BufferedImage img, int x, int y, int w, int h,
                              int l, int t, int r, int b) {
        if (img == null || w <= 0 || h <= 0) return;
        int iw = img.getWidth(), ih = img.getHeight();
        if (l + r > w) { l = w / 2; r = w - l; }
        if (t + b > h) { t = h / 2; b = h - t; }
        int[] dxs = {x, x + l, x + w - r, x + w}, sxs = {0, l, iw - r, iw};
        int[] dys = {y, y + t, y + h - b, y + h}, sys = {0, t, ih - b, ih};
        Graphics2D g = g2();
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                if (dxs[col + 1] <= dxs[col] || dys[row + 1] <= dys[row]) continue;
                if (sxs[col + 1] <= sxs[col] || sys[row + 1] <= sys[row]) continue;
                g.drawImage(img, dxs[col], dys[row], dxs[col + 1], dys[row + 1],
                        sxs[col], sys[row], sxs[col + 1], sys[row + 1], null);
            }
        }
        g.dispose();
    }

    // ---- context stack ----

    public boolean pushContext(XYRect rect, int dx, int dy) {
        return pushContext(rect.x, rect.y, rect.width, rect.height, dx, dy);
    }

    /**
     * Clip to rect (in current coords) and shift the origin by (dx, dy).
     * Returns false when the resulting clip is empty.
     */
    public boolean pushContext(int x, int y, int width, int height, int dx, int dy) {
        ctx.alpha = globalAlpha;   // RIM docs: popContext restores the global alpha
        stack.push(ctx);
        int devX = ctx.tx + x, devY = ctx.ty + y;
        int nx = Math.max(ctx.cx, devX);
        int ny = Math.max(ctx.cy, devY);
        int nx2 = Math.min(ctx.cx + ctx.cw, devX + width);
        int ny2 = Math.min(ctx.cy + ctx.ch, devY + height);
        ctx = new Ctx(ctx.tx + dx, ctx.ty + dy, nx, ny, Math.max(0, nx2 - nx), Math.max(0, ny2 - ny));
        return ctx.cw > 0 && ctx.ch > 0;
    }

    public boolean pushRegion(XYRect rect) {
        return pushContext(rect, rect.x, rect.y);
    }

    public boolean pushRegion(XYRect rect, int dx, int dy) {
        return pushContext(rect, rect.x + dx, rect.y + dy);
    }

    public boolean pushRegion(int x, int y, int width, int height, int dx, int dy) {
        return pushContext(x, y, width, height, x + dx, y + dy);
    }

    public void popContext() {
        if (!stack.isEmpty()) {
            ctx = stack.pop();
            globalAlpha = ctx.alpha;
        }
    }

    public int getContextStackSize() {
        return stack.size();
    }

    public void translate(int dx, int dy) {
        ctx.tx += dx;
        ctx.ty += dy;
    }

    public XYRect getClippingRect() {
        return new XYRect(ctx.cx - ctx.tx, ctx.cy - ctx.ty, ctx.cw, ctx.ch);
    }

    public void getAbsoluteClippingRect(XYRect clip) {
        clip.set(ctx.cx, ctx.cy, ctx.cw, ctx.ch);
    }

    public void getDrawingOffset(XYPoint offset) {
        offset.set(ctx.tx, ctx.ty);
    }

    public int getTranslateX() { return ctx.tx; }
    public int getTranslateY() { return ctx.ty; }

    // ---- state ----
    public void setColor(int rgb) { color = rgb & 0xFFFFFF; }
    public int getColor() { return color; }
    public void setBackgroundColor(int rgb) { backgroundColor = rgb & 0xFFFFFF; }
    public int getBackgroundColor() { return backgroundColor; }
    public void setGlobalAlpha(int alpha) { globalAlpha = Math.max(0, Math.min(255, alpha)); }
    public int getGlobalAlpha() { return globalAlpha; }
    public void setFont(Font f) { if (f != null) font = f; }
    public Font getFont() { return font; }
    public void setDrawingStyle(int style, boolean on) {
        if (on) drawingStyles |= style; else drawingStyles &= ~style;
    }
    public boolean isDrawingStyleSet(int style) { return (drawingStyles & style) == style; }
    /** 0x00RRGGBB identity: the backing surface is full 24-bit color. */
    public int getNearestColor(int c) { return c & 0xFFFFFF; }

    // deprecated statics, forwarded to Display
    public static int getNumColors() { return Display.getNumColors(); }
    public static boolean isColor() { return Display.isColor(); }
    public static int getScreenWidth() { return Display.getWidth(); }
    public static int getScreenHeight() { return Display.getHeight(); }
    public static int getScreenHorizontalResolution() { return Display.getHorizontalResolution(); }
    public static int getScreenVerticalResolution() { return Display.getVerticalResolution(); }

    // ---- primitives ----
    public void clear() {
        Graphics2D g = g2();
        g.setComposite(AlphaComposite.Src);   // docs: clear() ignores global alpha
        g.setColor(new Color(backgroundColor | 0xFF000000, true));
        XYRect c = getClippingRect();
        g.fillRect(c.x, c.y, c.width, c.height);
        g.dispose();
    }

    public void clear(XYRect rect) {
        clear(rect.x, rect.y, rect.width, rect.height);
    }

    public void clear(int x, int y, int width, int height) {
        Graphics2D g = g2();
        g.setComposite(AlphaComposite.Src);   // docs: clear() ignores global alpha
        g.setColor(new Color(backgroundColor | 0xFF000000, true));
        g.fillRect(x, y, width, height);
        g.dispose();
    }

    public void fillRect(int x, int y, int width, int height) {
        Graphics2D g = g2();
        g.fillRect(x, y, width, height);
        g.dispose();
    }

    public void drawRect(int x, int y, int width, int height) {
        if (width <= 0 || height <= 0) return;
        Graphics2D g = g2();
        g.drawRect(x, y, width - 1, height - 1);
        g.dispose();
    }

    public void drawLine(int x1, int y1, int x2, int y2) {
        Graphics2D g = g2();
        g.drawLine(x1, y1, x2, y2);
        g.dispose();
    }

    public void drawPoint(int x, int y) {
        drawLine(x, y, x, y);
    }

    public void drawRoundRect(int x, int y, int width, int height, int arcWidth, int arcHeight) {
        if (width <= 0 || height <= 0) return;
        Graphics2D g = g2();
        g.drawRoundRect(x, y, width - 1, height - 1, arcWidth, arcHeight);
        g.dispose();
    }

    public void drawRoundRect(int x, int y, int width, int height, int roundedCorners, int arcWidth, int arcHeight) {
        if (width <= 0 || height <= 0) return;
        Graphics2D g = g2();
        g.draw(roundedRectPath(x, y, width - 1, height - 1, roundedCorners, arcWidth, arcHeight));
        g.dispose();
    }

    public void fillRoundRect(int x, int y, int width, int height, int arcWidth, int arcHeight) {
        if (width <= 0 || height <= 0) return;
        Graphics2D g = g2();
        g.fillRoundRect(x, y, width, height, arcWidth, arcHeight);
        g.dispose();
    }

    public void drawArc(int x, int y, int width, int height, int startAngle, int arcAngle) {
        if (width < 0 || height < 0) return;
        Graphics2D g = g2();
        g.drawArc(x, y, width - 1, height - 1, startAngle, arcAngle);
        g.dispose();
    }

    public void fillArc(int x, int y, int width, int height, int startAngle, int arcAngle) {
        if (width < 0 || height < 0) return;
        Graphics2D g = g2();
        g.fillArc(x, y, width, height, startAngle, arcAngle);
        g.dispose();
    }

    public void drawEllipse(int cx, int cy, int px, int py, int qx, int qy, int startAngle, int endAngle) {
        Graphics2D g = g2();
        int rx = Math.abs(px - cx), ry = Math.abs(qy - cy);
        g.drawOval(cx - rx, cy - ry, rx * 2, ry * 2);
        g.dispose();
    }

    public void fillEllipse(int cx, int cy, int px, int py, int qx, int qy, int startAngle, int arcAngle) {
        Graphics2D g = g2();
        int rx = Math.abs(px - cx), ry = Math.abs(qy - cy);
        g.fillOval(cx - rx, cy - ry, rx * 2, ry * 2);
        g.dispose();
    }

    public void invert(XYRect rect) {
        invert(rect.x, rect.y, rect.width, rect.height);
    }

    /** One's complement of every pixel in the region (clipped). */
    public void invert(int x, int y, int width, int height) {
        int x1 = Math.max(ctx.cx, ctx.tx + x), y1 = Math.max(ctx.cy, ctx.ty + y);
        int x2 = Math.min(ctx.cx + ctx.cw, ctx.tx + x + width);
        int y2 = Math.min(ctx.cy + ctx.ch, ctx.ty + y + height);
        for (int j = y1; j < y2; j++) {
            for (int i = x1; i < x2; i++) {
                target.setRGB(i, j, target.getRGB(i, j) ^ 0x00FFFFFF);
            }
        }
    }

    public boolean copyArea(XYRect region, int dx, int dy) {
        return copyArea(region.x, region.y, region.width, region.height, dx, dy);
    }

    public boolean copyArea(int x, int y, int width, int height, int dx, int dy) {
        Graphics2D g = g2();
        g.copyArea(x, y, width, height, dx, dy);
        g.dispose();
        return true;
    }

    public void drawBitmap(int x, int y, int width, int height, Bitmap bitmap, int left, int top) {
        // RIM clips the source rect to the bitmap; Java2D would stretch instead.
        java.awt.image.BufferedImage img = bitmap.awt();
        if (left < 0) { x -= left; width += left; left = 0; }
        if (top < 0) { y -= top; height += top; top = 0; }
        width = Math.min(width, img.getWidth() - left);
        height = Math.min(height, img.getHeight() - top);
        if (width <= 0 || height <= 0) return;
        Graphics2D g = g2();
        g.drawImage(img,
                x, y, x + width, y + height,
                left, top, left + width, top + height,
                null);
        g.dispose();
    }

    public void drawBitmap(XYRect dest, Bitmap bitmap, int left, int top) {
        drawBitmap(dest.x, dest.y, dest.width, dest.height, bitmap, left, top);
    }

    public void drawARGB(int[] data, int offset, int scanLength, int x, int y, int width, int height) {
        BufferedImage tmp = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        tmp.setRGB(0, 0, width, height, data, offset, scanLength);
        Graphics2D g = g2();
        g.drawImage(tmp, x, y, null);
        g.dispose();
    }

    public void drawRGB(int[] data, int offset, int scanLength, int x, int y, int width, int height) {
        // 0x00RRGGBB source data: opaque, alpha byte ignored
        BufferedImage tmp = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        tmp.setRGB(0, 0, width, height, data, offset, scanLength);
        Graphics2D g = g2();
        g.drawImage(tmp, x, y, null);
        g.dispose();
    }

    // ---- raster ops ----

    public boolean isRopSupported(int rop) {
        switch (rop) {
            case ROP_SRC_COPY: case ROP_SRCMONOEXPAND_COPY:
            case ROP_SRC_ALPHA: case ROP_SRCMONOEXPAND_ALPHA:
            case ROP_CONST_GLOBALALPHA: case ROP_SRC_GLOBALALPHA: case ROP_SRC_ALPHA_GLOBALALPHA:
                return true;
            default:
                return rop >= ROP2_0 && rop <= ROP2_1;   // docs: all ROP2s always supported
        }
    }

    public void rop(int rop, int x, int y, int width, int height, Bitmap source, int left, int top) {
        switch (rop) {
            case ROP2_D:               // nop
                return;
            case ROP2_0: case ROP2_1: {
                int old = color;
                color = (rop == ROP2_0) ? 0x000000 : 0xFFFFFF;
                fillRect(x, y, width, height);
                color = old;
                return;
            }
            case ROP2_Dn:
                invert(x, y, width, height);
                return;
            case ROP_CONST_GLOBALALPHA: // fg color blended with global alpha; g2() applies it
                fillRect(x, y, width, height);
                return;
            case ROP_SRCMONOEXPAND_COPY:
                if (source != null) stampMono(x, y, width, height, source, left, top, false);
                return;
            case ROP_SRCMONOEXPAND_ALPHA:
                if (source != null) stampMono(x, y, width, height, source, left, top, true);
                return;
            default:                   // copy-like ops and unknown rops: neutral source blit
                if (source != null) drawBitmap(x, y, width, height, source, left, top);
        }
    }

    /** Like rop(), but tiles the source bitmap across the destination region. */
    public void tileRop(int rop, int x, int y, int width, int height, Bitmap source, int left, int top) {
        if (source == null) {
            rop(rop, x, y, width, height, null, 0, 0);
            return;
        }
        int bw = source.getWidth(), bh = source.getHeight();
        if (bw <= 0 || bh <= 0) return;
        boolean visible = pushContext(x, y, width, height, 0, 0);
        try {
            if (visible) {
                int sx = ((left % bw) + bw) % bw, sy = ((top % bh) + bh) % bh;
                for (int j = y - sy; j < y + height; j += bh) {
                    for (int i = x - sx; i < x + width; i += bw) {
                        rop(rop, i, j, bw, bh, source, 0, 0);
                    }
                }
            }
        } finally {
            popContext();
        }
    }

    /** Rubber stamp: expand a mono source with the current fore/background colors. */
    private void stampMono(int x, int y, int width, int height, Bitmap source, int left, int top, boolean useAlpha) {
        BufferedImage src = source.awt();
        if (left < 0) { x -= left; width += left; left = 0; }
        if (top < 0) { y -= top; height += top; top = 0; }
        width = Math.min(width, src.getWidth() - left);
        height = Math.min(height, src.getHeight() - top);
        if (width <= 0 || height <= 0) return;
        BufferedImage tmp = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int j = 0; j < height; j++) {
            for (int i = 0; i < width; i++) {
                int p = src.getRGB(left + i, top + j);
                if (useAlpha) {
                    tmp.setRGB(i, j, (p & 0xFF000000) | color);
                } else {
                    int lum = (((p >> 16) & 255) + ((p >> 8) & 255) + (p & 255)) / 3;
                    tmp.setRGB(i, j, 0xFF000000 | (lum < 128 ? color : backgroundColor));
                }
            }
        }
        Graphics2D g = g2();
        g.drawImage(tmp, x, y, null);
        g.dispose();
    }

    // ---- paths ----

    private GeneralPath buildPath(int[] xPts, int[] yPts, byte[] pointTypes, int from, int to, boolean close) {
        GeneralPath p = new GeneralPath(GeneralPath.WIND_EVEN_ODD);
        p.moveTo(xPts[from], yPts[from]);
        int i = from + 1;
        while (i < to) {
            byte t = pointTypes == null ? CURVEDPATH_END_POINT : pointTypes[i];
            if (t == CURVEDPATH_QUADRATIC_BEZIER_CONTROL_POINT) {
                int ex = i + 1 < to ? xPts[i + 1] : xPts[from];
                int ey = i + 1 < to ? yPts[i + 1] : yPts[from];
                p.quadTo(xPts[i], yPts[i], ex, ey);
                i += 2;
            } else if (t == CURVEDPATH_CUBIC_BEZIER_CONTROL_POINT && i + 1 < to) {
                int ex = i + 2 < to ? xPts[i + 2] : xPts[from];
                int ey = i + 2 < to ? yPts[i + 2] : yPts[from];
                p.curveTo(xPts[i], yPts[i], xPts[i + 1], yPts[i + 1], ex, ey);
                i += 3;
            } else {
                p.lineTo(xPts[i], yPts[i]);
                i++;
            }
        }
        if (close) p.closePath();
        return p;
    }

    private GeneralPath buildPaths(int[] xPts, int[] yPts, byte[] pointTypes, int[] offsets, boolean close) {
        GeneralPath all = new GeneralPath(GeneralPath.WIND_EVEN_ODD);
        if (offsets == null) {
            all.append(buildPath(xPts, yPts, pointTypes, 0, xPts.length, close), false);
        } else {
            for (int i = 0; i + 1 < offsets.length; i++) {
                all.append(buildPath(xPts, yPts, pointTypes, offsets[i], offsets[i + 1], close), false);
            }
        }
        return all;
    }

    public void drawFilledPath(int[] xPts, int[] yPts, byte[] pointTypes, int[] offsets) {
        Graphics2D g = g2();
        g.fill(buildPaths(xPts, yPts, pointTypes, offsets, true));
        g.dispose();
    }

    /** Neutral approximation: solid fill (first vertex color, else current color). */
    public void drawShadedFilledPath(int[] xPts, int[] yPts, byte[] pointTypes, int[] colors, int[] offsets) {
        int old = color;
        if (colors != null && colors.length > 0) color = colors[0] & 0xFFFFFF;
        drawFilledPath(xPts, yPts, pointTypes, offsets);
        color = old;
    }

    public void drawOutlinedPath(int[] xPts, int[] yPts, byte[] pointTypes, int[] offsets, boolean closed) {
        Graphics2D g = g2();
        g.draw(buildPaths(xPts, yPts, pointTypes, offsets, closed));
        g.dispose();
    }

    /** Deprecated in the real API: use drawOutlinedPath. */
    public void drawPathOutline(int[] xPts, int[] yPts, byte[] pointTypes, int[] offsets, boolean closed) {
        drawOutlinedPath(xPts, yPts, pointTypes, offsets, closed);
    }

    // ---- gradient rects ----

    public void drawGradientFilledRect(XYRect rect, int startColor, int endColor) {
        drawGradientFilledRect(rect.x, rect.y, rect.width, rect.height, startColor, endColor, false);
    }

    public void drawGradientFilledRect(XYRect rect, int startColor, int endColor, boolean drawBorder) {
        drawGradientFilledRect(rect.x, rect.y, rect.width, rect.height, startColor, endColor, drawBorder);
    }

    public void drawGradientFilledRect(int x, int y, int width, int height, int startColor, int endColor) {
        drawGradientFilledRect(x, y, width, height, startColor, endColor, false);
    }

    public void drawGradientFilledRect(int x, int y, int width, int height, int startColor, int endColor, boolean drawBorder) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException();
        Graphics2D g = g2();
        g.setPaint(new GradientPaint(x, y, new Color(startColor | 0xFF000000, true),
                x, y + height, new Color(endColor | 0xFF000000, true)));
        g.fillRect(x, y, width, height);
        if (drawBorder) {
            g.setPaint(new Color(color | 0xFF000000, true));
            g.drawRect(x, y, width - 1, height - 1);
        }
        g.dispose();
    }

    public void drawGradientFilledRoundedRect(XYRect rect, int startColor, int endColor, int arcWidth, int arcHeight) {
        drawGradientFilledRoundedRect(rect.x, rect.y, rect.width, rect.height, startColor, endColor, false, ALL_ROUNDED_RECT_CORNERS, arcWidth, arcHeight);
    }

    public void drawGradientFilledRoundedRect(XYRect rect, int startColor, int endColor, boolean drawBorder, int arcWidth, int arcHeight) {
        drawGradientFilledRoundedRect(rect.x, rect.y, rect.width, rect.height, startColor, endColor, drawBorder, ALL_ROUNDED_RECT_CORNERS, arcWidth, arcHeight);
    }

    public void drawGradientFilledRoundedRect(XYRect rect, int startColor, int endColor, int roundedCorners, int arcWidth, int arcHeight) {
        drawGradientFilledRoundedRect(rect.x, rect.y, rect.width, rect.height, startColor, endColor, false, roundedCorners, arcWidth, arcHeight);
    }

    public void drawGradientFilledRoundedRect(XYRect rect, int startColor, int endColor, boolean drawBorder, int roundedCorners, int arcWidth, int arcHeight) {
        drawGradientFilledRoundedRect(rect.x, rect.y, rect.width, rect.height, startColor, endColor, drawBorder, roundedCorners, arcWidth, arcHeight);
    }

    public void drawGradientFilledRoundedRect(int x, int y, int width, int height, int startColor, int endColor, int arcWidth, int arcHeight) {
        drawGradientFilledRoundedRect(x, y, width, height, startColor, endColor, false, ALL_ROUNDED_RECT_CORNERS, arcWidth, arcHeight);
    }

    public void drawGradientFilledRoundedRect(int x, int y, int width, int height, int startColor, int endColor, boolean drawBorder, int arcWidth, int arcHeight) {
        drawGradientFilledRoundedRect(x, y, width, height, startColor, endColor, drawBorder, ALL_ROUNDED_RECT_CORNERS, arcWidth, arcHeight);
    }

    public void drawGradientFilledRoundedRect(int x, int y, int width, int height, int startColor, int endColor, int roundedCorners, int arcWidth, int arcHeight) {
        drawGradientFilledRoundedRect(x, y, width, height, startColor, endColor, false, roundedCorners, arcWidth, arcHeight);
    }

    public void drawGradientFilledRoundedRect(int x, int y, int width, int height, int startColor, int endColor, boolean drawBorder, int roundedCorners, int arcWidth, int arcHeight) {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException();
        GeneralPath path = roundedRectPath(x, y, width - 1, height - 1, roundedCorners, arcWidth, arcHeight);
        Graphics2D g = g2();
        g.setPaint(new GradientPaint(x, y, new Color(startColor | 0xFF000000, true),
                x, y + height, new Color(endColor | 0xFF000000, true)));
        g.fill(path);
        if (drawBorder) {
            g.setPaint(new Color(color | 0xFF000000, true));
            g.draw(path);
        }
        g.dispose();
    }

    /** Rect outline with per-corner rounding (quadratic approximation of the ellipse quadrants). */
    private static GeneralPath roundedRectPath(int x, int y, int w, int h, int corners, int aw, int ah) {
        aw = Math.max(0, Math.min(aw, w)); ah = Math.max(0, Math.min(ah, h));
        GeneralPath p = new GeneralPath();
        p.moveTo((corners & TOP_LEFT_ROUNDED_RECT_CORNER) != 0 ? x + aw : x, y);
        if ((corners & TOP_RIGHT_ROUNDED_RECT_CORNER) != 0) {
            p.lineTo(x + w - aw, y); p.quadTo(x + w, y, x + w, y + ah);
        } else p.lineTo(x + w, y);
        if ((corners & BOTTOM_RIGHT_ROUNDED_RECT_CORNER) != 0) {
            p.lineTo(x + w, y + h - ah); p.quadTo(x + w, y + h, x + w - aw, y + h);
        } else p.lineTo(x + w, y + h);
        if ((corners & BOTTOM_LEFT_ROUNDED_RECT_CORNER) != 0) {
            p.lineTo(x + aw, y + h); p.quadTo(x, y + h, x, y + h - ah);
        } else p.lineTo(x, y + h);
        if ((corners & TOP_LEFT_ROUNDED_RECT_CORNER) != 0) {
            p.lineTo(x, y + ah); p.quadTo(x, y, x + aw, y);
        } else p.lineTo(x, y);
        p.closePath();
        return p;
    }

    // ---- text ----
    public int drawText(String text, int x, int y) {
        return drawText(text, x, y, TOP | LEFT, Integer.MAX_VALUE);
    }

    public int drawText(String text, int x, int y, int flags) {
        return drawText(text, x, y, flags, Integer.MAX_VALUE);
    }

    public int drawText(String text, int x, int y, int flags, int width) {
        if (text == null) return 0;
        // RIM: width -1 (and our "no width" sentinel) = text's own width, forced left
        // alignment; any other width <= 0 draws nothing.
        boolean bounded = width != Integer.MAX_VALUE && width != -1;
        if (bounded && width <= 0) return 0;
        Graphics2D g = g2();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        final Font f = font;
        int advance = f.getAdvance(text);
        String drawn = text;
        int drawnAdvance = advance;
        if (bounded && advance > width) {
            if ((flags & ELLIPSIS) != 0) {
                String dots = "...";
                int dotsW = f.getAdvance(dots);
                int n = text.length();
                while (n > 0 && f.getAdvance(text.substring(0, n)) + dotsW > width) n--;
                drawn = text.substring(0, n) + dots;
                drawnAdvance = f.getAdvance(drawn);
                if (drawnAdvance > width) { drawn = ""; drawnAdvance = 0; }   // ellipsis itself clipped
            } else {
                // hard clip at the supplied width; clipped pixels don't count in the advance
                g.clipRect(x, Integer.MIN_VALUE / 2, width, Integer.MAX_VALUE);
                drawnAdvance = width;
            }
        }
        // alignments are enum fields within the flag word (low 3 bits horizontal,
        // bits 3-5 vertical), not independent bit flags
        int tx = x;
        if (bounded) {
            switch (flags & HALIGN_MASK) {
                case HCENTER: tx = x + (width - drawnAdvance) / 2; break;
                case RIGHT:   tx = x + width - drawnAdvance; break;
                default:      break;   // LEFT/LEADING/TRAILING/HFULL/HDEFAULT: left edge
            }
        }
        int baseline;
        switch (flags & VALIGN_MASK) {
            case BASELINE: baseline = y; break;
            case VCENTER:  baseline = y - f.getHeight() / 2 + f.getAscent(); break;
            case BOTTOM:   baseline = y - f.getHeight() + f.getAscent(); break;
            default:       baseline = y + f.getAscent(); break;                 // TOP/VDEFAULT
        }
        if (!drawn.isEmpty()) {
            if (f.deviceLayout()) {
                g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                g.drawGlyphVector(f.run(drawn).glyphs, tx, baseline);
            } else {
                g.drawString(drawn, tx, baseline);
            }
        }
        g.dispose();
        return drawnAdvance;
    }

    public int drawText(char c, int x, int y, int flags, int width) {
        return drawText(String.valueOf(c), x, y, flags, width);
    }

    public int drawText(char[] text, int offset, int length, int x, int y, int flags, int width) {
        return drawText(new String(text, offset, length), x, y, flags, width);
    }

    public int drawText(String text, int offset, int length, int x, int y, int flags, int width) {
        return drawText(text.substring(offset, offset + length), x, y, flags, width);
    }

    public int drawText(StringBuffer text, int offset, int length, int x, int y, int flags, int width) {
        return drawText(text.substring(offset, offset + length), x, y, flags, width);
    }

    /** Each byte is a Unicode code point 0..255 (no UTF-8). */
    public int drawText(byte[] text, int offset, int length, int x, int y, int flags, int width) {
        char[] chars = new char[length];
        for (int i = 0; i < length; i++) chars[i] = (char) (text[offset + i] & 0xFF);
        return drawText(new String(chars), x, y, flags, width);
    }

    public int getStippleType() { return 0; }
    public int getStipple() { return stipple; }
    public void setStipple(int mask) { stipple = mask; }   // stored, not rendered (lines stay solid)
}
