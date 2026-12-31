# codloader

A "Wine for BlackBerry OS 7" — runs BlackBerry `.cod` applications on a desktop JVM
by translating RIM's proprietary bytecode to JVM bytecode at load time and
reimplementing the BlackBerry API surface on Java2D/Swing.

The original `.cod` binaries are loaded **unmodified**; no source, no SDK, no
emulator. The logical screen is the Torch 9860, 480×800 portrait.
BrickBreaker from that simulator is what `./run.sh` launches. This tree is
the Linux runtime: translator, API shims, the Swing and framebuffer display,
and the libretro core.

```
./build.sh     # compile the runtime + API shims (needs OpenJDK 17+)
./run.sh       # launch BrickBreaker in a 480x800 window
```

Controls: arrow keys = move paddle / menu focus, Enter = select/click,
Space = launch ball, Esc = back.

## How it works

```
 .cod file (zip of sibling modules)
   └─ dev.codloader.cod.CodModule      parses the DE C0 FF FF module format:
        code segment, data section, class defs, routines, type lists,
        string pools (RIM identifier compression), fixup tables
   └─ dev.codloader.translate.World    links app modules + system .cods
        (the simulator's Java/ dir is used as a symbol database only —
        lib vtables, class hierarchy, names; lib code is never executed)
   └─ Decoder → TypeFlow → Emitter     decodes RIM VM instructions, recovers
        receiver types by abstract interpretation (vtable-slot calls and
        instance-field slots need them), emits JVM classfiles via ASM
   └─ dev.codloader.runtime.CodClassLoader   defines translated classes
        on demand; net.rim.** / javax.microedition.** resolve against the
        hand-written shim library (src/main/java/net/rim/**)
   └─ dev.codloader.runtime.Device     480x800 framebuffer + Swing window +
        event dispatch thread (the BlackBerry "UI engine")
```

Notable pieces:
- **Fixup-table linking** — cross-module references in COD operands are
  placeholder bytes patched through per-module fixup tables; the decoder
  resolves them symbolically (module + name + type descriptor) the same way
  the on-device linker does.
- **Float/double model** — the RIM VM stores floats in int slots and doubles
  in long slots (`0xD8`-prefixed extended opcode page). Translated code keeps
  that model internally and converts at library-call boundaries.
- **Resources** — the app's generated `com.rim.resources.*RIMResources`
  classes are translated and executed; their populated hashtables (PNGs,
  MP3s, `.crb` string bundles, `brickbreaker.cfg`) feed `Bitmap`,
  `ResourceBundle` (CRB parser in `dev.codloader.runtime.Crb`) and the
  games-framework `ConfigurationParser`.

## Format documentation

Reverse-engineered specs produced during development:
- `refs/COD_FORMAT.md` — the COD container format (byte-verified)
- `refs/OPCODES.md` — the RIM VM instruction set and operand encodings
- `refs/SHIM_SURFACE.txt` — the API surface BrickBreaker actually calls

Derived from the decompiled `rapc` compiler embedded in coddec
(`/mnt/sda2/Development/coddec`) and verified against the real binaries.

## Debugging tools

```
java -cp out/classes dev.codloader.cod.DumpTool <file.cod>          # structure dump
java -cp out/classes dev.codloader.translate.DisasmTool <libdir> <file.cod> [Class [method]]
java -cp out/classes:lib/asm-9.7.1.jar dev.codloader.runtime.Launcher <libdir> <cods...> --verify-only
```

Runtime flags: `-Dcodloader.debug=true` (UI tracing),
`-Dcodloader.dump=<dir>` (write translated classfiles),
`-Dcodloader.screenshot=<png> -Dcodloader.screenshot.afterMs=<ms>`,
`-Dcodloader.input="3000:click,8000:char: "` (scripted input).
