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

import java.awt.Graphics;
import java.awt.image.BufferedImage;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * The simulated device: framebuffer + display + input event source.
 * All BlackBerry UI shims render into {@link #framebuffer}; a
 * {@link DisplayBackend} (Swing window, Linux framebuffer, or none) shows
 * the completed frames. Input is converted to BlackBerry-style events and put on the
 * application event queue (the thread that called enterEventDispatcher).
 */
public final class Device {
    /** Torch 9860 portrait size. The Android handset uses the same logical screen. */
    public static final int WIDTH = 480;
    public static final int HEIGHT = 800;

    private static Device instance;

    /** Render target for the UI engine (back buffer). */
    public final BufferedImage framebuffer = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    /** Completed frame shown by the window (front buffer). */
    private final BufferedImage front = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    private volatile DisplayBackend display;
    private boolean opened;
    private final LinkedBlockingQueue<Runnable> eventQueue = new LinkedBlockingQueue<>();
    private volatile Thread dispatchThread;

    public static synchronized Device get() {
        if (instance == null) instance = new Device();
        return instance;
    }

    private Device() {}

    // ---- exit routing ----
    // When codloader runs standalone, an app exit means System.exit. When the
    // JVM is embedded (libretro core), killing the process would take the host
    // frontend down with it — the embedder installs a handler instead.
    private static volatile java.util.function.IntConsumer exitHandler;

    public static void setExitHandler(java.util.function.IntConsumer handler) {
        exitHandler = handler;
    }

    /** The app asked to terminate (last screen closed, window closed, fatal error). */
    public static void requestExit(int code) {
        java.util.function.IntConsumer h = exitHandler;
        if (h != null) h.accept(code);
        else System.exit(code);
    }

    /** Copy the last presented frame as packed 0x00RRGGBB rows (length WIDTH*HEIGHT). */
    public void snapshot(int[] dest) {
        synchronized (front) {
            front.getRGB(0, 0, WIDTH, HEIGHT, dest, 0, WIDTH);
        }
    }

    public void open(String title) {
        if (opened) return;
        opened = true;
        armScreenshot();
        if (Boolean.getBoolean("codloader.headless")) return;
        String kind = System.getProperty("codloader.display", "swing");
        switch (kind) {
            case "none" -> { return; }
            case "fbdev", "kms", "wayland" -> display = new FbdevDisplay(kind);
            case "swing" -> display = new SwingDisplay();
            default -> throw new IllegalArgumentException("unknown codloader.display: " + kind);
        }
        display.open(title);
    }

    /** Present the completed frame: copy back buffer to front, then notify the display. */
    public void flush() {
        synchronized (front) {
            Graphics g = front.getGraphics();
            g.drawImage(framebuffer, 0, 0, null);
            g.dispose();
        }
        DisplayBackend d = display;
        if (d != null && !systemVisible) d.frameReady();
    }

    // ---- system UI surface ----
    // The home screen and switcher are not BlackBerry applications, so they are
    // not tied to the 480x800 application screen: they draw at the display's
    // own resolution into a separate buffer, which is shown instead of the
    // application's frame while the system UI is in the foreground.

    private BufferedImage systemBuffer, systemFront;
    private volatile boolean systemVisible;

    /** Size of the system UI surface: -Dcodloader.home.size=WxH, else the display's, else the app size. */
    public synchronized java.awt.Dimension systemSize() {
        if (systemBuffer == null) {
            int w = WIDTH, h = HEIGHT;
            String prop = System.getProperty("codloader.home.size");
            DisplayBackend d = display;
            if (prop != null && prop.matches("\\d+x\\d+")) {
                w = Integer.parseInt(prop.substring(0, prop.indexOf('x')));
                h = Integer.parseInt(prop.substring(prop.indexOf('x') + 1));
            } else if (d != null) {
                java.awt.Dimension n = d.nativeSize();
                if (n != null) { w = n.width; h = n.height; }
            }
            // premultiplied alpha: over a web page the display blends this frame with the page
            systemBuffer = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
            systemFront = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
        }
        return new java.awt.Dimension(systemBuffer.getWidth(), systemBuffer.getHeight());
    }

    /** Render target for the system UI (draw under {@link #paintLock}). */
    public BufferedImage systemBuffer() {
        systemSize();
        return systemBuffer;
    }

    /** Show the system UI's completed frame. */
    public void flushSystem() {
        systemSize();
        synchronized (systemFront) {
            java.awt.Graphics2D g = systemFront.createGraphics();
            g.setComposite(java.awt.AlphaComposite.Src);   // copy alpha too
            g.drawImage(systemBuffer, 0, 0, null);
            g.dispose();
        }
        systemVisible = true;
        DisplayBackend d = display;
        if (d != null) d.frameReady();
    }

    /** See {@link DisplayBackend#hostsWindows()}. */
    public boolean hostsWindows() {
        DisplayBackend d = display;
        return d != null && d.hostsWindows();
    }

    /** See {@link DisplayBackend#setTopBar(int)}. */
    public void setTopBar(int height) {
        DisplayBackend d = display;
        if (d != null) d.setTopBar(height);
    }

    /** See {@link DisplayBackend#focusWindow(String)}. */
    public void focusWindow(String appId) {
        DisplayBackend d = display;
        if (d != null) d.focusWindow(appId);
    }

    public void clipboardSet(String text) {
        DisplayBackend d = display;
        if (d != null) d.clipboardSet(text);
    }

    public String clipboardGet() {
        DisplayBackend d = display;
        return d == null ? null : d.clipboardGet();
    }

    public void dumpPage() {
        DisplayBackend d = display;
        if (d != null) d.dumpPage();
    }

    /** See {@link DisplayBackend#pageSocket()}. */
    public String pageSocket() {
        DisplayBackend d = display;
        return d == null ? null : d.pageSocket();
    }

    /** See {@link DisplayBackend#setPageVisible(boolean)}. */
    public void setPageVisible(boolean visible) {
        DisplayBackend d = display;
        if (d != null) d.setPageVisible(visible);
    }

    /** Stop or resume output while another program (the browser) owns the display. */
    public void setDisplaySuspended(boolean suspended) {
        DisplayBackend d = display;
        if (d != null) d.setSuspended(suspended);
    }

    /** Hand the display back to the application's frame. */
    public void hideSystem() {
        systemVisible = false;
        DisplayBackend d = display;
        if (d != null) d.frameReady();
    }

    /**
     * The frame the display should show now. Callers must hold the returned
     * image's monitor while reading it.
     */
    BufferedImage currentFrame() {
        return systemVisible && systemFront != null ? systemFront : front;
    }

    /** Save the frame the display is showing now as a PNG. */
    public void saveScreenshot(String path) {
        try {
            BufferedImage shown = currentFrame();
            BufferedImage copy = new BufferedImage(shown.getWidth(), shown.getHeight(), BufferedImage.TYPE_INT_RGB);
            synchronized (shown) {
                java.awt.Graphics g = copy.getGraphics();
                g.drawImage(shown, 0, 0, null);
                g.dispose();
            }
            javax.imageio.ImageIO.write(copy, "png", new java.io.File(path));
            System.err.println("[codloader] screenshot saved to " + path);
        } catch (Exception e) {
            System.err.println("[codloader] screenshot failed: " + e);
        }
    }

    /** Arm the timed framebuffer capture if -Dcodloader.screenshot is set. */
    void armScreenshot() {
        String shot = System.getProperty("codloader.screenshot");
        if (shot == null) return;
        long after = Long.getLong("codloader.screenshot.afterMs", 3000);
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(after);
            } catch (InterruptedException e) {
                return;
            }
            saveScreenshot(shot);
        }, "codloader-screenshot");
        t.setDaemon(true);
        t.start();
    }

    public void post(Runnable r) {
        eventQueue.add(r);
    }

    /** End the application's event loop when the exit came from another thread. */
    public void stopEventLoop() {
        Thread t = dispatchThread;
        if (t != null && t != Thread.currentThread()) t.interrupt();
    }

    /** Drop everything queued for an application that has exited. */
    public void clearEvents() {
        eventQueue.clear();
    }

    /** Held while anything draws into {@link #framebuffer} (app screens or the system UI). */
    public final Object paintLock = new Object();

    /**
     * Thrown through an application's event loop to end it when the app exits
     * but the process lives on (the home screen takes over).
     */
    public static final class AppExit extends Error {
        public AppExit() { super("application exited", null, false, false); }
    }

    public boolean isDispatchThread() {
        return Thread.currentThread() == dispatchThread;
    }

    /**
     * Block for the next queued event and run it. Used by nested (modal)
     * event pumps such as Dialog.doModal(). Returns false if interrupted.
     */
    public boolean pumpOne() {
        try {
            Runnable r = eventQueue.take();
            try {
                r.run();
            } catch (AppExit e) {
                throw e;
            } catch (Throwable t) {
                System.err.println("[codloader] exception in event dispatch:");
                t.printStackTrace();
            }
            return true;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Run the event loop on the calling thread, forever. */
    public void runEventLoop() {
        dispatchThread = Thread.currentThread();
        while (true) {
            try {
                Runnable r = eventQueue.take();
                try {
                    r.run();
                } catch (AppExit e) {
                    dispatchThread = null;
                    return;
                } catch (Throwable t) {
                    System.err.println("[codloader] exception in event dispatch:");
                    t.printStackTrace();
                }
            } catch (InterruptedException ie) {
                return;
            }
        }
    }
}
