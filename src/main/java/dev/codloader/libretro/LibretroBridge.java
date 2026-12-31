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

package dev.codloader.libretro;

import dev.codloader.runtime.Device;
import dev.codloader.runtime.InputMapper;
import dev.codloader.runtime.Launcher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Static facade called from the libretro core (libretro/codloader_libretro.c)
 * over JNI. The core treats a .cod file as the "ROM": load() boots the app on
 * its own threads (the BlackBerry app runs in real time, like an asynchronous
 * machine), frame() snapshots the presented framebuffer once per retro_run,
 * and the inject* methods feed RetroPad input into the device event queue.
 *
 * Content may also be a .codset manifest — a text file listing sibling .cod
 * files (one per line, relative to the manifest) plus an optional
 * "overlay=&lt;dir&gt;" line — for apps shipped as several modules.
 */
public final class LibretroBridge {

    public static final int WIDTH = Device.WIDTH;
    public static final int HEIGHT = Device.HEIGHT;

    private static final int[] pixels = new int[WIDTH * HEIGHT];
    private static volatile boolean exitRequested;

    private LibretroBridge() {}

    /**
     * Boot a .cod application (or .codset manifest) headlessly.
     *
     * @param libDir directory with the BlackBerry system modules
     *               (net_rim_cldc.cod etc.) — the frontend's system dir
     * @param contentPath the content file selected in the frontend
     * @return true if the app booted
     */
    public static boolean load(String libDir, String contentPath) {
        System.setProperty("codloader.headless", "true");
        System.setProperty("java.awt.headless", "true");
        Device.setExitHandler(code -> exitRequested = true);
        try {
            Path content = Path.of(contentPath);
            List<Path> cods = new ArrayList<>();
            Path overlay = null;
            if (contentPath.endsWith(".codset")) {
                Path base = content.toAbsolutePath().getParent();
                for (String line : Files.readAllLines(content)) {
                    line = line.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    if (line.startsWith("overlay=")) {
                        overlay = base.resolve(line.substring(8));
                    } else {
                        cods.add(base.resolve(line));
                    }
                }
                if (cods.isEmpty()) {
                    System.err.println("[codloader] empty .codset manifest: " + contentPath);
                    return false;
                }
            } else {
                cods.add(content);
            }
            Launcher.launch(Path.of(libDir), cods, overlay);
            return true;
        } catch (Throwable t) {
            System.err.println("[codloader] libretro load failed:");
            t.printStackTrace();
            return false;
        }
    }

    /**
     * The last presented frame as packed 0x00RRGGBB ints, row-major
     * WIDTH x HEIGHT. The same array is reused across calls.
     */
    public static int[] frame() {
        Device.get().snapshot(pixels);
        return pixels;
    }

    /** True once the app asked to terminate (last screen closed / fatal error). */
    public static boolean exitRequested() {
        return exitRequested;
    }

    // ---- input (called once per state change / repeat tick from the core) ----

    public static void navigationMove(int dx, int dy) {
        InputMapper.injectNavigationMovement(dx, dy);
    }

    public static void navigationClick(boolean down) {
        InputMapper.injectNavigationClick(down);
    }

    public static void sendChar(char c) {
        InputMapper.injectChar(c);
    }

    public static void sendKey(int keycode, boolean down) {
        InputMapper.injectKey(keycode, down);
    }
}
