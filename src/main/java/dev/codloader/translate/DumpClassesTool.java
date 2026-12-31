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

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Translates every class of the given cods to a JVM classfile without loading it,
 * so the output can be fed to a Java decompiler.
 *
 * Usage: DumpClassesTool &lt;lib-dir&gt; &lt;out-dir&gt; &lt;app.cod&gt; [more.cod...]
 */
public final class DumpClassesTool {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: DumpClassesTool <lib-dir> <out-dir> <app.cod> [more.cod...]");
            System.exit(2);
        }
        World world = new World(Path.of(args[0]));
        Path out = Path.of(args[1]);
        for (int i = 2; i < args.length; i++) world.loadApp(Path.of(args[i]));
        int ok = 0, fail = 0;
        for (String fqn : world.appClassNames()) {
            try {
                byte[] bytes = new Emitter(world, world.byFqn(fqn)).emit();
                Path p = out.resolve(fqn.replace('.', '/') + ".class");
                Files.createDirectories(p.getParent());
                Files.write(p, bytes);
                ok++;
            } catch (Throwable t) {
                fail++;
                System.err.println("FAIL " + fqn + ": " + t);
            }
        }
        System.out.println("dumped ok=" + ok + " fail=" + fail);
    }
}
