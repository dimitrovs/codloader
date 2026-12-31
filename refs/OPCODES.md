# RIM VM (COD) instruction set — decoded from rapc/coddec sources

Sources of truth (decompiled rapc inside coddec):
- `net/rim/tools/compiler/vm/Opcodes.java` — opcode names (index = opcode; 256.. = `op01xx`-page)
- `net/rim/tools/compiler/vm/OpcodeSize.java` — total instruction sizes (0 = variable, -1 invalid)
- `net/rim/tools/compiler/codfile/Code.java` ctor — operand decoding (THE spec below)

General model:
- Stack machine like JVM. Locals/stack slots are 32-bit; `long`/`double` use 2 slots ("l" ops).
- **No float/double-specific load/store**: floats live in int slots (raw bits), doubles in long
  slots (raw bits). Float/double arithmetic ops are on the extended page: prefix byte `0xD8`
  (`op01xx`, opcode 216) adds 256 to the next opcode byte.
- Code stream is little-endian?? NO — operands read via StructuredInputStream readShort/readInt
  (big-endian Java semantics assumed; verify against real file — header fields are LE, code
  operands appear BE per coddec's readers... CONFIRM during loader bring-up).
- Branch targets: `target = (offset of the operand field) + relValue`, i.e. relative to the
  position of the operand itself (not the opcode), within the routine's code blob.

## Opcode map (number → name → total size → operands → semantics)

Invokes:
- 1  invokevirtual        4  s2 vtIndex, u1 nargs        — dispatch via module vtable slot
- 222 invokevirtual_short 2  u1 packed: vtIndex=b>>2, nargs=(b&3)+1
- 2  invokeinterface      6  u2 ifaceMethodRef, u1 nargs, u2 (extra/hash)
- 3  invokenonvirtual     4  u2 routineRef, u1 nargs     — like invokespecial w/o init semantics
- 4  invokenonvirtual_lib 5  u1 modRef, u2 routineRef, u1 nargs
- 5  invokespecial        4  u2 routineRef, u1 nargs
- 6  invokespecial_lib    5  u1 modRef, u2 routineRef, u1 nargs
- 7  invokestatic         4  u1 classRef, u2 routineRef
- 8  invokestatic_lib     5  u1 modRef, u1 classRef, u2 routineRef
- 9/10/11 i/·/l invokenative 4  u1 nargs, u2 nativeId    — returns int/void/long
- 12 jumpspecial          3  u2 routineRef               — tail-call (jump), no new frame
- 13 jumpspecial_lib      4  u1 modRef, u2 routineRef
- 219/220 invokestaticqc(_lib) — quickened, never on disk (coddec: "unexpected opcode")

Frame setup / sync / return:
- 14 enter 1; 15 enter_wide 4 (u1,u1,u1: counts hi-bytes for locals/stack);
  16 xenter 1; 17 xenter_wide 4 — x-variants for synchronized/special; treat as enter
- 221 enter_narrow 1
- 18 synch 1 — monitorenter(this); 19 synch_static 2 (u1 classRef) — monitorenter(class)
- 20 clinit_wait 2 (u1) — wait for class init
- 21 ireturn_bipush 2 (s1) — return constant; 22 ireturn_sipush 3 (s2); 23 ireturn_iipush 5 (s4)
- 24 ireturn 1; 27 areturn 1; 30 lreturn 1; 31 return 1
- 25 ireturn_field 2 (u1 fieldIdx) — return this.field; 26 ireturn_field_wide (idx+256)
- 28/29 areturn_field(_wide) — same for refs
- 32 clinit_return 1 — return from <clinit>; 33 noenter_return 1
- 93 putfield_return 2 — this.field = pop, return; 94 wide (+256)

Constants:
- 34 aconst_null; 35 iconst_0; 44 iconst_1
- 36 bipush 2 (s1); 37 sipush 3 (s2); 38 iipush 5 (s4); 39 lipush 9 (s8)
- 40 ldc 3 (u2 dataOffset) — String literal at data-section offset
- 42 ldc_unicode 5 (u2 skipped, u2 dataOffset) — UTF-16 string
- 223 ldc_nullstr 1 — empty string ""
- 45 arrayinit 6 (u1 elemKind, u2 byteLength, u2 dataOffset) — primitive array from data blob; the length is in bytes for every element kind
- 282 stringarrayinit var (u2 n, then n×u2 dataOffsets) — String[]

Loads/stores (locals): idx ops: 49 iload u1; 50 iload_wide u2; 51 aload u1; 52 aload_wide u2;
53 lload u1; 54 lload_wide u2; 55-62 iload_0..7; 63-70 aload_0..7;
71 istore u1; 72 istore_wide u2; 73 astore u1; 74 astore_wide u2; 75 lstore u1; 76 lstore_wide u2;
77-84 istore_0..7; 85-92 astore_0..7

Instance fields (operand = u1 index into module's field-ref table; _wide adds 256;
NB if DataSection flag `_YvZ` aka "unsigned fields" is set, byte read unsigned else signed):
- 95 putfield / 96 putfield_wide; 97 lputfield / 98; 99 getfield / 100; 101 lgetfield / 102;
- 103 aload_0_getfield / 104 — fused `this.field` push
(25/26/28/29/93/94 return-forms above use the same field table)

Statics (operand = u1 classRef [+u1 modRef for _lib], u2 staticFieldAddr in data section;
modRef byte value 255 = "field by module-level id" form):
- 105 putstatic / 106 putstatic_lib; 107 lputstatic / 108 lputstatic_lib;
- 109 getstatic / 110 getstatic_lib; 111 lgetstatic / 112 lgetstatic_lib

Conversions / arith (1 byte, JVM semantics): 113 i2b, 114 i2s, 115 i2c, 116 i2l, 117 l2i,
118 ineg, 119 lneg, 122 iadd, 123 ladd, 124 isub, 125 lsub, 126 imul, 127 lmul, 128 idiv,
129 ldiv, 130 irem, 131 lrem, 132 iand, 133 land, 134 ior, 135 lor, 136 ixor, 137 lxor,
138 ishl, 139 lshl, 140 ishr, 141 lshr, 142 iushr, 143 lushr, 144 lcmp
- 120 iinc 3 (u1 idx, s1 delta); 121 iinc_wide 5 (u2 idx, s2 delta)

Branches (operand: s1, target relative to operand byte): 145 if_icmpeq, 146 if_acmpeq, 147 ifeq,
148 if_icmpne, 149 if_acmpne, 150 ifne, 151 if_icmpgt, 152 ifgt, 153 if_icmpge, 154 ifge,
155 if_icmplt, 156 iflt, 157 if_icmple, 158 ifle, 159 ifnull, 160 ifnonnull, 161 goto
- 162 goto_w 3 (s2 rel)
- 163 lookupswitch_short var: u2 n, n×(s2 match, s2 rel), trailing s2 default-rel
- 164 lookupswitch var: u2 n, n×(s4 match, s2 rel), trailing s2 default-rel
- 47 tableswitch var: u2 nlabels, s4 low, then nlabels×s2 rel; FIRST entry (index 0) = default,
  entries 1..n-1 = cases low..  (write side: "table 0 default"; verify on real code)

Arrays:
- 165 newarray 2 (u1 elemKind); 167 arraylength
- 168 newarray_object 2 (u1 classRef); 169 newarray_object_lib 3 (u1 modRef, u1 classRef)
- 166 multianewarray 4 (u1,u1,u1: kind?, dims, ?)
- 170 multianewarray_object 4 (u1 classRef, u1 dims, u1 ?); 171 _lib 5 (+u1 modRef first)
- loads: 172 baload, 173 saload, 174 caload, 175 iaload, 176 aaload, 177 laload
- stores: 178 bastore, 179 castore, 180 sastore, 181 iastore, 182 aastore, 183 lastore
- elemKind values: TBD from Constants.java (byte/boolean/char/short/int/long/object)

Objects / classes (u1 classRef, _lib adds leading u1 modRef):
- 184 new / 185 new_lib
- 186 clinit / 187 clinit_lib 2/3 — force class init (translate to no-op or ensure-init)
- 188 athrow
- 191 instanceof / 192 instanceof_lib; 193 checkcast / 194 checkcast_lib
- 189 instanceof_array 3 (u1, s1); 190 checkcast_array 3 (u1, s1) — primitive array types
- 198/199 instanceof_arrayobject(_lib); 200/201 checkcast_arrayobject(_lib) — Type[] checks
  (198: u1 classRef, u1 dims?; +modRef for lib) — decode: getClassDef + u1 extra
- 195 checkcastbranch 4 (u1 classRef, s2 rel); 196 _lib 5 (+modRef) — checked cast w/ branch
- 197 checkcastbranch_array 5 (u1,u1, s2 rel)

Stack / misc (1 byte unless noted): 202 monitorenter, 203 monitorexit, 204 nop, 205 pop,
206 pop2, 207 dup, 208 dup2, 209 dup_x1, 210 dup_x2, 211 dup2_x1, 212 dup2_x2, 213 swap,
215 isreal (push 1 if real device, 0 if simulator? verify), 217 stringlength,
218 stringaload (s.charAt), 0 breakpoint, 204 nop, 250 halt, 251 threaddeath

Extended page (prefix 0xD8; all 1 byte after prefix, JVM float/double semantics but operating
on raw-bits int/long stack slots): 256 fadd, 257 dadd, 258 fsub, 259 dsub, 260 fmul, 261 dmul,
262 fdiv, 263 ddiv, 264 frem, 265 drem, 266 fneg, 267 dneg, 268 i2f, 269 i2d, 270 l2f, 271 l2d,
272 f2i, 273 f2l, 274 f2d, 275 d2i, 276 d2l, 277 d2f, 278 fcmpl, 279 fcmpg, 280 dcmpl, 281 dcmpg,
285 dconst_0, 286 dconst_1, 288 fconst_1, 289 fconst_2 (seen in the 7.1 browser cods; 287 is
assumed to be fconst_0, which rapc otherwise writes as `isreal iconst_0`; 283/284 not seen)

## Translation notes (COD → JVM via ASM)
- floats/doubles: keep int/long slots; at ext-page ops emit Float.intBitsToFloat /
  Float.floatToRawIntBits (and Double equivalents) around the real JVM op. l2f means
  (float)(long) — i.e. interpret the 2-slot value AS long, result raw float bits in int slot.
  CAREFUL: l2f vs "d2f-like"? l2f converts a *long integer* to float (matches JVM l2f), since
  doubles would use d2f (277). Same logic: i2f = (float)intValue.
- fused field ops (aload_0_getfield, ireturn_field, putfield_return) expand to sequences.
- jumpspecial: translate as invoke + return-of-matching-type.
- clinit/clinit_lib/clinit_wait: JVM handles initialization automatically — drop, or touch class.
- synch/synch_static: monitorenter on this / on class object at method entry (method came from
  `synchronized`); simpler: mark translated method ACC_SYNCHRONIZED and drop these +
  corresponding monitorexit? RIM emits explicit monitorexit before returns — must drop those too;
  safer to translate literally: synch → aload_0, monitorenter.
- halt / threaddeath / breakpoint: throw InternalError (shouldn't be reached).
- isreal: push 0 (we're a "simulator").
