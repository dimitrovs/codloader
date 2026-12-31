# Running BlackBerry apps under codloader

## Prerequisites

1. **OpenJDK 17 or newer** with a graphical environment (Swing). A headless JRE
   is enough for `-Dcodloader.display=none`, the framebuffer, and libretro.
2. **The BlackBerry OS system modules** (`net_rim_cldc.cod` and friends).
   codloader never executes them, but it parses them as a *symbol database*
   (class hierarchy, vtable layouts, method names). The easiest source is the
   `Java/` directory of any BlackBerry OS 7 simulator installation, e.g.
   `BlackBerry Smartphone Simulators 7.1.0/7.1.0.355 (9930)/Java`.
   Apps built against older OS versions (5.0, 6.0) load fine against the 7.1
   modules.
3. The `.cod` file(s) of the app you want to run.

## Quick start

```sh
export CODLOADER_LIBDIR="/path/to/simulator/Java"
./codloader path/to/yourapp.cod
```

Multiple cods (an app plus its resource/library cods) can be passed together:

```sh
./codloader app.cod app_resources.cod
```

`.cod` files are often ZIP containers holding several "sibling" modules —
codloader handles both containers and raw modules transparently.

### Input mapping

| Desktop | BlackBerry |
|---|---|
| Arrow keys | trackpad/trackball movement |
| Enter | trackpad click |
| Keyboard | keypad characters (Space, letters, digits...) |
| Esc | back/escape key |

## Useful flags

All flags are passed through `./codloader` (java `-D` options before the cod
path, launcher options after):

```sh
./codloader -Dcodloader.debug=true app.cod          # UI event/paint tracing
./codloader -Dcodloader.dump=/tmp/classes app.cod   # write translated .class files
./codloader -Dcodloader.main=com.foo.Main app.cod   # override the entry point
./codloader app.cod --verify-only                   # translate + JVM-verify only, don't run
./codloader app.cod --overlay=resdir                # extra resource files by name
./codloader -Dcodloader.screenshot=/tmp/s.png -Dcodloader.screenshot.afterMs=5000 app.cod
./codloader -Dcodloader.input="3000:click,5000:char: ,7000:left" app.cod  # scripted input
```

## Porting a new app

The translator is app-agnostic; what varies is which parts of the BlackBerry
API an app calls. Missing pieces fail *lazily* (a `NoSuchMethodError` /
`ClassNotFoundException` naming the exact member) so the workflow is:

1. **Verify it translates:**
   ```sh
   ./codloader yourapp.cod --verify-only
   ```
   Translation/verification errors here are runtime bugs — please report them.

2. **List missing shims:**
   ```sh
   java -cp out/classes:lib/asm-9.7.1.jar dev.codloader.translate.MissingShimsTool \
       "$CODLOADER_LIBDIR" yourapp.cod
   ```
   Each line is a library class/member the app needs that the shim library
   (`src/main/java/net/rim/...`) doesn't provide yet, with its exact JVM
   descriptor. Implement them (see [SHIMS.md](SHIMS.md)) and rebuild.

3. **Run it** and iterate on behavioral differences.

Other inspection tools:

```sh
java -cp out/classes dev.codloader.cod.DumpTool yourapp.cod      # module structure
java -cp out/classes dev.codloader.translate.DisasmTool \
    "$CODLOADER_LIBDIR" yourapp.cod [ClassName [method]]          # disassembler
java -cp out/classes dev.codloader.translate.SurfaceTool \
    "$CODLOADER_LIBDIR" yourapp.cod                               # full API surface
```

## Running on the Linux console

With no desktop, frames go to the kernel framebuffer and input is read from
evdev. The process needs a headless JRE (17+) and membership of the `video`
and `input` groups.

```sh
./codloader -Djava.awt.headless=true -Dcodloader.display=fbdev app.cod
```

`kms` draws through the DRM helper `codloader-kms` when that program is on
`PATH`, and falls back to the framebuffer. Build the helpers with
`gcc -O2 -o codloader-kms packaging/pi/kmsd.c -ldrm` and
`gcc -O2 -o vtgfx packaging/pi/vtgfx.c` (`vtgfx` claims a console before Java
starts). `none` keeps the frame in memory for screenshots and for the
libretro core.

| Property | Meaning |
|---|---|
| `-Dcodloader.display=fbdev` | draw to the framebuffer instead of a Swing window (`swing`, `fbdev`, `kms`, `none`) |
| `-Dcodloader.fbdev=/dev/fb0` | framebuffer device (16 bpp RGB565 or 32 bpp XRGB) |
| `-Dcodloader.fbdev.scale=fit` | `fit` keeps 4:3 and letterboxes, `stretch` fills the panel, `none` is 1:1 |
| `-Dcodloader.fbdev.filter=bilinear` | or `nearest` |
| `-Dcodloader.fbdev.fps=30` | presentation cap; `-Dcodloader.fbdev.stats=true` logs the achieved rate |
| `-Dcodloader.evdev.relDiv=4` | trackpad counts per navigation step (higher = slower) |
| `-Dcodloader.evdev.dump=true` | log raw key/trackpad events, to find a device's key codes |
| `-Dcodloader.input.fifo=<path>` | read actions (`click`, `left`, `char:x`, `menu`, `back`...) from a named pipe, one per line |

Console input: trackpad or mouse motion and the arrow keys move, the trackpad
button or Enter clicks, Esc/Back goes back, the Menu key or right button is
the BlackBerry menu key, and printable keys are typed as characters.

## Look and bundled artwork

The fonts codloader ships are openly licensed. No BlackBerry icons, fonts, or
wallpaper are included.

| What | Source | Licence | Where |
|---|---|---|---|
| Fonts | Noto Sans (Google Fonts) | SIL OFL 1.1 | `src/main/resources/dev/codloader/fonts` |

Every font an application asks for (including the "BBAlpha" families) maps
onto Noto Sans. Checkboxes, the drop-down arrow, and focus highlights are
drawn in code. The frames of popups, buttons, and menus use the BlackBerry 7
theme artwork when `net_rim_theme_BlackBerry7_640x480_b.cod` is in the library
directory (extracted on first run into `~/.codloader/assets`, override with
`-Dcodloader.assets=<dir>`); without it they are drawn in code too.
`dev.codloader.runtime.ResourceDumpTool <lib-dir> <out-dir> <cod...>`
extracts the embedded resources of any COD.

## Known limitations

- No real telephony/radio/PIM/filesystem APIs — stubs return neutral values.
- HTTP via `net.rim.device.api.io.transport` is bridged to `java.net`;
  BB-specific transports (BIS-B, MDS, WAP) all behave like direct TCP.
- Audio is silent (players run, listeners fire, no sound output).
- The application display is fixed at 640x480 (the 9930 "touch+rotate" form factor);
  apps that probe other form factors may pick mismatched resources.
- Touch input is not delivered (the device reports a touchscreen, as the 9930
  does, so apps draw their touch affordances, but only trackpad and keys work).
