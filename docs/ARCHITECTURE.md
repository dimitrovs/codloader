# codloader architecture

codloader executes BlackBerry OS 7 `.cod` applications on a desktop JVM. The
approach is the same as Wine's: load the original binary unmodified, translate
its code to the host's native format, and reimplement the platform API surface
it calls. Here the "native format" is JVM bytecode and the platform API is
`net.rim.**` / `javax.microedition.**`, reimplemented on Java2D/Swing.

```
.cod file ──► loader ──► linker/world ──► translator ──► JVM classes ──► shims ──► Swing
            (dev.codloader.cod)      (dev.codloader.translate)        (net.rim.**)
```

## 1. The COD format (dev.codloader.cod)

A shipped `.cod` is usually a ZIP container holding one or more **sibling
modules** (rapc splits apps at the 64 KB segment limit). Each raw module
starts with magic `DE C0 FF FF` and contains:

- a **code segment**: all routine bytecode, concatenated; a routine's
  "address" is its byte offset,
- a **data segment**: the dictionary — class definitions, routine headers,
  field tables, type lists, a compressed-identifier string pool, literals,
  module/import tables, and **fixup tables**.

`CodModule` parses all of it. Two details matter most:

**Fixup patching.** Cross-module references in instruction operands are
*placeholder bytes*; the authoritative linkage is the fixup tables, whose
entries name a target symbolically (module + class + member name + type
descriptor) and carry the list of code offsets to patch. The on-device linker
rewrites the code at install time; codloader instead builds a
`code offset → fixup entry` map and resolves operands symbolically at decode
time (`CodModule.patches`).

**Names survive.** Class, method and field names (plus full type signatures)
are stored in the data section — that is what makes symbolic linking possible.
Identifiers use a 256-entry substring-dictionary compression
(`Idents.DECODE`).

The full byte-level format is documented in [`../refs/COD_FORMAT.md`](../refs/COD_FORMAT.md)
and the instruction set in [`../refs/OPCODES.md`](../refs/OPCODES.md), both
reverse-engineered from the decompiled `rapc` compiler and byte-verified.

## 2. Linking (World / ClassInfo)

`World` holds every loaded module. App modules (the cods passed on the
command line) are translation targets; system modules (`net_rim_cldc.cod`
etc., loaded on demand from the library directory) are used **only as a
symbol database** — their code is never executed.

`ClassInfo` unifies app and library classes and provides:

- superclass/interface resolution across modules,
- **vtable reconstruction**: `vtable(C) = vtable(super) ++ own virtuals`,
  with overrides matched by name + parameter types. This must mirror rapc's
  slot assignment exactly, because `invokevirtual` operands on app-typed
  receivers are *raw slot numbers* (verified: `java.lang.Object` = slots
  `[hashCode, equals, toString]`),
- instance-field slot maps (operands address fields by per-class index,
  cumulative over the app-local super chain only).

## 3. Translation (Decoder → TypeFlow → Emitter/BodyGen)

The RIM VM is a JVM-like stack machine with a different encoding and a few
twists. Per routine:

1. **Decoder** walks the code, resolving every operand through the patch maps
   and module tables into symbolic references.
2. **TypeFlow** runs a verifier-style abstract interpretation to recover the
   static type of every stack slot. This is required because two operand
   kinds depend on the *receiver's* type, which is not in the instruction:
   positive `invokevirtual` slot numbers and instance-field indexes.
3. **BodyGen** emits JVM bytecode through ASM (`COMPUTE_FRAMES`, with a
   common-superclass resolver backed by the COD world).

Notable translation rules:

- **Floats/doubles**: the RIM VM keeps floats in int slots and doubles in
  long slots; float/double arithmetic lives on a `0xD8`-prefixed second
  opcode page. Translated code keeps the raw-bits model internally
  (descriptors erased `F→I`, `D→J`) and converts at library boundaries
  (argument spill/reload adapters, `Rt.fadd`-style helpers for arithmetic).
- **Library calls** resolve by name against the shim classpath. Virtual calls
  are hoisted to the class that *introduces* the method (RIM dispatches by
  slot, so e.g. `IOException.getMessage` on a caught-anything `Throwable`
  must become `Throwable.getMessage`).
- `invokenonvirtual` becomes `INVOKESPECIAL` only for constructors and true
  super-calls; otherwise it demotes to `INVOKEVIRTUAL` (JVM verifier rules).
- Compound ops (`putfield_return`, `ireturn_field`, `aload_0_getfield`,
  `checkcastbranch`, `jumpspecial` tail calls, `stringlength`/`stringaload`)
  expand to equivalent sequences; `arrayinit` literals are registered with
  the runtime and loaded via `Rt.array*` to keep methods small.
- `<clinit>` gets a prelude assigning the module's initialized-static-data
  values; `synch`/`clinit_wait`/`isreal` markers are structural no-ops.

`CodClassLoader.findClass` translates classes on demand, so only code that is
actually loaded gets translated, and missing shim members only fail when
reached (lazy JVM resolution) — which is what makes incremental porting
practical.

## 4. The runtime device (dev.codloader.runtime)

`Device` models the handset: a 480x800 framebuffer (back buffer) presented
into a Swing window through a locked front buffer (no tearing), a single
event-dispatch thread with a queue (`Application.enterEventDispatcher` runs
it), and an input mapper that turns AWT key events into BlackBerry-style
`keyChar`/`navigationMovement`/`navigationClick` events.

Resources work exactly like on-device: the app's own generated
`com.rim.resources.*RIMResources` classes are translated and executed; the
`net.rim.device.resources.Resource` shim receives their populated
name→bytes hashtables and feeds `Bitmap.getBitmapResource`,
`ResourceBundle.getBundle` (`.crb` bundles parsed by `Crb`) and the games
framework's `ConfigurationParser`.

## 5. The shim library (src/main/java/net/rim/**, javax/**)

Hand-written reimplementations of the BlackBerry API. See
[SHIMS.md](SHIMS.md) for the structure and the rules (exact descriptors,
real constant values, delegate-manager semantics, etc.).
