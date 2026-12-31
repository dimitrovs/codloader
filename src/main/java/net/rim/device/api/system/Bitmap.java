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

package net.rim.device.api.system;

import dev.codloader.runtime.ResourceRegistry;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

public class Bitmap {
    // values match the documented RIM constants (apps inline them)
    public static final int COLUMNWISE_MONOCHROME = 1;
    public static final int ROWWISE_MONOCHROME = 129;
    public static final int ROWWISE_16BIT_COLOR = 197;
    public static final int ROWWISE_32BIT_XRGB8888 = 5120;
    public static final int ROWWISE_32BIT_ARGB8888 = 7168;
    public static final int ROWWISE_32BIT_ARGB8888PRE = 9216;

    public static final int ALPHA_BITDEPTH_MONO = 1;
    public static final int ALPHA_BITDEPTH_8BPP = 2;

    public static final int TRUE_BLACK = 0x000000;
    public static final int TRUE_WHITE = 0xFFFFFF;

    public static final int SCALE_STRETCH = 0;
    public static final int SCALE_TO_FIT = 1;
    public static final int SCALE_TO_FILL = 2;

    public static final int FILTER_LANCZOS = 0;
    public static final int FILTER_BOX = 1;
    public static final int FILTER_BILINEAR = 2;

    // predefined bitmap ids for getPredefinedBitmap()
    public static final int INFORMATION = 0;
    public static final int QUESTION = 1;
    public static final int EXCLAMATION = 2;
    public static final int HOURGLASS = 3;

    private final BufferedImage img;

    public Bitmap(int width, int height) {
        this(ROWWISE_16BIT_COLOR, width, height);
    }

    public Bitmap(int type, int width, int height) {
        img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
    }

    public Bitmap(BufferedImage img) {
        this.img = img;
    }

    public BufferedImage awt() { return img; }

    public int getWidth() { return img.getWidth(); }
    public int getHeight() { return img.getHeight(); }
    public int getType() { return ROWWISE_16BIT_COLOR; }
    public boolean hasAlpha() { return img.getColorModel().hasAlpha(); }

    public void getARGB(int[] argbData, int offset, int scanLength, int x, int y, int width, int height) {
        img.getRGB(x, y, width, height, argbData, offset, scanLength);
    }

    public void setARGB(int[] argbData, int offset, int scanLength, int x, int y, int width, int height) {
        img.setRGB(x, y, width, height, argbData, offset, scanLength);
    }

    public static Bitmap getBitmapResource(String name) {
        byte[] data = ResourceRegistry.get().find(name);
        if (data == null) {
            System.err.println("[codloader] missing bitmap resource: " + name);
            return new Bitmap(1, 1);
        }
        return createBitmapFromBytes(data, 0, data.length, 1);
    }

    /** Looks in the named module's own resources first, so same-named files in other modules don't shadow it. */
    public static Bitmap getBitmapResource(String module, String name) {
        if (module != null && name != null) {
            net.rim.device.resources.Resource r = net.rim.device.resources.Resource.Internal.getResourceClass(module);
            byte[] data = r == null ? null : r.getResource(name);
            if (data != null) return createBitmapFromBytes(data, 0, data.length, 1);
        }
        return getBitmapResource(name);
    }

    public static Bitmap createBitmapFromBytes(byte[] data, int offset, int length, int scale) {
        try {
            BufferedImage bi = ImageIO.read(new ByteArrayInputStream(data, offset, length));
            if (bi == null) throw new IOException("undecodable image");
            return new Bitmap(bi);
        } catch (IOException e) {
            throw new IllegalArgumentException("bad image data: " + e);
        }
    }

    public static Bitmap getPredefinedBitmap(int id) {
        String name = null;
        if (id == INFORMATION) name = "dialog-information";
        else if (id == QUESTION) name = "dialog-question";
        if (name != null) {
            Bitmap icon = net.rim.device.api.ui.Theme.dialogIcon(name);
            if (icon != null) return icon;
        }
        return new Bitmap(16, 16);
    }
}
