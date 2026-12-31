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
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Linux console display with no X or Wayland; starts {@link EvdevInput} for
 * keyboard and trackpad. Two outputs:
 *
 *  - kms (-Dcodloader.display=kms): frames go through the codloader-kms
 *    helper (packaging/pi/kmsd.c), which owns the DRM device and flips them
 *    in at the vertical blank. Falls back to fbdev if the helper cannot start.
 *  - fbdev: frames are written to a kernel framebuffer device (/dev/fb0),
 *    16 bpp RGB565 or 32 bpp XRGB8888.
 *
 * Application frames (480x800) are scaled to the panel; the system UI's
 * frame is already panel-sized and is copied 1:1.
 *
 * Properties:
 *   codloader.kms.helper    path of the codloader-kms program (default: codloader-kms on PATH)
 *   codloader.kms.frame     shared frame file (default /dev/shm/codloader-frame)
 *   codloader.fbdev         device path (default /dev/fb0)
 *   codloader.fbdev.scale   fit (default: keep aspect, letterbox) | stretch | none (1:1, centered)
 *   codloader.fbdev.filter  bilinear (default, smoother) | nearest (about 5x cheaper)
 *   codloader.fbdev.fps     presentation cap (default 30)
 *   codloader.fbdev.stats   true: log presented fps and scale+write time every 5 s
 */
final class FbdevDisplay implements DisplayBackend {
    private final Object lock = new Object();
    private boolean dirty;

    private final boolean wantKms, wantWayland;

    /** @param mode "kms", "wayland" or "fbdev" */
    FbdevDisplay(String mode) {
        this.wantKms = mode.equals("kms");
        this.wantWayland = mode.equals("wayland");
    }

    private boolean wayland;     // the helper is a window on a Wayland compositor
    private final java.util.concurrent.LinkedBlockingQueue<Integer> acks = new java.util.concurrent.LinkedBlockingQueue<>();

    // kms output: the helper process and the frame memory shared with it
    private Process kms;
    private java.nio.MappedByteBuffer kmsFrame;
    private java.io.OutputStream kmsOut;
    private java.io.InputStream kmsIn;

    /** Start the DRM helper; false (with a log line) if it is not usable here. */
    private boolean openKms() {
        String helper = wantWayland ? System.getProperty("codloader.wl.helper", "codloader-wl")
                : System.getProperty("codloader.kms.helper", "codloader-kms");
        String shm = System.getProperty("codloader.kms.frame", "/dev/shm/codloader-frame");
        try {
            String dir = System.getenv("RUNTIME_DIRECTORY");
            kmsSocket = System.getProperty("codloader.kms.sock", (dir != null ? dir : "/dev/shm") + "/codloader-kms.sock");
            Process p = new ProcessBuilder(helper, shm, kmsSocket).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            // the greeting line, read byte by byte so no later answer is swallowed
            StringBuilder line = new StringBuilder();
            for (int c; (c = p.getInputStream().read()) >= 0 && c != '\n'; ) line.append((char) c);
            String hello = line.toString();
            if (!hello.startsWith("KMS ") && !hello.startsWith("WL ")) {
                p.destroy();
                System.err.println("[codloader] display helper " + helper + " did not start; using the framebuffer device");
                return false;
            }
            wayland = hello.startsWith("WL ");
            String[] f = hello.trim().split(" ");
            fbW = Integer.parseInt(f[1]);
            fbH = Integer.parseInt(f[2]);
            bpp = 32;
            stride = fbW * 4;
            try (FileChannel ch = FileChannel.open(Path.of(shm), java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE)) {
                kmsFrame = ch.map(FileChannel.MapMode.READ_WRITE, 0, (long) stride * fbH);
            }
            kms = p;
            kmsOut = p.getOutputStream();
            kmsIn = p.getInputStream();
            // answers to commands and unsolicited notices share the stream: sort them here
            Thread reader = new Thread(() -> {
                try {
                    for (int c; (c = kmsIn.read()) >= 0; ) {
                        if (c == 'f' || c == 'u') InputMapper.setDisplayFocused(c == 'f');
                        else if (c == 'p') InputMapper.pointerOnBar();
                        else acks.add(c);
                    }
                } catch (IOException ignored) {}
                acks.add(-1);
                System.err.println("[codloader] display helper exited");
                System.exit(1);          // nothing to draw on: let the service restart us
            }, "codloader-display-helper");
            reader.setDaemon(true);
            reader.start();
            Runtime.getRuntime().addShutdownHook(new Thread(p::destroy, "codloader-kms-stop"));
            return true;
        } catch (IOException | RuntimeException e) {
            System.err.println("[codloader] kms display unavailable (" + e + "); using the framebuffer device");
            return false;
        }
    }

    private String kmsSocket;

    @Override public String pageSocket() { return kms != null && !wayland ? kmsSocket : null; }

    @Override public boolean hostsWindows() { return wayland; }

    /** The Wayland clipboard, through wl-clipboard's tools. */
    @Override public void clipboardSet(String text) {
        if (!wayland) return;
        try {
            Process p = new ProcessBuilder(System.getProperty("codloader.wl.copy", "wl-copy"))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try (java.io.OutputStream o = p.getOutputStream()) {
                o.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            System.err.println("[codloader] clipboard: " + e);
        }
    }

    @Override public String clipboardGet() {
        if (!wayland) return null;
        try {
            Process p = new ProcessBuilder(System.getProperty("codloader.wl.paste", "wl-paste"), "-n")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] data = p.getInputStream().readAllBytes();
            return p.waitFor() == 0 ? new String(data, java.nio.charset.StandardCharsets.UTF_8) : null;
        } catch (IOException | InterruptedException e) {
            return null;
        }
    }

    /** Windows are raised through the compositor's window-management protocol, with wlrctl. */
    @Override public void focusWindow(String appId) {
        if (!wayland) return;
        try {
            new ProcessBuilder(System.getProperty("codloader.wl.wlrctl", "wlrctl"), "toplevel", "focus", "app_id:" + appId)
                    .inheritIO().start();
        } catch (IOException e) {
            System.err.println("[codloader] cannot focus " + appId + ": " + e);
        }
    }

    /** Writes the raw page buffer to "<frame file>.page"; the helper logs its size. */
    @Override public void dumpPage() {
        if (kms == null) return;
        synchronized (kmsOut) {
            try { kmsCommand('D'); } catch (IOException e) { System.err.println("[codloader] " + e); }
        }
    }

    /** On Wayland this switches the overlay layer (codloader's menu above another window) on and off. */
    @Override public void setPageVisible(boolean visible) {
        if (kms == null) return;
        synchronized (kmsOut) {
            try { kmsCommand(visible ? 'T' : 'O'); } catch (IOException e) { System.err.println("[codloader] " + e); }
        }
        frameReady();
    }

    /** On Wayland: a strip along the top edge above the other windows (0 removes it). */
    @Override public void setTopBar(int height) {
        if (kms == null || !wayland) return;
        synchronized (kmsOut) {
            try {
                if (height > 0) {
                    kmsOut.write('B');
                    kmsOut.write(height & 0xFF);
                    kmsCommand((char) (height >> 8 & 0xFF));
                } else {
                    kmsCommand('b');
                }
            } catch (IOException e) { System.err.println("[codloader] " + e); }
        }
        frameReady();
    }

    /** Send one command to the helper and wait for its answer. */
    private void kmsCommand(char c) throws IOException {
        kmsOut.write(c);
        kmsOut.flush();
        try {
            Integer r = acks.poll(3, java.util.concurrent.TimeUnit.SECONDS);
            if (r != null && r < 0) throw new IOException("display helper exited");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private FileChannel fb;
    private int fbW, fbH, bpp, stride;
    private String scaleMode;
    private boolean bilinear;

    /** Everything needed to put a source of one size on the panel. */
    private final class Plan {
        final int sw, sh;                 // source size
        int dx, dy, dw, dh;               // destination rect on the panel
        final int[] src, hbuf, x0, wx, y0, wy;
        final boolean filtered;
        final ByteBuffer out;             // dh rows of `stride` bytes

        Plan(int sw, int sh) {
            this.sw = sw;
            this.sh = sh;
            if (sw == fbW && sh == fbH) { dw = fbW; dh = fbH; }
            else switch (scaleMode) {
                case "stretch" -> { dw = fbW; dh = fbH; }
                case "none" -> { dw = Math.min(sw, fbW); dh = Math.min(sh, fbH); }
                default -> {
                    // largest size with the source aspect ratio that fits the panel
                    if ((long) fbW * sh <= (long) fbH * sw) { dw = fbW; dh = (int) ((long) fbW * sh / sw); }
                    else { dh = fbH; dw = (int) ((long) fbH * sw / sh); }
                }
            }
            dx = (fbW - dw) / 2;
            dy = (fbH - dh) / 2;
            src = new int[sw * sh];
            x0 = new int[dw]; wx = new int[dw]; y0 = new int[dh]; wy = new int[dh];
            taps(sw, dw, bilinear, x0, wx);
            taps(sh, dh, bilinear, y0, wy);
            boolean f = false;
            for (int w : wx) f |= w != 0;
            for (int w : wy) f |= w != 0;
            filtered = f;
            hbuf = f ? new int[dw * sh] : null;
            out = ByteBuffer.allocateDirect(dh * stride).order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    private final Map<Long, Plan> plans = new HashMap<>();
    private Plan lastPlan;
    private short[] row16;
    private int[] row32;

    @Override public void open(String title) {
        String dev = System.getProperty("codloader.fbdev", "/dev/fb0");
        scaleMode = System.getProperty("codloader.fbdev.scale", "fit");
        bilinear = !"nearest".equals(System.getProperty("codloader.fbdev.filter", "bilinear"));
        if ((wantKms || wantWayland) && openKms()) {
            dev = wayland ? "wayland" : "kms";
            row16 = new short[fbW];
            row32 = new int[fbW];
        } else try {
            String name = Path.of(dev).getFileName().toString();
            Path sys = Path.of("/sys/class/graphics", name);
            String[] size = Files.readString(sys.resolve("virtual_size")).trim().split(",");
            fbW = Integer.parseInt(size[0]);
            fbH = Integer.parseInt(size[1]);
            bpp = Integer.parseInt(Files.readString(sys.resolve("bits_per_pixel")).trim());
            stride = Integer.parseInt(Files.readString(sys.resolve("stride")).trim());
            if (bpp != 16 && bpp != 32) throw new IOException("unsupported framebuffer depth: " + bpp + " bpp");

            row16 = new short[fbW];
            row32 = new int[fbW];

            fb = new RandomAccessFile(dev, "rw").getChannel();
            clearPanel();
            Runtime.getRuntime().addShutdownHook(new Thread(this::clearPanel, "codloader-fbdev-clear"));
        } catch (IOException | RuntimeException e) {
            throw new RuntimeException("cannot open framebuffer " + dev + ": " + e, e);
        }
        Plan app = plan(Device.WIDTH, Device.HEIGHT);
        System.err.println("[codloader] fbdev " + dev + " " + fbW + "x" + fbH + " " + bpp + "bpp, drawing "
                + app.dw + "x" + app.dh + " at " + app.dx + "," + app.dy);

        Thread t = new Thread(this::presentLoop, "codloader-fbdev");
        t.setDaemon(true);
        t.start();
        EvdevInput.start();
    }

    @Override public java.awt.Dimension nativeSize() {
        return new java.awt.Dimension(fbW, fbH);
    }

    private Plan plan(int sw, int sh) {
        return plans.computeIfAbsent((long) sw << 32 | sh, k -> new Plan(sw, sh));
    }

    private void clearPanel() {
        if (kms != null) {
            for (int i = 0, n = kmsFrame.capacity(); i < n; i += 8) kmsFrame.putLong(i, 0L);
            return;   // shown with the next frame
        }
        try {
            ByteBuffer zeros = ByteBuffer.allocate(stride);
            for (int y = 0; y < fbH; y++) {
                zeros.clear();
                fb.write(zeros, (long) y * stride);
            }
        } catch (IOException | RuntimeException ignored) {}
    }

    @Override public void frameReady() {
        appFrames++;   // stats only
        synchronized (lock) {
            dirty = true;
            lock.notify();
        }
    }

    private volatile boolean suspended;

    @Override public void setSuspended(boolean on) {
        if (kms != null && !wayland) {
            // let another program take the display, or take it back
            synchronized (kmsOut) {
                try { kmsCommand(on ? 'S' : 'R'); } catch (IOException e) { System.err.println("[codloader] " + e); }
            }
        }
        suspended = on;
        if (!on) {
            synchronized (lock) {
                repaintAll = true;
                dirty = true;
                lock.notify();
            }
        }
    }

    private boolean repaintAll;   // guarded by lock: the panel's content was lost

    private void presentLoop() {
        long frameNanos = 1_000_000_000L / Math.max(1, Integer.getInteger("codloader.fbdev.fps", 30));
        boolean stats = Boolean.getBoolean("codloader.fbdev.stats");
        long statsStart = System.nanoTime(), busy = 0;
        int frames = 0;
        try {
            while (true) {
                boolean all;
                synchronized (lock) {
                    while (!dirty || suspended) lock.wait();
                    dirty = false;
                    all = repaintAll;
                    repaintAll = false;
                }
                if (all) { clearPanel(); lastPlan = null; }
                long t0 = System.nanoTime();
                present();
                long t1 = System.nanoTime();
                if (stats) {
                    frames++;
                    busy += t1 - t0;
                    if (t1 - statsStart >= 5_000_000_000L) {
                        System.err.printf("[codloader] app %.1f fps, fbdev %.1f fps, %.1f ms/frame (copy %.1f, scale %.1f, write %.1f)%n",
                                appFrames * 1e9 / (t1 - statsStart),
                                frames * 1e9 / (t1 - statsStart), busy / 1e6 / frames,
                                copyNanos / 1e6 / frames, scaleNanos / 1e6 / frames, writeNanos / 1e6 / frames);
                        statsStart = t1; frames = 0; busy = 0;
                        copyNanos = scaleNanos = writeNanos = 0;
                        appFrames = 0;
                    }
                }
                long rest = frameNanos - (t1 - t0);
                if (rest > 0) Thread.sleep(rest / 1_000_000, (int) (rest % 1_000_000));
            }
        } catch (InterruptedException ignored) {
        } catch (IOException e) {
            System.err.println("[codloader] framebuffer write failed: " + e);
        }
    }

    /**
     * Scale the current frame to its destination rect and write it out.
     * Hand-rolled separable bilinear filter on packed pixels: Java2D has no
     * fast path for scaling INT_RGB into RGB565 and takes ~50 ms per frame on
     * a Cortex-A53.
     */
    private void present() throws IOException {
        long t0 = System.nanoTime();
        BufferedImage shown = Device.get().currentFrame();
        final Plan p = plan(shown.getWidth(), shown.getHeight());
        synchronized (shown) {
            System.arraycopy(((DataBufferInt) shown.getRaster().getDataBuffer()).getData(), 0, p.src, 0, p.sw * p.sh);
        }
        if (p != lastPlan) {
            // the previous source may have covered a different part of the panel
            if (lastPlan != null && (p.dw != fbW || p.dh != fbH)) clearPanel();
            lastPlan = p;
        }
        long t1 = System.nanoTime();

        final int sw = p.sw, sh = p.sh, dw = p.dw, dh = p.dh, dx = p.dx;
        final int[] src = p.src, x0 = p.x0, wx = p.wx, y0 = p.y0, wy = p.wy;
        final ByteBuffer out = p.out;
        final int bytesPerPixel = bpp / 8;
        if (!p.filtered) {
            // nearest-neighbour (or 1:1): one source read and one pack per destination pixel
            for (int y = 0; y < dh; y++) {
                int so = y0[y] * sw;
                out.position(y * stride + dx * bytesPerPixel);
                if (bpp == 16) {
                    final short[] row = row16;
                    for (int x = 0; x < dw; x++) {
                        int a = src[so + x0[x]];
                        row[x] = (short) (((a >> 8) & 0xF800) | ((a >> 5) & 0x07E0) | ((a >> 3) & 0x001F));
                    }
                    out.asShortBuffer().put(row, 0, dw);
                } else {
                    final int[] row = row32;
                    for (int x = 0; x < dw; x++) row[x] = src[so + x0[x]];
                    out.asIntBuffer().put(row, 0, dw);
                }
            }
        } else {
            // horizontal pass: every source row stretched to dw
            final int[] hbuf = p.hbuf;
            for (int y = 0; y < sh; y++) {
                int so = y * sw, ho = y * dw;
                for (int x = 0; x < dw; x++) {
                    int i = so + x0[x], w = wx[x];
                    int a = src[i];
                    if (w != 0) {
                        int b = src[i + 1];
                        a = ((((a & 0xFF00FF) * (16 - w) + (b & 0xFF00FF) * w) >>> 4) & 0xFF00FF)
                          | ((((a & 0x00FF00) * (16 - w) + (b & 0x00FF00) * w) >>> 4) & 0x00FF00);
                    }
                    hbuf[ho + x] = a;
                }
            }
            // vertical pass, packing into the panel's pixel format
            for (int y = 0; y < dh; y++) {
                int ao = y0[y] * dw, w = wy[y], bo = ao + (w != 0 ? dw : 0);
                out.position(y * stride + dx * bytesPerPixel);
                if (bpp == 16) {
                    final short[] row = row16;
                    for (int x = 0; x < dw; x++) {
                        int a = hbuf[ao + x];
                        if (w != 0) {
                            int b = hbuf[bo + x];
                            a = ((((a & 0xFF00FF) * (16 - w) + (b & 0xFF00FF) * w) >>> 4) & 0xFF00FF)
                              | ((((a & 0x00FF00) * (16 - w) + (b & 0x00FF00) * w) >>> 4) & 0x00FF00);
                        }
                        row[x] = (short) (((a >> 8) & 0xF800) | ((a >> 5) & 0x07E0) | ((a >> 3) & 0x001F));
                    }
                    out.asShortBuffer().put(row, 0, dw);
                } else {
                    final int[] row = row32;
                    for (int x = 0; x < dw; x++) {
                        int a = hbuf[ao + x];
                        if (w != 0) {
                            int b = hbuf[bo + x];
                            a = ((((a & 0xFF00FF) * (16 - w) + (b & 0xFF00FF) * w) >>> 4) & 0xFF00FF)
                              | ((((a & 0x00FF00) * (16 - w) + (b & 0x00FF00) * w) >>> 4) & 0x00FF00);
                        }
                        row[x] = a;
                    }
                    out.asIntBuffer().put(row, 0, dw);
                }
            }
        }
        out.clear();
        long t2 = System.nanoTime();
        if (kms != null) {
            kmsFrame.position(p.dy * stride);
            kmsFrame.put(out);
            synchronized (kmsOut) { kmsCommand('F'); }   // returns after the flip: paces us to the display
        } else {
            long pos = (long) p.dy * stride;
            while (out.hasRemaining()) pos += fb.write(out, pos);
        }
        long t3 = System.nanoTime();
        copyNanos += t1 - t0; scaleNanos += t2 - t1; writeNanos += t3 - t2;
    }

    private volatile int appFrames;
    private long copyNanos, scaleNanos, writeNanos;

    /** For each destination index: left/top source index and the 0..15 weight of its neighbour. */
    private static void taps(int srcLen, int dstLen, boolean bilinear, int[] idx, int[] weight) {
        for (int d = 0; d < dstLen; d++) {
            double pos = bilinear ? (d + 0.5) * srcLen / dstLen - 0.5 : Math.floor((d + 0.5) * srcLen / dstLen);
            pos = Math.max(0, Math.min(srcLen - 1, pos));
            int i = (int) pos;
            int w = (int) Math.round((pos - i) * 16);
            if (w == 16) { i++; w = 0; }
            if (i >= srcLen - 1) { i = srcLen - 1; w = 0; }
            idx[d] = i;
            weight[d] = w;
        }
    }
}
