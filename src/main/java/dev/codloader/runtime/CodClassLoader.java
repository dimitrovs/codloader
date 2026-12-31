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

package dev.codloader.runtime;

import dev.codloader.translate.ClassInfo;
import dev.codloader.translate.Emitter;
import dev.codloader.translate.World;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Defines translated COD classes on demand. */
public final class CodClassLoader extends ClassLoader {

    private final World world;
    private final Map<String, byte[]> emitted = new HashMap<>();
    private Path dumpDir;

    public CodClassLoader(World world, ClassLoader parent) {
        super(parent);
        this.world = world;
    }

    public void setDumpDir(Path dir) { this.dumpDir = dir; }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        ClassInfo ci = world.byFqn(name);
        if (ci == null || !ci.isApp) throw new ClassNotFoundException(name);
        byte[] bytes = emitted.computeIfAbsent(name, n -> new Emitter(world, ci).emit());
        if (dumpDir != null) {
            try {
                Path p = dumpDir.resolve(name.replace('.', '/') + ".class");
                Files.createDirectories(p.getParent());
                Files.write(p, bytes);
            } catch (IOException ignored) {}
        }
        return defineClass(name, bytes, 0, bytes.length);
    }
}
