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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Extract the embedded resources (images, fonts, sounds, string bundles) of
 * one or more COD files by running their generated *RIMResources classes.
 *
 * Usage: ResourceDumpTool &lt;lib-dir&gt; &lt;out-dir&gt; &lt;file.cod&gt; [more.cod...]
 */
public final class ResourceDumpTool {
    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: ResourceDumpTool <lib-dir> <out-dir> <file.cod> [more.cod...]");
            System.exit(2);
        }
        dev.codloader.translate.World world = new dev.codloader.translate.World(Path.of(args[0]));
        for (int i = 2; i < args.length; i++) world.loadApp(Path.of(args[i]));
        CodClassLoader loader = new CodClassLoader(world, ResourceDumpTool.class.getClassLoader());
        Rt.appLoader = loader;
        for (String fqn : world.appClassNames()) {
            if (!fqn.endsWith("RIMResources")) continue;
            try {
                Object o = Class.forName(fqn, true, loader).getDeclaredConstructor().newInstance();
                if (o instanceof net.rim.device.resources.Resource r) {
                    String module = fqn.substring(fqn.lastIndexOf('.') + 1, fqn.length() - "RIMResources".length());
                    dumpAppIcons(r.appIconData(), Path.of(args[1]), module);
                }
            } catch (Throwable t) {
                System.err.println("resource class init failed: " + fqn + ": " + t);
            }
        }
        Path out = Path.of(args[1]);
        int n = 0;
        Files.createDirectories(out);
        for (Map.Entry<String, byte[]> e : ResourceRegistry.get().all().entrySet()) {
            Path p;
            try {
                p = out.resolve(e.getKey().replace(':', '_')).normalize();
            } catch (java.nio.file.InvalidPathException bad) {
                continue;   // a name this file system's encoding cannot hold
            }
            if (!p.startsWith(out)) continue;
            Files.createDirectories(p.getParent());
            Files.write(p, e.getValue());
            n++;
        }
        System.out.println("wrote " + n + " resources to " + out);
    }

    /** Application (home screen) icons are PNGs packed back to back in one blob: appicon-<module>-<n>.png. */
    private static void dumpAppIcons(byte[] blob, Path out, String module) throws java.io.IOException {
        if (blob == null) return;
        byte[] sig = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        java.util.List<Integer> starts = new java.util.ArrayList<>();
        outer:
        for (int i = 0; i + sig.length <= blob.length; i++) {
            for (int k = 0; k < sig.length; k++) if (blob[i + k] != sig[k]) continue outer;
            starts.add(i);
        }
        Files.createDirectories(out);
        for (int n = 0; n < starts.size(); n++) {
            int from = starts.get(n), to = n + 1 < starts.size() ? starts.get(n + 1) : blob.length;
            Files.write(out.resolve("appicon-" + module + "-" + n + ".png"), java.util.Arrays.copyOfRange(blob, from, to));
        }
    }
}
