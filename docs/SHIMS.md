# The shim library

Everything under `src/main/java/net/rim/**`, `src/main/java/javax/**` and the
support classes in `dev.codloader.runtime` reimplements the BlackBerry OS API
surface that translated apps call. `java.*` classes are *not* shimmed —
CLDC's `java.lang`/`java.util`/`java.io` subset maps directly onto the JDK.

## Layout

| Package | What it is |
|---|---|
| `net.rim.device.api.ui` | Field/Manager/Screen core, Graphics (Java2D), Font, UiApplication (screen stack + event pump) |
| `net.rim.device.api.ui.component` | LabelField, ButtonField, EditField, Dialog (modal via nested event pump), ... |
| `net.rim.device.api.ui.container` | FullScreen, MainScreen, PopupScreen, VerticalFieldManager, ... |
| `net.rim.device.api.system` | Application/event model, Bitmap, Display, PersistentStore, capability probes |
| `net.rim.device.api.i18n` | ResourceBundle backed by the app's `.crb` bundles |
| `net.rim.device.api.io.transport` | ConnectionFactory bridged to `java.net.HttpURLConnection` |
| `net.rim.device.api.games.*` | RIM games framework: config parser, fixed-point math, sprites |
| `net.rim.device.resources` | Receives the app's self-populated resource tables |
| `javax.microedition.media` | Silent no-op players (state machine + listener events) |
| `javax.microedition.io` | MIDP connection interfaces |

## Rules learned the hard way

1. **Descriptors must match exactly.** Translated code calls shims with the
   JVM descriptor recorded in the app's fixup tables. A `setText(Object)`
   shim does not satisfy a `setText(String)` call site. Use
   `MissingShimsTool` (see [RUNNING-APPS.md](RUNNING-APPS.md)) — it prints
   exact descriptors.

2. **Constants must have the real RIM values.** Apps inline
   `static final` interface/class constants at compile time, so the shim's
   values must equal the original API's. The authoritative source is the
   local 7.1.0 javadoc mirror: `blackberry.com/developers/docs/7.1.0api/`
   — `constant-values.html` lists every documented compile-time constant,
   and the per-class pages (`<pkg path>/<Class>.html`; ignore the
   `index﹖…` frameset wrappers) document semantics. All shim constants
   were audited against it (2026-06); keep new ones in sync. Watch for
   packed enums masquerading as flags: DrawStyle alignment (halign = low
   3 bits, valign = bits 3-5) and `Field.FIELD_*`/`Manager.*_SCROLL*`
   styles decode with masks (`(flags & HALIGN_MASK) == HCENTER`), not
   single-bit tests. Values absent from `constant-values.html` (non-final
   fields, e.g. `FontFamily.SCALABLE_FONT`) still need deriving from app
   call sites or library bytecode.

3. **Screens delegate to a content manager.** `Screen(Manager delegate,
   long style)`: `add()`/`insert()`/`delete()` forward into the delegate
   (real BB semantics). `AbsoluteFieldManager` must preserve manually set
   child positions across layout passes.

4. **Graphics context stack must stay balanced.** `pushContext` pushes even
   when the resulting clip is empty; every push needs a matching
   `popContext` (paint code uses try/finally).

5. **Paint pipeline**: `UiApplication.paintAll` → per screen
   `paintScreen` → `Manager.paint` → `paintChild` (clip + translate per
   child) → child's `paintBackground`/`paint`/`drawFocus`. `Screen.doPaint()`
   repaints synchronously when on the dispatch thread — game loops call it
   every frame.

6. **Modality** is a nested event pump: push the screen, then
   `Device.get().pumpOne()` until it is popped (see `Dialog.doModal`,
   `UiApplication.pushModalScreen`).

7. **Threading**: one dispatch thread (`Device.runEventLoop`). `invokeLater`
   posts to it; `invokeLater(r, delay, repeat)` is the app timer (game
   loops); `invokeAndWait` blocks the caller.

8. **Fail loudly, default sanely.** For members whose behavior is unknown,
   return neutral values (false/0/null-object) rather than throwing — apps
   frequently probe capabilities and cope with "unsupported". But never
   silently swallow state an app later reads back.

## Behavioral reference

When shim behavior is in doubt, disassemble the *real* library implementation
from the system cods:

```sh
java -cp out/classes dev.codloader.translate.DisasmTool \
    "$CODLOADER_LIBDIR" "$CODLOADER_LIBDIR/net_rim_cldc.cod" net.rim.device.api.ui.Field layout
```

(This decodes most but not all system modules — some use the "brittle"
field encoding — and is for reference only; library code is never executed.)
