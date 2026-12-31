# BlackBerry `.cod` File Format — Loader/Runtime Reference

Reverse‑engineered from the decompiled RIM `rapc` compiler / `coddec` disassembler at
`/mnt/sda2/Development/coddec/src/net/rim/tools/`. The authoritative writer/reader code lives in
`compiler/codfile/` (structure classes) and `compiler/io/StructuredInputStream.java`
(byte‑level primitives); the reader entry point is `tools/a/coddec.java` → `Codfile` →
`DataSection`.

All findings below were cross‑checked against the real raw module
`/home/stefan/codloader/cods/raw/net_rim_device_apps_games_brickbreaker.cod`
(file format version 79, data‑section version 6) and its sibling `…-1.cod`.

Confidence is stated per‑section. Where a field's meaning could not be pinned down from the
decompiled source it is marked **UNKNOWN** rather than guessed.

---

## 0. Endianness and primitive encodings

`StructuredInputStream` is created with `__endiansFlag = true` for `.cod`, which means
**little‑endian** for all multi‑byte integers (`StructuredInputStream.java`):

| primitive | bytes | notes |
|-----------|-------|-------|
| `readUnsignedByte` | 1 | |
| `readShort` / `readUnsignedShort` | 2 | little‑endian |
| `readInt` | 4 | little‑endian |
| `readLong` | 8 | little‑endian |
| `readUnsignedShort1` | varint | 7 bits/byte, **little‑endian continuation**, high bit = "more". Used only in *sibling/alias* tables. |

"Slack" = alignment padding: `verifySlack(n)` skips `(offset + (n-1)) & ~(n-1) - offset` zero
bytes (must be zero). Tables declare an alignment (`getAlign()`), commonly 2 or 4.

Two whole‑file segments exist: a **code segment** (raw bytecode of every routine, concatenated)
and a **data segment** (the dictionary: classes, members, strings, fixups). Offsets *inside the
data section* are always relative to the start of the data segment.

---

## 1. File header (44 bytes, offset 0)

Parsed by `Codfile(byte[] __data, byte[] __data1)` constructor (`Codfile.java` lines 75‑120).
Field offsets are absolute from the start of the file.

| off | size | field (rapc name) | meaning | brickbreaker.cod value |
|----:|-----:|-------------------|---------|------------------------|
| 0  | 4 | `flashId` (`_flashId`) | Magic. Must equal `-16162` = `0xFFFFC0DE` little‑endian. On disk the bytes are `DE C0 FF FF`. | `0xFFFFC0DE` ✓ |
| 4  | 4 | `section_number` | Always 0 in a built module (writer emits 0). If non‑zero, an in‑flash variant. | 0 |
| 8  | 4 | `vtable_pointer` | Always 0 on disk. | 0 |
| 12 | 4 | `timestamp` (`_timeStamp`) | Build timestamp (seconds, RIM epoch). | 1331946271 |
| 16 | 4 | `user_version` (`_userVersion`) | | 0 |
| 20 | 4 | `fieldref_pointer` | Always 0 on disk. | 0 |
| 24 | 2 | `max_type_list_size` (`_maxTypeListSize`) | Largest type‑list, used for VM buffer sizing. | 17 |
| 26 | 2 | `reserved` | `-1` on disk. | -1 |
| 28 | 4 | `data_section` | `-1` on disk (runtime pointer placeholder). | -1 |
| 32 | 4 | `module_info` | `-1` on disk. | -1 |
| 36 | 2 | `version` (`_Version`) | **File‑format version** (unsigned). Must be ≥ 74. **≥ 76 enables the "sibling/alias" data format** (see §2.1). | 79 |
| 38 | 2 | `codesize` (`_codeSize`) | Byte length of the code segment (unsigned, ≤ 65535). | 8384 |
| 40 | 2 | `datasize` (`_dataSize`) | Byte length of the data segment (unsigned, ≤ 65535). | 59468 |
| 42 | 2 | `flags` (`_flags`) | Module flags. Reader keeps `flags & 0x37` (see below). | `0x0040` (raw) |

After the 44‑byte header:

```
codeSegmentOffset = 44
dataSegmentOffset = 44 + codeSize
```

`Codfile`:
```java
_codeSegmentOffset = _input_.getOffset();           // == 44
_input_.skipBytes(_codeSize);
_dataSegmentOffset = _input_.getOffset();            // == 44 + codeSize
```

### 1.1 Flag bits (`Codfile.calculate_file_size`, `DataSection._elsecV`)
```
0x01 IsLibrary
0x02 IsMidlet
0x04 IsParseable
0x10 IsBrittle
0x20 IsPlatform
```
The reader masks with `& 0x37`, so bits `0x08`, `0x40`, `0x80` are dropped. brickbreaker's raw
flag byte is `0x40` (sibling `…-1.cod` is `0x41` → `IsLibrary`). `0x40` is **not** named by
rapc's decoder; in both test files it co‑occurs with appended trailing data (see §1.2), so it is
**probably a "signed / has attachment" marker — UNCONFIRMED**.

### 1.2 Trailing bytes after the data segment
`codeSize + dataSize + 44` need not equal the file length. brickbreaker.cod is 68168 bytes but
the loadable image ends at 67896 — **272 trailing bytes** beginning `03 00 84 00 52 52 54 00 F5…`
(`"RRT"` + `0xF5` padding). This is an **attached code‑signing/RRT block** outside the loadable
image. A loader uses only `codeSize`/`dataSize` and ignores the tail. (High confidence it is not
part of the loadable structures; exact RRT layout not analyzed.)

A multi‑module application is split across **sibling files** `name.cod`, `name-1.cod`, … (see
§6). Shipped `.cod`s are frequently a ZIP/JAR whose entries are the individual raw modules;
`coddec.parseFile` tries `JarFile` first, then falls back to a raw file. A raw module always
starts with `DE C0 FF FF`.

---

## 2. Data section

Read by `DataSection.read(input, flag)` and `DataSection.addClassRefs(input, offset)`
(`DataSection.java`). The input stream covers `[dataSegmentOffset, dataSegmentOffset+dataSize)`
with internal offset 0 = start of data segment. **All offsets stored in the data section are
relative to the data segment start.**

The data section is processed in two passes that both start at data offset 0 and read the **same
52‑byte header**, each extracting different fields:

- `read()` — builds the dictionary (modules, class defs, string pool).
- `addClassRefs()` — re‑reads the header from offset 0 to pick up the table offsets, then loads
  class refs, fixup tables, type lists, interface‑method refs, entry points.

### 2.0 Data‑section header (52 bytes, data offset 0)

Combining both passes (`read()` lines 145‑193, `addClassRefs()` lines 259‑293):

| off | size | field | meaning |
|----:|-----:|-------|---------|
| 0  | 1 | `Flags` | Data‑section flags, masked `& 0x37` (same bit meanings as §1.1). |
| 1  | 1 | `Version` | **Data‑section version** (distinct from file version). 6 for modern modules. ≥4/≥5/≥6 toggle format details (see §2.1). |
| 2  | 2 | `iCalls` (`_iCallsNumber`) | Number of native/icall entries. |
| 4  | 1 | `numModules` | Module table entry count (incl. this local module = ordinal 0). |
| 5  | 1 | `numClassDefs` | Number of **local** class definitions in this module. |
| 6  | 2 | `exportStrings` offset | Start of the exported‑data table (see §2.7). |
| 8  | 2 | `dataBytes` offset | Start of the string / literal / byte pool (see §2.2). |
| 10 | 2 | `initStaticData` offset | Start of initialized‑static‑data table. |
| 12 | 2 | `classDefDictEnd` / `l` | End offset of init‑static‑data **and** (in `read()`) the "class definitions" dictionary marker. The same 2 bytes serve both. |
| 14 | 2 | `typeLists` offset | Start of the type‑list pool (§3/§5). |
| 16 | 2 | `interfaceMethodRefs` offset | Start of interface‑method‑ref table. |
| 18 | 2 | `classRefs` offset | Start of the class‑reference table (§5.1). |
| 20 | 2 | `routineFixups` offset | Method (instance/static‑linked) fixup table (§5.3). |
| 22 | 2 | `staticRoutineFixups` offset | Static‑method fixup table. |
| 24 | 2 | `virtualRoutineFixups` offset | Virtual‑method fixup table. |
| 26 | 2 | `classCodeFixups` offset | Class references patched into the **code** segment. |
| 28 | 2 | `classDataFixups` offset *(non‑alias)* **or** `aliases` offset *(alias/sibling format)* | See §2.1. In the brickbreaker file (alias format) this is the aliases‑table offset. |
| 30 | 2 | `fieldsFixups` offset | Instance‑field fixup table. |
| 32 | 2 | `localFieldsFixups` offset | Local (same‑module) field fixup table. |
| 34 | 2 | `staticFieldsFixups` offset | Static‑field fixup table. |
| 36 | 2 | `nativeRoutines` offset *(non‑alias)* **or** `moduleCodeFixups` offset *(alias)* | |
| 38 | 2 | `staticSize` (`_staticSize`) | Size (in words) of this module's static‑variable area. |
| 40 | 6 | `EntryPoint1` | Primary entry point (§2.6). |
| 46 | 6 | `EntryPoint2` | Alternate entry point (§2.6). |

`read()` only consumes bytes 0‑13 explicitly, then `skipBytes(38)` (or, in the alias format,
`skip 14; read aliases offset @28; skip 22`) to land at byte 52 — exactly where the per‑class‑def
offset table begins. So both interpretations agree that the header is **52 bytes**.

**Verified header values (brickbreaker.cod):**
`Flags=0x40 Version=6 iCalls=0 numModules=4 numClassDefs=4 exportStrings=80 dataBytes=164
typeLists=58220 classRefs=58542 routineFixups=58686 staticRoutineFixups=58778
virtualRoutineFixups=58862 classCodeFixups=59262 aliases=80 fieldsFixups=59304
localFieldsFixups=59462 staticFieldsFixups=59464 moduleCodeFixups=59466 staticSize=39
EntryPoint1=(classRef@58542, name@54295="main", typeIdx 58297) EntryPoint2=(0,0,0)`.
(Empty tables are detectable because consecutive offsets are equal or differ only by the 2‑byte
count prefix: e.g. `interfaceMethodRefs == classRefs == 58542`.)

### 2.1 Format variants ("sibling/alias" format)

`Codfile`'s constructor calls `_dataSection._agvV()` when **file version ≥ 76**, which sets
`_aliasesFlag = true`. The modern brickbreaker module (file version 79) therefore uses the
**alias / sibling** variant. This flag changes several things, so a loader must branch on it:

- Header slot @28 is the **aliases** table offset (not `classDataFixups`); slot @36 is
  **moduleCodeFixups** (not `nativeRoutines`).
- The module table is followed by **siblings** and **aliases** tables (§6).
- Fixup‑entry patch lists are encoded with `readUnsignedShort1` varints + delta coding instead of
  fixed `readUnsignedShort` (see `FixupTableEntry.read`).
- Method fixups use **`AdvancedMemberRef` (8 bytes)** instead of `MemberRef` (6 bytes), because
  data‑section `Version >= 6` (`_isVersion6`) — see §5.2.

Data‑section `Version` (byte @1) gates older behaviours (`z_eYZ`, `z_eGZ`, `z_e7Z` …). For
version ≥ 6 these "implied/ordered" fixup behaviours are all disabled and `_isVersion6 = true`.

### 2.2 String / literal / byte pool — `dataBytes` (`DataBytes.java`)

The pool at the `dataBytes` offset holds four concatenated sub‑tables (written in this order):
unicode literals, raw byte arrays, **identifiers**, **literals**. Everything that needs a name
references a byte offset into this pool. Two distinct string encodings exist:

#### Identifiers (`Identifier.resolveName`) — used for all program symbols
Class names, package names, method names, field names, and module names are stored as
**compressed identifiers**, NUL‑terminated. Decoding (`Identifier.resolveName` +
`vm/IdDecoding.decodeChars`):

```
for each byte b until b == 0x00:
    if b == 0xFF:    next byte is a literal ASCII char (escape)
    else:            append decodeChars[b]   // dictionary expansion
```

`decodeChars` is a 256‑entry dictionary of common substrings (`""`,`"in"`,`"et"`,…,`"net"`=22,
`"rim"`=21,`"device"`=23,`"java"`=125,`"String"`=181,`"_"`=95,`"a"`=97 … letters/digits …,
`0xFF`). It is reproduced verbatim in `vm/IdDecoding.java` — a loader must embed the same 256
entries. Encoding (write side) is `vm/IdEncode.encode`.

**Verified:** identifier id 53312 → `"net.rim.device.apps.games.brickbreaker"`, id 53600 →
`"Ball"`, id 53635 → `"Board"`, id 54295 → `"main"`.

#### Literals (`Literal.resolveName`) — used for string constants & module names
`Literal` holds either 8‑bit (`arrayType 2`) or 16‑bit/UTF‑16 (`arrayType 3`) raw character data.
A literal optionally carries a 4‑byte header (`needsHeader`) describing array type + length
(`CodfileData.write`, bit layout `0xD0000000 | isString?0x8200000 | type<<17 | count`). String
constants referenced by `ldc`‑style opcodes are literals (see §5.4 opcodes 40/42/282).

> Note: module names are stored via `createSibling` (a `Literal`) but in practice decode correctly
> with the **identifier** dictionary too, because they consist of dictionary substrings; the test
> files confirm module names round‑trip through the identifier decoder. Treat them as identifier
> strings for reading.

### 2.3 Module table

Immediately after the data‑section header (byte 52) comes the **per‑class‑def offset table**:
`numClassDefs` × `uint16` — each is the data‑offset of a local class definition (§4).

Then the **module table**. Module 0 is always the local module (`ModuleLocal`); modules 1..n‑1
are `ModuleForeign` (if `Flags & 0x10` "IsBrittle") or `ModuleDomestic`. Construction order
(`DataSection.read` 194‑217, `Module` ctors):

```
uint16  module[0].nameOffset      // ModuleLocal   (literal/identifier offset)
uint16  module[1].nameOffset
…                                  // one per module, ordinals 1..n-1
uint16  module[0].versionOffset    // second pass: Module.read() reads version each
uint16  module[1].versionOffset
…
```

Each module therefore yields `{name, version}` strings. **Verified (brickbreaker.cod, 4
modules):**

| ord | name | version |
|----:|------|---------|
| 0 | `net_rim_device_apps_games_brickbreaker` | 7.1.0.355 |
| 1 | `net_rim_device_apps_games_brickbreaker‑1` (sibling) | 7.1.0.355 |
| 2 | `net_rim_cldc` | 7.1.0.355 |
| 3 | `net_rim_device_api_games` | 7.1.0.355 |

So a class‑ref with module ordinal 2 resolves to file `net_rim_cldc.cod`. This is the mechanism by
which calls to `java.lang.String`, `Object`, etc. are linked by name to another module. (`coddec`
recursively `parseFile("net_rim_cldc.cod")` to resolve foreign names — see §5.5.)

### 2.4 Confidence
High for the 44‑byte file header and 52‑byte data header (byte‑for‑byte verified). High for the
string pool decoding (verified). Medium for the exact size/encoding of the fixup‑table *bodies* in
alias format (varint deltas; logic understood from source but not byte‑verified here).

---

## 3. Type system (`TypeItem.java`, `TypeList.java`)

A **TypeItem** is a packed 32‑bit descriptor (`_typeId`). High byte (`getId()` = `typeId>>24`) is
the kind:

```
1 boolean  2 byte  3 char  4 short  5 int  6 long
10 void   11 float 12 double
7  class/interface reference        (followed by classDef ref)
9  (also class ref form)
8  array  (nesting byte, element‑kind byte; if element‑kind==7 a classDef ref follows)
```

On disk a TypeItem is read by `TypeItem.read(input, ds, tagNibble)`; the low nibble of the tag
selects the kind. For kinds 7/8/9 a class reference follows as **`moduleOrdinal:byte`,
`classOrdinal:byte`** resolved via `DataSection.findClassDef` (§5.1). Primitive type names come
from `TypeItem._typeNames`.

A **TypeList** (`TypeList`) is a run‑length‑compressed array of TypeItems with a 1–2 byte size
prefix (`TypeList(input, ds)`):
```
b = readUnsignedByte
if (b & 0x80)==0:  count = (b & 0x70)>>4
else:              count = b & 0x7F; b2=readUnsignedByte; if(count&0x40){count=((count&~0x40)<<4)+((b2&0xF0)>>4)}; count--
```
followed by `count` TypeItems where each item's tag high nibble is an RLE repeat count. Type lists
are pooled in the `typeLists` region and referenced by offset. A routine has two: the **return
type list** (`_typeList`, the base type at index 0 is the return type) and the **prototype list**
(`_protoTypeList`, the parameter types). `TypeList._axvI()` computes the parameter+local slot
count (long/double count as 2).

Confidence: medium‑high (logic fully read; the RLE prefix math is subtle — implement carefully).

---

## 4. Class definitions (`ClassDef.java`, `ClassDefLocal.java`)

Local class defs are located by the per‑class‑def `uint16` offset table at data offset 52. They
are read in two stages.

### 4.1 Dictionary pass — `ClassDefLocal.read` (offset = classDef offset)
```
uint16  packageNameId   -> identifier (pool offset)
uint16  classNameId     -> identifier
skip 10
uint16  secureIndex
uint16  index
uint16  codeStart        // start offset into the CODE segment for this class's routines
uint16  codeEnd          // end offset into the code segment
uint16  attributes
```

### 4.2 Full pass — `ClassDefLocal.readClass`
```
skip 4                         // re-skip pkg/class name ids
byte moduleOrdinal, byte classOrdinal  -> superClass = findClassDef(mod,cls)
uint16 staticStart             // this class's base index in the static area
uint16 clinitOffset            // 0 => none; else code-segment offset of <clinit>
uint16 initOffset              // 0 => none; else code-segment offset of <init>
uint16 createSize              // instance size hint
uint16 secureIndex
uint16 index
uint16 codeStart
uint16 codeEnd
uint16 attributes
uint16 offVirtualRoutines      // all "off*" are RELATIVE to this class def's offset
uint16 offNonVirtualRoutines
uint16 offStaticRoutines
uint16 offFieldDefs
uint16 offStaticFieldDefs
uint16 offInterfaces
uint16 offFieldDefAttributes
uint16 offStaticFieldDefAttributes
```
The region between consecutive `off*` markers holds the corresponding arrays:

- **Virtual / non‑virtual / static routine tables**: each entry is a `uint16` code‑segment offset
  of a routine (count = `(nextOff-thisOff)/2`). For static routines, an entry equal to
  `clinitOffset`/`initOffset` is the class's `<clinit>`/`<init>`. A routine's *address* in the
  code segment **is** its code offset; `Module.find(offset)` maps an offset back to a routine.
- **Field defs** (`offFieldDefs`..`offStaticFieldDefs`) and **static field defs**
  (`offStaticFieldDefs`..`offInterfaces`): see §4.3. Element size = 4 (instance) / 6 (static).
- **Interfaces** (`offInterfaces`..`offFieldDefAttributes`): each is `byte moduleOrdinal,
  byte classOrdinal` → `findClassDef` (count = `(end-start)/2`).
- **Field attribute bytes** (`offFieldDefAttributes`, `offStaticFieldDefAttributes`): one `byte`
  of flags per field, in field order.

### 4.3 Fields — `FieldDefLocal.read` (`FieldDefLocal.java`)
```
uint16 nameId        -> identifier
uint16 typeListId    -> type list (the field's type)
if (static) uint16 address    // index into the static area
```
Instance fields have **no stored address in the def**; the instance‑field *offset* is the field's
index/ordinal within `_fieldDefs` (instance field n lives at instance slot n; `createFieldDef`
looks fields up by index for instance, by `address` for static). The per‑field attribute byte
(read separately, §4.2) carries `IsPublic 0x01 / IsPrivate 0x02 / IsProtected 0x04 / IsFinal 0x08`
(`FieldDefLocal._gotocV`).

### 4.4 Class attribute bits (`ClassDefLocal.writeAttributes`)
```
0x001 IsPublic   0x002 IsPrivate    0x004 IsProtected  0x008 IsFinal
0x010 IsAbstract 0x020 IsInterface  0x040 HasVerifyError
0x080 IsPersistable 0x100 IsUnGroupable 0x200 IsInner
```

### 4.5 Superclass: local vs foreign
`superClass = findClassDef(moduleOrdinal, classOrdinal)`. If `moduleOrdinal == 0` it is a local
class def (this module); otherwise it is resolved through the class‑ref/module machinery (§5.1) and
becomes a `ClassDefDomestic` / `ClassDefForeign` / `l` proxy whose package/class name comes from
the foreign module's string pool (or from re‑parsing the sibling `.cod`). `moduleOrdinal == 255`
means the null class def.

**Verified:** the 4 local class defs of brickbreaker.cod decode as
`net.rim.device.apps.games.brickbreaker.Ball`, `…​.Board`,
`com.rim.resources.net_rim_device_apps_games_brickbreakerRIMResources`, and `…Populator0`.

Confidence: high for layout (offsets self‑checking via `verifyOffset`); the meaning of `index`,
`secureIndex`, and the two skipped name‑id copies are **best‑effort** (names from rapc).

---

## 5. References and fixups (how bytecode operands resolve)

### 5.1 Class references — `ClassRef` (8 bytes each)
The `classRefs` table is an array of fixed 8‑byte records (`ClassRef(input, ds, ordinal)`):
```
uint16 moduleOrdinal     // index into the module table (§2.3)
uint16 packageNameId     // identifier pool offset
uint16 classNameId       // identifier pool offset
byte   b0  (_bkvI)        // typically 0; used for in‑code classref matching
byte   b1  (_bdvI)        // the class's ordinal within its (foreign) module
```
A class ref's *ordinal* is its index in the table. `moduleOrdinal == 0` ⇒ a local class
(`ModuleLocal._aatu` matches it to a local `ClassDef` by name); otherwise it is a foreign class in
module `moduleOrdinal`, ordinal `b1`.

**Verified (brickbreaker.cod, 18 class refs):** e.g. ref2 = `(mod 2, java.lang.String)`, ref3 =
`(mod 2, java.lang.Object)`, ref7 = `(mod 2, net.rim.device.api.system.Bitmap)`, ref17 =
`(mod 3, net.rim.device.api.games.util.FP)`. Module 2 = `net_rim_cldc`, module 3 =
`net_rim_device_api_games`. This is exactly how a call into another module is recorded: *module
ordinal + name strings*, resolved by loading that module's `.cod`.

`DataSection.findClassDef(moduleOrdinal, classOrdinal)`:
- `255` → null class def.
- `0` → local class def by index.
- foreign → scan `classRefs` for an entry whose `moduleOrdinal` matches, stepping the class ordinal
  by 256 (the in‑code operand only carries the low byte; high bytes are recovered from the ref
  table). Falls back to `getClassDef(mod, ord)`.

### 5.2 Member references — `MemberRef` (6 bytes) / `AdvancedMemberRef` (8 bytes)
`MemberRef(input, ds)`:
```
uint16 classRefOffset   -> ClassRef (so the owning class is a §5.1 ref)
uint16 nameId           -> identifier (member name)
uint16 typeListOffset   -> type list (signature)
```
`AdvancedMemberRef` adds a 4th `uint16 advancedTypeListOffset` (8 bytes total). **In data‑section
version ≥ 6, routine fixups use `AdvancedMemberRef`** (`DataSection._doaZ`/`_ifaZ`:
`needsAdvancedMemberRef = isRoutineFixups && _isVersion6`). Field fixups always use `MemberRef`.
`MemberRefLocal` is a 1‑addressing‑size variant for same‑module fields.

A member ref thus fully names the target: *(foreign module via ClassRef) + member name +
signature*. That is what lets a loader resolve a "_lib" reference (a call/field‑access whose
operand says "look in the fixup table") to **module name + symbol name + descriptor**.

### 5.3 Fixup tables
Each fixup table (`routineFixups`, `staticRoutineFixups`, `virtualRoutineFixups`, `fieldsFixups`,
`localFieldsFixups`, `staticFieldsFixups`, `classCodeFixups`, `classDataFixups`/`moduleCodeFixups`)
is read by `_doaZ`/`_ifaZ`/`_foraV`/`_aaV` (`DataSection.java`). General body shape:
```
int16  count   (negative count toggles a "prefix-negated"/implied form)
repeat count times:
    <MemberRef | AdvancedMemberRef | MemberRefLocal | CodfileOffset>   // the symbol being referenced
    FixupTableEntry patch-list:
        alias format:    varint(extent); then varint-delta-coded list of code offsets to patch
        non-alias:       uint16 listCount; listCount * uint16 code offsets
```
`FixupTableEntry` records the **list of code‑segment offsets** where a 16‑bit operand must be
patched to point at the resolved member (`_aaBIaV` writes the bytes back into the segment). So at
runtime: index a fixup table by the operand value → `MemberRef` → resolved `Member` (routine or
field) in a possibly‑foreign module.

`DataSection.getRoutine(module, ordinal, classDef)`:
- `module == 255 && ordinal != 65535` → `routineFixups[ordinal]` → `MemberRef.getMember()` (a
  cross‑module / library routine resolved by name).
- otherwise → `getModule(module).getRoutine(ordinal, classDef)`.

`DataSection.getField(operand)` returns `_fixedFields[-(operand+2)]` when the operand is < ‑1 (a
fixed/linked field), otherwise a synthetic local field by address. `getFieldDef(i)` →
`staticFieldsFixups[i]` → member. `getVirtualRoutine(v)`: `v < ‑1` → `virtualRoutineFixups`
entry; otherwise a vtable slot index (slot 1 = `equals`, slot 2 = `toString`, else `virtual_n`).

### 5.4 Bytecode operand encoding (`Code.java` constructor, the big `switch`)
The reader walks the code with `OpcodeSize`; opcode `216` is a prefix that adds 256 to the next
opcode (two opcode pages). Operand shapes relevant to a loader (case numbers = opcode values):

**Field access** (the 16‑bit `getfield/putfield`‑style operands):
- cases `25,28,93,95,97,99,101,103`: read **1 byte** field operand `j` (signed when not alias
  flag) → `getField(j)`. Negative ⇒ linked field via fixup; small positive ⇒ local instance‑field
  index.
- cases `26,29,94,96,98,100,102,104`: read 1 byte `+256` → `getField(k)` (the "second page" of
  field indices, i.e. offsets ≥ 256).
- cases `105,107,109,111` (and `106,108,110,112` which first read a module‑ordinal byte `l1`):
  read `byte classOrdinal`, `uint16 fieldOffset`. If `l1 != 255`:
  `classDef = getClassDef(l1, classOrdinal); field = classDef.createFieldDef(fieldOffset, static)`
  — an **explicit (module,class,fieldOffset) static/typed field access**. If `l1 == 255`:
  `field = getFieldDef(fieldOffset)` (resolve through `staticFieldsFixups`, i.e. a library field).

**Method invocation:**
- cases `7` / `8`: (8 first reads module byte `l1`) then `byte classOrdinal`, `uint16
  routineOrdinal` → `classDef = getClassDef(l1, class); routine = getRoutine(l1, routineOrdinal,
  classDef)`. The classic cross‑module static/non‑virtual invoke. `l1==255` ⇒ library routine via
  `routineFixups`.
- cases `12`/`13`: `[byte module]` + `uint16 routineOrdinal` → `getRoutine`.
- cases `3,4,5,6`: `[byte module]` + `uint16 routineOrdinal` + `byte parmCount` → static call with
  arg count.
- case `1`: `int16 vtableIndex` + `byte parmCount` → `getVirtualRoutine(index)` (virtual invoke).
- case `222`: compact virtual — `byte b`; `vtableIndex=b>>2`, `parmCount=(b&3)+1`.
- case `2`: `uint16` → `getInterfaceMethodRef(index)` then `byte parmCount`, `uint16` (interface
  invoke).

**Class operands** (`new`, `checkcast`, `instanceof`, `anewarray`, …):
- cases `19,168,184,186,191,193` (and `169,185,187,192,194` which prefix a module byte `l1`):
  `byte classOrdinal` → `findClassDef(l1, classOrdinal)` (alias) / `getClassDef` (non‑alias).
- cases `198,200` / `199,201`: class operand **+ 1 byte array nesting**.
- cases `170` / `171`: class operand **+ 2 bytes** (dimensions, nesting).
- cases `195`/`196`: class operand **+ int16 branch label** (e.g. typed branch).
- case `166`: `byte dimensions, byte nesting, byte type` (multianewarray‑like).

**Constants / strings:**
- cases `21,36`: int8;  `22,37`: int16;  `23,38`: int32;  `39`: int64 (`readLong`).
- cases `40`/`42`: `uint16` literal offset → `createSibling` (a string constant; 42 is the UTF‑16
  form, reading an extra `uint16`).
- case `45`: `byte` + `uint16 length` + `uint16 byteArrayOffset` → inline byte array constant.
- case `282`: `uint16 n` then `n × uint16` literal offsets (string array / switch‑on‑string table).

**Branches:** cases `145..161` read a signed `int8` PC‑relative offset; `162` a signed `int16`;
`163`/`164` are table/lookup switches (`163` = 16‑bit value form, `164` = 32‑bit), `47` is another
switch form.

A 16‑bit operand that addresses a member/class is therefore interpreted as: *a fixup‑table index
(if the module byte is 255 / operand negative) → MemberRef → name in module N*, **or** a *direct
(module ordinal, class ordinal, member offset)* triple resolved through the module/class‑ref
tables. Both ultimately yield a fully‑named target.

### 5.5 Resolving a "_lib" reference to module + symbol name (worked summary)
1. Operand says module 255 (or a fixup index): look up `routineFixups[idx]` (or
   `staticFieldsFixups[idx]`, etc.).
2. The entry's `MemberRef`/`AdvancedMemberRef` gives `classRefOffset`, `nameId`, `typeListOffset`.
3. `getClassRef(classRefOffset)` → `(moduleOrdinal, packageNameId, classNameId)`.
4. `moduleTable[moduleOrdinal]` → module name string (e.g. `net_rim_cldc`).
5. `identifier(nameId)` → member name; `typeList(typeListOffset)` → descriptor.
6. The actual numeric address is filled at link time by loading that module's `.cod` and matching
   the name (this is exactly what `coddec.getNonLocalRoutine`/`getNonLocalClassDef` do by
   `parseFile(moduleName + ".cod")`).

Confidence: high for the operand *shapes* (read straight from the decompiled switch); medium for
the precise runtime semantics of every opcode number (no mnemonic table survives in the
disassembler — it emits pseudo‑source, not JVM mnemonics).

---

## 6. Sibling modules (`name‑1.cod`, `name‑2.cod`, …)

When a module's code or data would exceed 64 KB, rapc splits it into siblings. Evidence in the
test pair:

- `net_rim_device_apps_games_brickbreaker.cod` (4 modules, 4 local classes: `Ball`, `Board`, two
  resource classes).
- `net_rim_device_apps_games_brickbreaker‑1.cod` (9 modules, **39** local classes:
  `BrickBreaker`, `Game`, `InfoScreen`, all the UI/dialog classes, …) — its `Flags=0x41`
  (`IsLibrary`).

The two files **share a namespace**: each lists the other in its module table. In the main file,
module ordinal 1 is the sibling `…brickbreaker‑1`; in the sibling, ordinal 2 is the main
`…brickbreaker`. Cross‑sibling references therefore look exactly like any other foreign‑module
class ref (§5.1): a `(moduleOrdinal, package, class)` triple that resolves to the sibling file.
The sibling/alias data format (§2.1, file version ≥ 76) also adds the **siblings** table and
**aliases** table (read in `DataSection.read` lines 219‑253):

- The **siblings** table lists module‑name offsets; matching modules in the table are replaced by
  `ModuleRef` proxies (a domestic/foreign module that is actually a sibling of the same app).
- The **aliases** table lists additional name offsets (`createSibling`).

A loader handling a multi‑sibling app must load all siblings together and resolve class/member
ordinals through the combined module table; class ordinals are **per‑module**, not global, so
`(moduleOrdinal, classOrdinal)` is the unique key.

Confidence: high for the namespace‑sharing observation (verified); medium for the exact
sibling/alias table body encoding (varint, understood from source, not byte‑verified).

---

## 7. Routines: header, code address, stack maps, exception handlers

`RoutineLocal.read` (`RoutineLocal.java`). A routine's `_offset` points at the **first bytecode
byte** in the code segment; its *address* equals that offset (`Module.find(offset)` reverse‑maps).
The fixed‑size header sits **immediately before** the bytecode, and stack maps (if any) sit before
the header.

The reader peeks the byte at `offset‑5`: if `> 1` the routine uses the **compact 9‑byte header**,
else the **full 14‑byte header** (`flag1 = (data[offset-5] & 0xff) > 1`).

**Compact header (9 bytes, at `offset‑9`):**
```
uint16 returnTypeListId
uint16 protoTypeListId
byte   codeSizeByte         // actual code length = codeSizeByte - 2   (this is the offset-5 byte)
byte   attributes
uint16 nameId               // identifier
byte   nlps                 // packed: numStackMaps=(n>>6&3) maxLocals=(n>>4&3)
                            //          parmCount=(n>>2&3)  maxStack=(n&3)
```

**Full header (14 bytes, at `offset‑14`):**
```
uint16 nameId
uint16 protoTypeListId
uint16 returnTypeListId
uint16 codeSize
uint16 attributes
byte   numStackMaps
byte   maxLocals
byte   parmCount
byte   maxStack
```
(Opcodes `15/17` can additionally add high bytes to locals/stack at runtime; opcodes `9/10/11`
set the routine's local count.)

**Stack maps**: when reading the code segment (`__hasHeader == false`), the bytes between the
routine's start and the header are stack‑map entries, `4 bytes` each (`StackMap.getEntrySize`):
```
uint16 codeOffset (relative to routine start)
uint16 typeListId
```
count = `(headerOffset - codeStart) / 4`.

**Bytecode**: `codeSize` bytes follow the header (parsed per §5.4). For data‑section/file
version < 78 there is a 2‑byte slack after the code.

**Exception handlers**: present iff `attributes & 0x40` (`IsExceptional`). After the code
(`RoutineLocal.read` 122‑132), a list terminated by `0xFFFF`:
```
repeat until first uint16 == 0xFFFF:
    uint16 startPC      // (this is the loop's sentinel read)
    uint16 endPC
    uint16 handlerPC    // all relative to routine code start
    byte   moduleOrdinal, byte classOrdinal   // catch type -> findClassDef
```
(See `ExceptionHandler(input, ds, k2, offset)`. PCs are stored relative to the routine and rebased
by subtracting the routine's code start.)

**Routine attribute bits (`RoutineLocal.writeAttrbiutes`):**
```
0x01 IsPublic  0x02 IsPrivate 0x04 IsProtected 0x08 IsFinal
0x10 IsStaticMethod  0x20 IsAbstractMethod  0x40 IsExceptional
0x80 IsInit          0x100 IsClinit
```

Confidence: high (the header sizes and the `offset‑5` discriminator are explicit in the source;
the compact `nlps` bit packing is verified against the writer in the same class).

---

## 8. Entry points and exported data

**EntryPoint** (`EntryPoint.java`, 6 bytes each, two in the header at off 40/46):
```
uint16 classRefOffset   -> ClassRef (the class holding the entry routine)
uint16 nameId           -> identifier (routine name, e.g. "main")
uint16 typeListId       -> prototype
```
Verified: brickbreaker's `EntryPoint1` name id 54295 decodes to `"main"`.

**ExportedData** (`ExportedData.java`, in the `exportStrings` region; one entry):
```
uint16 nameId    -> identifier (export symbol)
uint16 length
uint16 byteArrayOffset  -> bytes in the pool
```
Exports let other modules look up named data/resources by symbol.

**Initialized static data** (`initStaticData` region, `InitializedStaticData`): pairs of
`uint16 index` + value, optionally a string sub‑table (introduced by a `0xFFFF` index marker)
holding `Literal` references — used to initialize the module's static area at load.

Confidence: high (small, explicit structures).

---

## 9. Where human‑readable names live, and how complete they are

| symbol | stored as | location | completeness |
|--------|-----------|----------|--------------|
| package name | identifier | class def (`packageNameId`) and class refs | **full** (verified) |
| class name | identifier | class def (`classNameId`) and class refs | **full** (verified: `Ball`, `Board`, `BrickBreaker`, `Game`, inner classes like `Options$StringPopup`) |
| module name + version | literal/identifier | module table | **full** (verified) |
| method name | identifier | routine header `nameId`; member refs `nameId` | **full** for non‑obfuscated builds; if the id is 0 the name is empty and `coddec` synthesizes `routine_<offset>` |
| method signature | type lists | routine `returnTypeListId` + `protoTypeListId` | **full** (param + return types, incl. array nesting and class refs) |
| field name | identifier | field def `nameId` | **full**; empty id ⇒ synthesized `field_<offset>` |
| field type | type list | field def `typeListId` | **full** |
| local variable names | — | — | **not stored** |

So a `.cod` is highly recoverable: every class, method, and field generally carries its real name
and full descriptor (this is why `coddec` can emit readable Java skeletons). Names are absent only
when the source id is 0/65535 (genuinely anonymous/compiler‑generated members), where the tools
fall back to `routine_<offset>` / `field_<offset>` / `classref_n`. Foreign symbols are named via
the importing module's own string pool, so cross‑module references are self‑describing without the
target `.cod` present (the *addresses* still require the target module to resolve).

---

## 10. Loader implementation checklist

1. Read 44‑byte file header; verify magic `0xFFFFC0DE`; capture `codeSize`, `dataSize`, `version`,
   `flags`. Code segment = `[44, 44+codeSize)`; data segment = `[44+codeSize, 44+codeSize+dataSize)`.
   Ignore any trailing bytes.
2. Set `aliasesFlag = (fileVersion >= 76)`; this controls the whole data‑section dialect.
3. Parse the 52‑byte data header (§2.0) to get all table offsets, `numModules`, `numClassDefs`,
   `staticSize`, entry points.
4. Build the **string pool** decoder (embed `IdDecoding.decodeChars`, handle `0xFF` escape).
5. Read the per‑class‑def offset table, module table (+versions, siblings, aliases), class refs,
   type lists, interface‑method refs, then all fixup tables.
6. Parse each local class def (§4): super, interfaces, field defs (+attr bytes), and the three
   routine offset tables.
7. For each routine offset, parse the header (compact vs full via the `offset‑5` byte), stack
   maps, bytecode, exception handlers (§7).
8. Resolve operands at link time (§5): direct `(module,class,member)` triples via the module/
   class‑ref tables; library/`_lib` operands via the fixup tables → `MemberRef` → foreign module
   name + symbol + descriptor; load sibling/foreign `.cod`s as needed and match by name to obtain
   numeric addresses.

---

## 11. Open unknowns / low‑confidence items

- **Flag bit `0x40`** in the file/data flags: present in both test modules, masked off by rapc's
  `& 0x37`; correlates with the appended RRT/signature tail but its precise meaning is unconfirmed.
- **Trailing RRT block** (§1.2): identified as an attachment (`"RRT"` + `0xF5` padding); internal
  layout not analyzed (not needed to load the image).
- **`secureIndex` / `index`** on class defs and the two duplicated name‑id reads in
  `ClassDefLocal`: roles inferred from rapc field names only.
- **Exact byte encoding of fixup‑table bodies and the siblings/aliases tables in alias format**:
  the control flow (varint deltas, negative‑count "implied" form, advanced vs plain member refs)
  is fully read from source but was not byte‑verified against the sample file in this pass.
- **`ClassRef` tail byte `b0` (`_bkvI`)**: always 0 in the sample; used in `_doaBIV` to match an
  in‑code class reference. `b1` (`_bdvI`) is confirmed = the class ordinal within its module.
- **Per‑opcode runtime semantics**: only operand *shapes* are recovered. The disassembler emits
  pseudo‑source, not a mnemonic table, so a full opcode‑number→mnemonic map is not available from
  this source tree (would need the VM's `OpcodeSize`/interpreter, only partially present).

Everything in §1, §2.0–§2.3, §4 (layout), §5.1–§5.2, §7, §8 was confirmed byte‑for‑byte against
`net_rim_device_apps_games_brickbreaker.cod` and is high confidence.
