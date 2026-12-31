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

package dev.codloader.cod;

import java.nio.file.Path;
import java.util.List;

/** Debug CLI: dump the parsed structure of a COD file. */
public final class DumpTool {
    public static void main(String[] args) throws Exception {
        for (String arg : args) {
            List<CodModule> mods = CodContainer.open(Path.of(arg));
            for (CodModule m : mods) {
                System.out.println("==== " + m.fileName + "  fileVersion=" + m.fileVersion
                        + " dsVersion=" + m.dsVersion + " alias=" + m.aliasFormat
                        + " code=" + m.code.length + " data=" + m.data.length
                        + " staticSize=" + m.staticSize);
                System.out.println("-- modules:");
                for (int i = 0; i < m.modules.size(); i++) {
                    CodModule.ModuleUse u = m.modules.get(i);
                    System.out.println("   [" + i + "] " + u.name() + " v" + u.version() + (u.sibling() ? " (sibling)" : ""));
                }
                if (m.entry1 != null) System.out.println("-- entry1: " + m.entry1.name());
                if (m.entry2 != null) System.out.println("-- entry2: " + m.entry2.name());
                System.out.println("-- classRefs: " + m.classRefs.size());
                for (CodModule.ClassRef cr : m.classRefs) {
                    System.out.println("   [" + cr.index + "] mod=" + cr.moduleOrdinal + " " + cr.fqn()
                            + " b0=" + cr.b0 + " ord=" + cr.classOrdinal);
                }
                System.out.println("-- fixups: routine=" + m.routineFixups.size()
                        + " staticRoutine=" + m.staticRoutineFixups.size()
                        + " virtual=" + m.virtualRoutineFixups.size()
                        + " field=" + m.fieldFixups.size()
                        + " staticField=" + m.staticFieldFixups.size()
                        + " interfaceRefs=" + m.interfaceRefs.size()
                        + " patchedOffsets=" + m.patches.size());
                for (int i = 0; i < Math.min(10, m.routineFixups.size()); i++) {
                    CodModule.FixupEntry e = m.routineFixups.get(i);
                    System.out.println("   routine[" + i + "] " + e.ref.classRef.fqn() + "." + e.ref.name
                            + " patches=" + e.patchOffsets.length);
                }
                for (int i = 0; i < Math.min(10, m.virtualRoutineFixups.size()); i++) {
                    CodModule.FixupEntry e = m.virtualRoutineFixups.get(i);
                    System.out.println("   virtual[" + i + "] " + e.ref.classRef.fqn() + "." + e.ref.name);
                }
                System.out.println("-- classes: " + m.classes.size());
                for (CodModule.ClassDef c : m.classes) {
                    System.out.println("   class " + c.fqn() + " super=(" + c.superModOrd + "," + c.superClsOrd
                            + ") attrs=0x" + Integer.toHexString(c.attributes)
                            + " fields=" + c.fields.size() + " statics=" + c.staticFields.size()
                            + " v/n/s=" + c.virtualRoutines.size() + "/" + c.nonvirtualRoutines.size()
                            + "/" + c.staticRoutines.size());
                    for (CodModule.Routine rt : c.staticRoutines) {
                        if (rt != null) System.out.println("      static " + rt.name + " @" + rt.codeOffset
                                + " len=" + rt.codeLength + " locals=" + rt.maxLocals + " parms=" + rt.parmCount);
                    }
                    for (CodModule.Routine rt : c.virtualRoutines) {
                        if (rt != null) System.out.println("      virtual[" + rt.vtIndexInClass + "] " + rt.name
                                + " @" + rt.codeOffset + " len=" + rt.codeLength);
                    }
                    for (CodModule.FieldDef f : c.fields) {
                        System.out.println("      field[" + f.index + "] " + f.name);
                    }
                    for (CodModule.FieldDef f : c.staticFields) {
                        System.out.println("      static field @" + f.address + " " + f.name);
                    }
                }
                System.out.println("-- initStatics: " + m.initStatics.size() + " strings: " + m.initStaticStrings.size());
                m.initStaticStrings.forEach((k, v) -> System.out.println("   [" + k + "] \"" + v + "\""));
            }
        }
    }
}
