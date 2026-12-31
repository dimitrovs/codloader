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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Enumerates the library API surface referenced by an app: every foreign
 * class, method (with descriptor) and field the translated code can touch.
 * This is the to-do list for the shim library.
 */
public final class SurfaceTool {
    public static void main(String[] args) throws Exception {
        World w = new World(Path.of(args[0]));
        for (int i = 1; i < args.length; i++) w.loadApp(Path.of(args[i]));

        Map<String, TreeSet<String>> byClass = new TreeMap<>();
        Map<String, String> classMeta = new TreeMap<>();

        List<CodModule> appModules = new ArrayList<>();
        for (CodModule m : w.modulesByName.values()) if (w.isApp(m)) appModules.add(m);

        for (CodModule m : appModules) {
            // class refs to foreign modules
            for (CodModule.ClassRef cr : m.classRefs) {
                if (cr.moduleOrdinal == 0) continue;
                CodModule.ModuleUse use = m.modules.get(cr.moduleOrdinal);
                if (use.sibling()) continue;
                noteClass(w, byClass, classMeta, cr.fqn());
            }
            // member refs
            for (List<CodModule.FixupEntry> table : List.of(m.routineFixups, m.staticRoutineFixups,
                    m.virtualRoutineFixups, m.staticFieldFixups)) {
                boolean isField = table == m.staticFieldFixups;
                for (CodModule.FixupEntry e : table) {
                    addMember(w, m, byClass, classMeta, e.ref, isField,
                            table == m.staticRoutineFixups || isField);
                }
            }
            for (CodModule.FixupEntry e : m.fieldFixups) {
                if (e.ref.typeListOff < 0) continue;  // local
                addMember(w, m, byClass, classMeta, e.ref, true, false);
            }
            for (CodModule.InterfaceRef ir : m.interfaceRefs) {
                ClassInfo ci = w.resolve(m, ir.moduleOrdinal, ir.classOrdinal);
                if (ci != null && w.isApp(ci.module)) continue;
                String fqn = ci != null ? ci.fqn() : "?";
                noteClass(w, byClass, classMeta, fqn);
                String desc = safeDesc(w, ci != null ? ci.module : m, ir.protoTypeListOff, ir.returnTypeListOff, true);
                byClass.get(fqn).add("  iface  " + ir.name + desc);
            }
            // supers/interfaces of app classes that are lib classes
            for (CodModule.ClassDef c : m.classes) {
                ClassInfo ci = w.byFqn(c.fqn());
                ClassInfo sup = ci.superClass();
                if (sup != null && !sup.isApp) noteClass(w, byClass, classMeta, sup.fqn());
                for (ClassInfo itf : ci.interfaces()) {
                    if (!itf.isApp) noteClass(w, byClass, classMeta, itf.fqn());
                }
            }
        }

        for (Map.Entry<String, TreeSet<String>> e : byClass.entrySet()) {
            System.out.println("CLASS " + e.getKey() + classMeta.getOrDefault(e.getKey(), ""));
            for (String s : e.getValue()) System.out.println(s);
        }
    }

    private static void addMember(World w, CodModule m, Map<String, TreeSet<String>> byClass,
                                  Map<String, String> classMeta, CodModule.MemberRef ref,
                                  boolean isFieldTable, boolean isStaticish) {
        CodModule.ClassRef cr = ref.classRef;
        if (cr.moduleOrdinal == 0) return;
        CodModule.ModuleUse use = m.modules.get(cr.moduleOrdinal);
        if (use.sibling()) return;
        String fqn = cr.fqn();
        noteClass(w, byClass, classMeta, fqn);
        String entry;
        if (isFieldTable && ref.advTypeListOff < 0) {
            String t = ref.typeListOff >= 0 ? safeType(w, m, ref.typeListOff) : "?";
            entry = "  field  " + ref.name + " : " + t;
        } else {
            String desc;
            try {
                desc = w.memberDesc(m, ref, isStaticish) + (isStaticish ? "  [static]" : "");
            } catch (Exception e) {
                desc = "(?)? [" + e.getMessage() + "]";
            }
            entry = "  method " + ref.name + desc;
        }
        byClass.get(fqn).add(entry);
    }

    private static String safeType(World w, CodModule m, int off) {
        try {
            CodModule.TypeDesc t = m.firstType(off);
            return t == null ? "?" : w.typeDescriptor(m, t);
        } catch (Exception e) {
            return "?(" + e.getMessage() + ")";
        }
    }

    private static String safeDesc(World w, CodModule m, int protoOff, int retOff, boolean iface) {
        try {
            List<CodModule.TypeDesc> proto = protoOff >= 0 ? m.typeList(protoOff) : List.of();
            CodModule.TypeDesc ret = retOff >= 0 ? m.firstType(retOff) : null;
            return w.methodDescriptor(m, proto, ret, false) + "   [proto raw]";
        } catch (Exception e) {
            return "(?)?   [" + e.getMessage() + "]";
        }
    }

    private static void noteClass(World w, Map<String, TreeSet<String>> byClass, Map<String, String> classMeta, String fqn) {
        byClass.computeIfAbsent(fqn, k -> new TreeSet<>());
        if (!classMeta.containsKey(fqn)) {
            ClassInfo ci = w.byFqn(fqn);
            if (ci == null) {
                try {
                    // force-load via known prefixes is not possible here; leave unknown
                } catch (Exception ignored) {}
            }
            ci = w.byFqn(fqn);
            if (ci != null) {
                StringBuilder sb = new StringBuilder();
                ClassInfo sup = ci.superClass();
                sb.append("  extends ").append(sup == null ? "-" : sup.fqn());
                if (ci.isInterface()) sb.append("  (interface)");
                classMeta.put(fqn, sb.toString());
            } else {
                classMeta.put(fqn, "");
            }
        }
    }
}
