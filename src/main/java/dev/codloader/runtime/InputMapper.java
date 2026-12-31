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

import java.awt.event.KeyEvent;

/**
 * Converts AWT key events into BlackBerry-style input events and posts them
 * to the device event queue. The UI shim registers an {@link EventSink}.
 */
public final class InputMapper {

    /** Implemented by the net.rim UI shim layer. */
    public interface EventSink {
        void keyChar(char ch, int status, int time);
        void keyDown(int keycode, int time);
        void keyUp(int keycode, int time);
        void navigationMovement(int dx, int dy, int status, int time);
        void navigationClick(int status, int time);
        void navigationUnclick(int status, int time);
        /** Absolute touch in logical screen coordinates. Default ignores it. */
        default void touch(int event, int x, int y, int time) {}
    }

    private static volatile EventSink sink;

    // ---- system UI (home screen / app switcher) ----
    // While the system UI is in the foreground it receives all input on its
    // own thread instead of the application.
    private static volatile EventSink systemSink;
    private static volatile java.util.function.Consumer<Runnable> systemPost;
    private static volatile boolean systemForeground;
    private static volatile Runnable homeKey;
    private static volatile Runnable powerHook;

    public static void setPowerHook(Runnable r) { powerHook = r; }

    /** The End key was held down: ask the system UI to offer power off. */
    public static void powerKey() {
        if (!displayFocused) Device.get().focusWindow("codloader");
        Runnable r = powerHook;
        if (r != null) r.run();
    }

    public static void setSystemSink(EventSink s, java.util.function.Consumer<Runnable> post, Runnable onHomeKey) {
        systemSink = s;
        systemPost = post;
        homeKey = onHomeKey;
    }

    public static void setSystemForeground(boolean on) { systemForeground = on; }

    /** Receives raw pointer motion (trackpad counts) while a pointer is on screen. */
    public interface PointerSink {
        void pointerMotion(int dx, int dy, int wheel);
    }

    private static volatile PointerSink pointerSink;

    /** While set, trackpad motion drives a pointer instead of stepping the focus. */
    public static void setPointerSink(PointerSink s) { pointerSink = s; }

    /** Raw trackpad motion; true if a pointer consumed it. */
    public static boolean pointerMotion(int dx, int dy, int wheel) {
        PointerSink s = pointerSink;
        if (s == null || !displayFocused) return false;
        s.pointerMotion(dx, dy, wheel);
        return true;
    }

    private static volatile java.util.function.Consumer<String> openHook;

    /** Testing aid: lets the "open:<label>" action reach the home screen. */
    public static void setOpenHook(java.util.function.Consumer<String> hook) { openHook = hook; }

    private static volatile Runnable overlayMenuHook;

    /** Called when the menu key is pressed while another program's window is in front. */
    public static void setOverlayMenuHook(Runnable r) { overlayMenuHook = r; }

    private static boolean overlayMenu() {
        Runnable r = overlayMenuHook;
        if (displayFocused || r == null) return false;
        r.run();
        return true;
    }

    private static volatile Runnable barHook;

    /** Called when the pointer moves onto the strip kept above another program's window (Device.setTopBar). */
    public static void setBarHook(Runnable r) { barHook = r; }

    public static void pointerOnBar() {
        Runnable r = barHook;
        if (r != null) r.run();
    }

    private static volatile boolean displayFocused = true;

    /**
     * codloader's window gained or lost the input focus (on a compositor).
     * Without the focus another program's window is in front and has the
     * keyboard and pointer: everything is dropped here except the End key,
     * which brings codloader back.
     */
    public static void setDisplayFocused(boolean focused) { displayFocused = focused; }

    private static volatile boolean externalForeground;

    /**
     * A native program (the browser) owns the screen and reads the input
     * devices itself: drop everything except the End key's home and power
     * actions, which still reach the system UI.
     */
    public static void setExternalForeground(boolean on) { externalForeground = on; }

    /** The application left; input falls through to nothing until a new one registers. */
    public static void clearSink() { sink = null; }

    /** Queue an input action for whoever is in the foreground. */
    private static void deliver(java.util.function.Consumer<EventSink> action) {
        if (externalForeground || !displayFocused) return;
        EventSink sys = systemSink;
        if (sys != null && systemForeground) {
            systemPost.accept(() -> action.accept(sys));
            return;
        }
        EventSink s = sink;
        if (s != null) Device.get().post(() -> action.accept(s));
    }

    public static void setSink(EventSink s) {
        sink = s;
        startScriptOnce();
    }

    // ---- scripted input for headless testing: -Dcodloader.input="800:click,2000:char: " ----
    private static volatile boolean scriptStarted;

    /** Start scripted and named-pipe input (once); called when the first input consumer appears. */
    public static synchronized void startScriptOnce() {
        if (scriptStarted) return;
        scriptStarted = true;
        startFifo();
        String script = System.getProperty("codloader.input");
        if (script == null || script.isBlank()) return;
        Thread t = new Thread(() -> {
            long start = System.currentTimeMillis();
            for (String step : script.split(",")) {
                int colon = step.indexOf(':');
                long at = Long.parseLong(step.substring(0, colon).trim());
                String action = step.substring(colon + 1);
                long wait = start + at - System.currentTimeMillis();
                if (wait > 0) {
                    try { Thread.sleep(wait); } catch (InterruptedException e) { return; }
                }
                perform(action);
            }
        }, "codloader-input-script");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Run one scripted action: click, left, right, up, down, esc (alias back),
     * menu, or char:X. Shared by -Dcodloader.input and -Dcodloader.input.fifo.
     */
    public static void perform(String action) {
        if (action.startsWith("shot:")) {   // save what the display shows, e.g. shot:/tmp/s.png
            Device.get().saveScreenshot(action.substring(5).trim());
            return;
        }
        if (action.startsWith("touch:")) {  // touch:down:x:y, touch:up:x:y, touch:move:x:y
            String[] p = action.split(":");
            if (p.length >= 4) {
                int ev = switch (p[1]) {
                    case "down" -> net.rim.device.api.ui.TouchEvent.DOWN;
                    case "up" -> net.rim.device.api.ui.TouchEvent.UP;
                    case "move" -> net.rim.device.api.ui.TouchEvent.MOVE;
                    case "cancel" -> net.rim.device.api.ui.TouchEvent.CANCEL;
                    default -> Integer.parseInt(p[1]);
                };
                int x = Integer.parseInt(p[2]);
                int y = Integer.parseInt(p[3]);
                injectTouch(ev, x, y);
            }
            return;
        }
        if (action.equals("pagedump")) { Device.get().dumpPage(); return; }
        if (action.startsWith("item:")) {   // choose an open menu's item by its label, e.g. item:Back
            java.util.function.Consumer<String> o = openHook;
            if (o != null) o.accept(action);
            return;
        }
        if (action.startsWith("open:")) {   // open a home screen entry by its label, e.g. open:Browser
            java.util.function.Consumer<String> o = openHook;
            if (o != null) o.accept(action.substring(5).trim());
            return;
        }
        int now = now();
        switch (action.startsWith("char:") && action.length() > 5 ? "char" : action) {
            case "click" -> deliver(s -> { s.navigationClick(0, now); s.navigationUnclick(0, now); });
            case "left" -> deliver(s -> s.navigationMovement(-1, 0, 0, now));
            case "right" -> deliver(s -> s.navigationMovement(1, 0, 0, now));
            case "up" -> deliver(s -> s.navigationMovement(0, -1, 0, now));
            case "down" -> deliver(s -> s.navigationMovement(0, 1, 0, now));
            case "esc", "back" -> deliver(s -> s.keyChar((char) 27, 0, now));
            case "menu" -> { if (!overlayMenu()) deliver(s -> { s.keyDown(KEY_MENU << 16, now); s.keyUp(KEY_MENU << 16, now); }); }
            case "alt-esc" -> deliver(s -> s.keyChar((char) 27, STATUS_ALT, now));
            case "shift-enter" -> deliver(s -> { s.navigationClick(STATUS_SHIFT, now); s.navigationUnclick(STATUS_SHIFT, now); });
            case "home", "end" -> {
                if (!displayFocused) Device.get().focusWindow("codloader");
                Runnable h = homeKey;
                if (h != null) h.run();
            }
            case "power" -> powerKey();
            case "bar" -> pointerOnBar();
            case "char" -> {
                char c = action.charAt(5);
                deliver(s -> s.keyChar(c, 0, now));
            }
            default -> System.err.println("[codloader] unknown input action " + action);
        }
    }

    /** net.rim.device.api.ui.Keypad.KEY_MENU */
    public static final int KEY_MENU = 4098;
    public static final int STATUS_ALT = 0x01;
    public static final int STATUS_SHIFT = 0x02;

    // ---- live input from a named pipe: -Dcodloader.input.fifo=/run/codloader/input ----
    // One action per line, same vocabulary as the script. Lets a remote shell
    // drive the app: echo click > /run/codloader/input

    private static void startFifo() {
        String path = System.getProperty("codloader.input.fifo");
        if (path == null || path.isBlank()) return;
        Thread t = new Thread(() -> {
            while (true) {
                // open blocks until a writer appears; EOF means the writer left, so reopen
                try (var r = new java.io.BufferedReader(new java.io.FileReader(path))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (!line.isBlank()) perform(line.startsWith("char:") ? line : line.trim());
                    }
                } catch (java.io.IOException e) {
                    System.err.println("[codloader] input fifo " + path + ": " + e);
                    try { Thread.sleep(2000); } catch (InterruptedException ie) { return; }
                }
            }
        }, "codloader-input-fifo");
        t.setDaemon(true);
        t.start();
    }

    // COD event times are a signed int. 2048 moves only when time - last > 300,
    // and last starts at 0, so a negative wall-clock stamp never qualifies.
    // The epoch sits 1s in the past so the first stamp already clears that gate.
    private static final long EVENT_EPOCH_MS = System.currentTimeMillis() - 1_000L;

    private static int now() {
        long elapsed = System.currentTimeMillis() - EVENT_EPOCH_MS;
        if (elapsed < 1L) return 1;
        if (elapsed > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        return (int) elapsed;
    }

    // ---- programmatic injection (libretro bridge, tests) ----

    public static void injectNavigationMovement(int dx, int dy) {
        int t = now();
        deliver(s -> s.navigationMovement(dx, dy, 0, t));
    }

    /** One absolute touch event in logical screen coordinates. */
    public static void injectTouch(int event, int x, int y) {
        int t = now();
        deliver(s -> s.touch(event, x, y, t));
    }

    public static void injectNavigationClick(boolean down) {
        injectNavigationClick(down, 0);
    }

    public static void injectNavigationClick(boolean down, int status) {
        int t = now();
        if (down) deliver(s -> s.navigationClick(status, t));
        else deliver(s -> s.navigationUnclick(status, t));
    }

    public static void injectChar(char c) {
        injectChar(c, 0);
    }

    public static void injectChar(char c, int status) {
        int t = now();
        deliver(s -> s.keyChar(c, status, t));
    }

    /** net.rim.device.api.ui.Keypad.KEY_END: the red key, which returns to the home screen. */
    public static final int KEY_END = 18;

    /**
     * Key press/release by BlackBerry key code (Keypad.KEY_*, or the upper-case
     * character for letter keys); delivered packed as keyDown/keyUp expect.
     */
    public static void injectKey(int key, boolean down) {
        if (key == KEY_MENU && down && overlayMenu()) return;
        if (key == KEY_END) {
            Runnable h = homeKey;
            if (down && !displayFocused) Device.get().focusWindow("codloader");
            if (h != null && down) { h.run(); return; }
        }
        int t = now();
        int packed = key << 16;
        if (down) deliver(s -> s.keyDown(packed, t));
        else deliver(s -> s.keyUp(packed, t));
    }

    public static void keyPressed(KeyEvent e) {
        int t = now();
        int status = (e.isAltDown() ? STATUS_ALT : 0) | (e.isShiftDown() ? STATUS_SHIFT : 0);
        switch (e.getKeyCode()) {
            case KeyEvent.VK_LEFT  -> deliver(s -> s.navigationMovement(-1, 0, 0, t));
            case KeyEvent.VK_RIGHT -> deliver(s -> s.navigationMovement(1, 0, 0, t));
            case KeyEvent.VK_UP    -> deliver(s -> s.navigationMovement(0, -1, 0, t));
            case KeyEvent.VK_DOWN  -> deliver(s -> s.navigationMovement(0, 1, 0, t));
            case KeyEvent.VK_ENTER -> deliver(s -> s.navigationClick(status, t));
            case KeyEvent.VK_ESCAPE -> deliver(s -> s.keyChar((char) 27, status, t));
            case KeyEvent.VK_END, KeyEvent.VK_HOME -> { Runnable h = homeKey; if (h != null) h.run(); }
            default -> {
                // AWT codes for letters, digits, space and backspace equal the
                // BlackBerry key codes; keyChar arrives via keyTyped
                int packed = bbKey(e.getKeyCode()) << 16;
                deliver(s -> s.keyDown(packed, t));
            }
        }
    }

    public static void keyReleased(KeyEvent e) {
        int t = now();
        int status = (e.isAltDown() ? STATUS_ALT : 0) | (e.isShiftDown() ? STATUS_SHIFT : 0);
        if (e.getKeyCode() == KeyEvent.VK_ENTER) deliver(s -> s.navigationUnclick(status, t));
        else {
            int packed = bbKey(e.getKeyCode()) << 16;
            deliver(s -> s.keyUp(packed, t));
        }
    }

    public static void keyTyped(KeyEvent e) {
        char c = e.getKeyChar();
        if (c == KeyEvent.CHAR_UNDEFINED || c == '\n') return;
        int t = now();
        deliver(s -> s.keyChar(c, 0, t));
    }

    private static int bbKey(int awtCode) {
        return switch (awtCode) {
            case KeyEvent.VK_CONTEXT_MENU, KeyEvent.VK_F1 -> KEY_MENU;
            case KeyEvent.VK_SHIFT -> 258;      // Keypad.KEY_SHIFT_LEFT
            case KeyEvent.VK_ALT -> 257;        // Keypad.KEY_ALT
            default -> awtCode;
        };
    }
}
