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
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reports every library member an app references that the shim classpath does
 * not provide — the to-do list for porting a new app.
 *
 * Usage: MissingShimsTool <lib-dir> <app.cod> [more.cod...]
 */
public final class MissingShimsTool {

    public static void main(String[] args) throws Exception {
        World w = new World(Path.of(args[0]));
        for (int i = 1; i < args.length; i++) w.loadApp(Path.of(args[i]));
        TreeSet<String> missing = new TreeSet<>();
        for (CodModule m : new ArrayList<>(w.modulesByName.values())) {
            if (!w.isApp(m)) continue;
            check(w, m, m.routineFixups, missing, false);
            check(w, m, m.staticRoutineFixups, missing, true);
            check(w, m, m.virtualRoutineFixups, missing, false);
            for (CodModule.FixupEntry e : m.staticFieldFixups) checkField(w, m, e, missing);
            for (CodModule.FixupEntry e : m.fieldFixups) {
                if (e.ref.typeListOff >= 0) checkField(w, m, e, missing);
            }
            for (CodModule.InterfaceRef ir : m.interfaceRefs) {
                ClassInfo itf;
                try {
                    itf = w.resolve(m, ir.moduleOrdinal, ir.classOrdinal);
                } catch (Exception ex) {
                    continue;
                }
                if (itf == null || itf.isApp) continue;
                String desc = safeDesc(w, m, ir);
                if (desc != null && !hasMethod(itf.fqn(), ir.name, desc)) {
                    missing.add(itf.fqn() + "  " + ir.name + desc + "  [interface]");
                }
            }
            // inherited lib methods reached through refs on app classes
            checkInherited(w, m, missing);
        }
        missing.forEach(System.out::println);
        System.out.println("missing=" + missing.size());
        if (!missing.isEmpty()) System.exit(1);
    }

    private static String safeDesc(World w, CodModule m, CodModule.InterfaceRef ir) {
        try {
            return w.methodDescriptor(m, m.typeList(ir.protoTypeListOff), m.firstType(ir.returnTypeListOff), true);
        } catch (Exception e) {
            return null;
        }
    }

    private static void check(World w, CodModule m, List<CodModule.FixupEntry> t, Set<String> missing, boolean stat) {
        for (CodModule.FixupEntry e : t) {
            ClassInfo owner;
            try {
                owner = w.resolve(m, e.ref.classRef);
            } catch (Exception ex) {
                continue;
            }
            if (owner == null || owner.isApp) continue;
            String desc;
            try {
                desc = w.memberDesc(m, e.ref, stat);
            } catch (Exception ex) {
                continue;
            }
            String name = e.ref.name;
            if (name.equals("<init>")) {
                if (!hasCtor(owner.fqn(), desc)) missing.add(owner.fqn() + "  <init>" + desc);
            } else if (!hasMethod(owner.fqn(), name, desc)) {
                missing.add(owner.fqn() + "  " + name + desc + (stat ? "  [static]" : ""));
            }
        }
    }

    private static void checkInherited(World w, CodModule m, Set<String> missing) {
        for (List<CodModule.FixupEntry> t : List.of(m.routineFixups, m.staticRoutineFixups, m.virtualRoutineFixups)) {
            for (CodModule.FixupEntry e : t) {
                ClassInfo owner;
                try {
                    owner = w.resolve(m, e.ref.classRef);
                } catch (Exception ex) {
                    continue;
                }
                if (owner == null || !owner.isApp) continue;
                String name = e.ref.name;
                if (name.startsWith("<")) continue;
                String desc;
                try {
                    desc = w.memberDesc(m, e.ref, t == m.staticRoutineFixups);
                } catch (Exception ex) {
                    continue;
                }
                boolean declared = false;
                for (ClassInfo c = owner; c != null && c.isApp; c = c.superClass()) {
                    if (c.findRoutine(name, desc) != null) {
                        declared = true;
                        break;
                    }
                }
                if (declared) continue;
                ClassInfo libAnc = owner;
                while (libAnc != null && libAnc.isApp) libAnc = libAnc.superClass();
                if (libAnc == null) continue;
                if (!hasMethod(libAnc.fqn(), name, desc)) {
                    missing.add(libAnc.fqn() + "  " + name + desc + "   (inherited via " + owner.fqn() + ")");
                }
            }
        }
    }

    private static void checkField(World w, CodModule m, CodModule.FixupEntry e, Set<String> missing) {
        ClassInfo owner;
        try {
            owner = w.resolve(m, e.ref.classRef);
        } catch (Exception ex) {
            return;
        }
        if (owner == null || owner.isApp) return;
        try {
            Class<?> c = Class.forName(owner.fqn(), false, MissingShimsTool.class.getClassLoader());
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                try {
                    k.getDeclaredField(e.ref.name);
                    return;
                } catch (NoSuchFieldException ignored) {}
            }
            missing.add(owner.fqn() + "  field " + e.ref.name);
        } catch (Throwable t) {
            missing.add(owner.fqn() + "  [class missing]");
        }
    }

    private static boolean hasMethod(String cls, String name, String desc) {
        try {
            Class<?> c = Class.forName(cls, false, MissingShimsTool.class.getClassLoader());
            List<Class<?>> params = paramClasses(desc);
            for (Class<?> k = c; k != null; k = k.getSuperclass()) {
                for (var mm : k.getDeclaredMethods()) {
                    if (mm.getName().equals(name) && Arrays.asList(mm.getParameterTypes()).equals(params)) return true;
                }
            }
            for (Class<?> itf : allInterfaces(c, new HashSet<>())) {
                for (var mm : itf.getDeclaredMethods()) {
                    if (mm.getName().equals(name) && Arrays.asList(mm.getParameterTypes()).equals(params)) return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Set<Class<?>> allInterfaces(Class<?> c, Set<Class<?>> out) {
        for (; c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) {
                if (out.add(i)) allInterfaces(i, out);
            }
        }
        return out;
    }

    private static boolean hasCtor(String cls, String desc) {
        try {
            Class<?> c = Class.forName(cls, false, MissingShimsTool.class.getClassLoader());
            List<Class<?>> params = paramClasses(desc);
            for (var k : c.getDeclaredConstructors()) {
                if (Arrays.asList(k.getParameterTypes()).equals(params)) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static List<Class<?>> paramClasses(String desc) throws Exception {
        List<Class<?>> out = new ArrayList<>();
        int i = 1;
        while (desc.charAt(i) != ')') {
            int start = i;
            while (desc.charAt(i) == '[') i++;
            if (desc.charAt(i) == 'L') i = desc.indexOf(';', i);
            i++;
            out.add(classOf(desc.substring(start, i)));
        }
        return out;
    }

    private static Class<?> classOf(String d) throws Exception {
        return switch (d.charAt(0)) {
            case 'Z' -> boolean.class;
            case 'B' -> byte.class;
            case 'C' -> char.class;
            case 'S' -> short.class;
            case 'I' -> int.class;
            case 'J' -> long.class;
            case 'F' -> float.class;
            case 'D' -> double.class;
            case '[' -> Class.forName(d.replace('/', '.'), false, MissingShimsTool.class.getClassLoader());
            default -> Class.forName(d.substring(1, d.length() - 1).replace('/', '.'), false, MissingShimsTool.class.getClassLoader());
        };
    }

    private MissingShimsTool() {}
}
