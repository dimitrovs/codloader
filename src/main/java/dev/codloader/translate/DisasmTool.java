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

package dev.codloader.translate;

import dev.codloader.cod.CodModule;

import java.nio.file.Path;
import java.util.List;

/** Debug CLI: disassemble app routines with resolved operands. */
public final class DisasmTool {
    public static void main(String[] args) throws Exception {
        Path libDir = Path.of(args[0]);
        World w = new World(libDir);
        w.loadApp(Path.of(args[1]));
        String classFilter = args.length > 2 ? args[2] : null;
        String methodFilter = args.length > 3 ? args[3] : null;

        for (CodModule m : List.copyOf(w.modulesByName.values())) {
            if (!w.isApp(m)) continue;
            for (CodModule.ClassDef c : m.classes) {
                if (classFilter != null && !c.fqn().endsWith(classFilter)) continue;
                ClassInfo ci = w.byFqn(c.fqn());
                System.out.println("class " + c.fqn() + " extends "
                        + (ci.superClass() == null ? "-" : ci.superClass().fqn())
                        + "  vtable=" + ci.vtable().size());
                for (List<CodModule.Routine> list : List.of(c.virtualRoutines, c.nonvirtualRoutines, c.staticRoutines)) {
                    for (CodModule.Routine r : list) {
                        if (r == null) continue;
                        if (methodFilter != null && !r.name.equals(methodFilter)) continue;
                        String desc;
                        try {
                            desc = w.methodDescriptor(m, r.protoTypes, r.returnType, !r.isStatic());
                        } catch (Exception e) {
                            desc = "<desc error: " + e.getMessage() + ">";
                        }
                        System.out.println("  " + (r.isStatic() ? "static " : "") + r.name + desc
                                + "  @" + r.codeOffset + " len=" + r.codeLength
                                + " locals=" + r.maxLocals + " parms=" + r.parmCount + " stack=" + r.maxStack
                                + " attrs=0x" + Integer.toHexString(r.attributes));
                        try {
                            List<Insn> insns = new Decoder(w, m, r).decode();
                            for (Insn in : insns) {
                                System.out.println("    " + format(w, m, in));
                            }
                        } catch (Exception e) {
                            System.out.println("    DECODE ERROR: " + e);
                        }
                        for (CodModule.Handler h : r.handlers) {
                            System.out.println("    handler [" + h.startPC() + "," + h.endPC() + ") -> "
                                    + h.handlerPC() + " catch (" + h.catchModOrd() + "," + h.catchClsOrd() + ")");
                        }
                    }
                }
            }
        }
    }

    static String format(World w, CodModule m, Insn in) {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("%4d: %-24s", in.pc, Op.NAMES[in.op]));
        if (in.member != null) sb.append(" lib:").append(in.member.classRef.fqn()).append('.').append(in.member.name);
        if (in.routine != null) sb.append(" local:").append(in.routine.owner != null ? in.routine.owner.fqn() : "?").append('.').append(in.routine.name);
        if (in.iface != null) sb.append(" iface:").append(in.iface.name);
        if (in.classRef != null) sb.append(" class:").append(in.classRef.fqn());
        if (in.fieldSlot != null) sb.append(" field:").append(in.fieldSlot.owner.fqn()).append('.').append(in.fieldSlot.field.name);
        if (in.staticField != null) sb.append(" static:").append(in.staticField.owner.fqn()).append('.').append(in.staticField.name);
        if (in.vtIndex != Integer.MIN_VALUE) sb.append(" vt=").append(in.vtIndex);
        if (in.op == Op.GETFIELD || in.op == Op.PUTFIELD || in.op == Op.LGETFIELD || in.op == Op.LPUTFIELD
                || in.op == Op.ALOAD_0_GETFIELD || in.op == Op.GETFIELD_WIDE || in.op == Op.PUTFIELD_WIDE) {
            if (in.fieldSlot == null && in.member == null) sb.append(" slot=").append(in.a);
        }
        if (in.target >= 0) sb.append(" -> ").append(in.target);
        if (in.str != null) sb.append(" \"").append(in.str).append('"');
        if (in.op == Op.BIPUSH || in.op == Op.SIPUSH || in.op == Op.IIPUSH || in.op == Op.LIPUSH) sb.append(' ').append(in.lconst);
        if (in.argCount > 0) sb.append(" nargs=").append(in.argCount);
        return sb.toString();
    }
}
