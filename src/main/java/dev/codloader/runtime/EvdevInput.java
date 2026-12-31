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

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Linux evdev input: reads /dev/input/event* directly (no X or Wayland) and
 * turns keyboard and trackpad events into BlackBerry input via
 * {@link InputMapper}. Devices are rescanned every two seconds, so a keyboard
 * that disconnects and comes back is picked up again without a restart.
 *
 * Mapping:
 *   trackpad / mouse motion   navigationMovement
 *   left button, Enter        navigationClick / navigationUnclick
 *   right button, Menu key    Keypad.KEY_MENU
 *   Esc, Back                 escape (char 27)
 *   End, Home                 the BlackBerry End key: tap for the home screen, hold to power off
 *   arrow keys                navigationMovement, one step per press/repeat
 *   printable keys            keyChar (US layout, Shift and Caps Lock honoured)
 *
 * Properties:
 *   codloader.evdev.dump      true: log every raw event (to learn a device's key codes)
 *   codloader.evdev.relDiv    trackpad counts per navigation step (default 4)
 */
final class EvdevInput {
    private static final int EV_KEY = 1, EV_REL = 2;
    private static final int REL_X = 0, REL_Y = 1, REL_WHEEL = 8;
    private static final int BTN_LEFT = 0x110, BTN_RIGHT = 0x111;
    private static final int KEY_ESC = 1, KEY_BACKSPACE = 14, KEY_TAB = 15, KEY_ENTER = 28,
            KEY_LEFTSHIFT = 42, KEY_RIGHTSHIFT = 54, KEY_LEFTALT = 56, KEY_SPACE = 57, KEY_CAPSLOCK = 58,
            KEY_KPENTER = 96, KEY_RIGHTALT = 100, KEY_UP = 103, KEY_LEFT = 105, KEY_RIGHT = 106, KEY_DOWN = 108,
            KEY_HOME = 102, KEY_END = 107, KEY_DELETE = 111, KEY_COMPOSE = 127, KEY_MENU = 139,
            KEY_BACK = 158, KEY_HOMEPAGE = 172;

    /** Unshifted / shifted characters by Linux key code (US layout). */
    private static final char[] PLAIN = new char[128], SHIFT = new char[128];
    static {
        row(2, "1234567890-=", "!@#$%^&*()_+");
        row(16, "qwertyuiop[]", "QWERTYUIOP{}");
        row(30, "asdfghjkl;'`", "ASDFGHJKL:\"~");
        row(43, "\\zxcvbnm,./", "|ZXCVBNM<>?");
        PLAIN[KEY_SPACE] = SHIFT[KEY_SPACE] = ' ';
        PLAIN[KEY_BACKSPACE] = SHIFT[KEY_BACKSPACE] = '\b';
        PLAIN[KEY_TAB] = SHIFT[KEY_TAB] = '\t';
        PLAIN[KEY_DELETE] = SHIFT[KEY_DELETE] = 127;
    }

    private static void row(int firstCode, String plain, String shifted) {
        for (int i = 0; i < plain.length(); i++) {
            PLAIN[firstCode + i] = plain.charAt(i);
            SHIFT[firstCode + i] = shifted.charAt(i);
        }
    }

    private static final boolean DUMP = Boolean.getBoolean("codloader.evdev.dump");
    private static final int REL_DIV = Math.max(1, Integer.getInteger("codloader.evdev.relDiv", 4));
    /** struct input_event: timeval (2 longs) + u16 type + u16 code + s32 value. */
    private static final int EVENT_SIZE = System.getProperty("os.arch", "").contains("64") ? 24 : 16;

    private static final Map<String, String> open = new ConcurrentHashMap<>();   // event node -> device name
    private static boolean started;

    // shared across devices; only touched under the class lock
    private static boolean shiftL, shiftR, altL, altR, caps;
    private static final long END_HOLD_MS = Long.getLong("codloader.evdev.endHoldMs", 1500);
    private static long endDownAt;
    private static boolean endHeld;
    private static int accX, accY;

    static synchronized void start() {
        if (started) return;
        started = true;
        Thread t = new Thread(EvdevInput::scanLoop, "codloader-evdev-scan");
        t.setDaemon(true);
        t.start();
    }

    private static void scanLoop() {
        while (true) {
            try {
                scan();
            } catch (IOException | RuntimeException e) {
                System.err.println("[codloader] evdev scan failed: " + e);
            }
            try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
        }
    }

    /** Open every not-yet-open device that reports keys or relative motion. */
    private static void scan() throws IOException {
        String name = "?";
        String node = null;
        long ev = 0;
        for (String line : Files.readAllLines(Path.of("/proc/bus/input/devices"))) {
            if (line.startsWith("N: Name=")) {
                name = line.substring(8).replace("\"", "");
            } else if (line.startsWith("H: Handlers=")) {
                node = null;
                for (String h : line.substring(12).trim().split("\\s+")) if (h.startsWith("event")) node = h;
            } else if (line.startsWith("B: EV=")) {
                ev = Long.parseLong(line.substring(6).trim(), 16);
            } else if (line.isBlank()) {
                if (node != null && (ev & (1 << EV_KEY | 1 << EV_REL)) != 0) openDevice(node, name);
                name = "?"; node = null; ev = 0;
            }
        }
        if (node != null && (ev & (1 << EV_KEY | 1 << EV_REL)) != 0) openDevice(node, name);
    }

    private static void openDevice(String node, String name) {
        if (open.putIfAbsent(node, name) != null) return;
        Thread t = new Thread(() -> readLoop(node, name), "codloader-evdev-" + node);
        t.setDaemon(true);
        t.start();
    }

    private static void readLoop(String node, String name) {
        try (FileInputStream in = new FileInputStream("/dev/input/" + node)) {
            System.err.println("[codloader] input device " + node + ": " + name);
            byte[] buf = new byte[EVENT_SIZE];
            ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.nativeOrder());
            while (true) {
                int n = 0;
                while (n < EVENT_SIZE) {
                    int r = in.read(buf, n, EVENT_SIZE - n);
                    if (r < 0) throw new IOException("end of stream");
                    n += r;
                }
                int type = bb.getShort(EVENT_SIZE - 8) & 0xFFFF;
                int code = bb.getShort(EVENT_SIZE - 6) & 0xFFFF;
                int value = bb.getInt(EVENT_SIZE - 4);
                if (DUMP && type != 0) {
                    System.err.println("[evdev] " + node + " (" + name + ") type=" + type + " code=" + code + " value=" + value);
                }
                handle(type, code, value);
            }
        } catch (IOException e) {
            // unplugged, or not readable; the scan loop retries
            System.err.println("[codloader] input device " + node + " closed: " + e.getMessage());
        } finally {
            open.remove(node);
        }
    }

    private static synchronized void handle(int type, int code, int value) {
        if (type == EV_REL) {
            if (InputMapper.pointerMotion(code == REL_X ? value : 0, code == REL_Y ? value : 0, code == REL_WHEEL ? value : 0)) return;
            if (code == REL_X) accX += value;
            else if (code == REL_Y) accY += value;
            else if (code == REL_WHEEL) accY -= value * REL_DIV;
            int stepX = accX / REL_DIV, stepY = accY / REL_DIV;
            if (stepX != 0 || stepY != 0) {
                accX -= stepX * REL_DIV;
                accY -= stepY * REL_DIV;
                InputMapper.injectNavigationMovement(stepX, stepY);
            }
            return;
        }
        if (type != EV_KEY) return;
        boolean down = value != 0;       // 1 = press, 2 = auto-repeat, 0 = release
        boolean first = value == 1;
        switch (code) {
            case KEY_LEFTSHIFT -> shiftL = down;
            case KEY_RIGHTSHIFT -> shiftR = down;
            case KEY_LEFTALT -> altL = down;
            case KEY_RIGHTALT -> altR = down;
            case KEY_CAPSLOCK -> { if (first) caps = !caps; }
            case BTN_LEFT, KEY_ENTER, KEY_KPENTER -> { if (value != 2) InputMapper.injectNavigationClick(down, modifiers()); }
            case BTN_RIGHT, KEY_COMPOSE, KEY_MENU -> { if (value != 2) InputMapper.injectKey(InputMapper.KEY_MENU, down); }
            case KEY_ESC, KEY_BACK -> { if (first) InputMapper.injectChar((char) 27, modifiers()); }
            case KEY_END, KEY_HOME, KEY_HOMEPAGE -> {
                // a tap goes to the home screen; holding the key asks to power off
                long now = System.currentTimeMillis();
                if (first) { endDownAt = now; endHeld = false; }
                else if (value == 2 && !endHeld && now - endDownAt >= END_HOLD_MS) { endHeld = true; InputMapper.powerKey(); }
                else if (value == 0 && !endHeld) InputMapper.injectKey(InputMapper.KEY_END, true);
            }
            case KEY_LEFT -> { if (down) InputMapper.injectNavigationMovement(-1, 0); }
            case KEY_RIGHT -> { if (down) InputMapper.injectNavigationMovement(1, 0); }
            case KEY_UP -> { if (down) InputMapper.injectNavigationMovement(0, -1); }
            case KEY_DOWN -> { if (down) InputMapper.injectNavigationMovement(0, 1); }
            default -> {
                if (code >= PLAIN.length || PLAIN[code] == 0) return;
                // keyDown/keyUp carry the key (upper-case letter), keyChar the typed character
                if (value != 2) InputMapper.injectKey(Character.toUpperCase(PLAIN[code]), down);
                if (!down) return;
                boolean shift = shiftL || shiftR;
                char c = shift ? SHIFT[code] : PLAIN[code];
                if (caps && Character.isLetter(c)) c = shift ? Character.toLowerCase(c) : Character.toUpperCase(c);
                InputMapper.injectChar(c);
            }
        }
    }

    private static int modifiers() {
        int s = 0;
        if (altL || altR) s |= InputMapper.STATUS_ALT;
        if (shiftL || shiftR) s |= InputMapper.STATUS_SHIFT;
        return s;
    }

    private EvdevInput() {}
}
