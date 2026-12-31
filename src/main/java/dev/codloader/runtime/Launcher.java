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

import dev.codloader.translate.World;

import java.lang.reflect.Method;
import java.nio.file.Path;

/**
 * codloader — runs a BlackBerry OS 7 .cod application on the JVM.
 *
 * Usage: Launcher <simulator-java-dir> <app.cod> [more.cod ...]
 */
public final class Launcher {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: Launcher <lib-dir> <app.cod> [more.cod...] [--overlay=<dir>] [--verify-only]");
            System.exit(2);
        }
        Path libDir = Path.of(args[0]);
        boolean verifyOnly = false;
        Path overlay = null;
        java.util.List<Path> cods = new java.util.ArrayList<>();
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals("--verify-only")) { verifyOnly = true; continue; }
            if (args[i].startsWith("--overlay=")) { overlay = Path.of(args[i].substring(10)); continue; }
            cods.add(Path.of(args[i]));
        }
        if (verifyOnly) {
            verify(libDir, cods);
            return;
        }
        launch(libDir, cods, overlay);
    }

    /**
     * Load the app modules and start the app's main on a fresh thread.
     * Shared by the command-line path and the libretro bridge.
     */
    public static void launch(Path libDir, java.util.List<Path> cods, Path overlay) throws Exception {
        SystemAssets.init(libDir);
        World world = new World(libDir);
        for (Path cod : cods) world.loadApp(cod);
        if (overlay != null) ResourceRegistry.get().setOverlayDir(overlay);

        CodClassLoader loader = new CodClassLoader(world, Launcher.class.getClassLoader());
        if (System.getProperty("codloader.dump") != null) {
            loader.setDumpDir(Path.of(System.getProperty("codloader.dump")));
        }

        Rt.appLoader = loader;
        // Eagerly construct resource classes so PNGs/CRBs register before app code runs
        // (the Resource constructor publishes the populated hashtables).
        for (String fqn : world.appClassNames()) {
            if (fqn.endsWith("RIMResources")) {
                try {
                    Class<?> c = Class.forName(fqn, true, loader);
                    c.getDeclaredConstructor().newInstance();
                } catch (Throwable t) {
                    System.err.println("[codloader] resource class init failed: " + fqn + ": " + t);
                }
            }
        }

        String mainOverride = System.getProperty("codloader.main");
        String mainClass = mainOverride != null ? mainOverride : world.entryClassFqn();
        if (mainClass == null) throw new IllegalStateException("no entry point found");
        System.out.println("[codloader] entry point: " + mainClass + ".main");
        Class<?> main = Class.forName(mainClass, true, loader);
        Method mm = main.getMethod("main", String[].class);
        Thread t = new Thread(() -> {
            try {
                mm.invoke(null, (Object) new String[0]);
            } catch (Throwable e) {
                Throwable cause = e instanceof java.lang.reflect.InvocationTargetException ite ? ite.getCause() : e;
                if (cause instanceof Device.AppExit) return;   // normal exit back to the home screen
                System.err.println("[codloader] app main failed:");
                e.printStackTrace();
                Device.requestExit(1);
            }
        }, "BlackBerry-main");
        t.start();
    }

    private static void verify(Path libDir, java.util.List<Path> cods) throws Exception {
        World world = new World(libDir);
        for (Path cod : cods) world.loadApp(cod);
        CodClassLoader loader = new CodClassLoader(world, Launcher.class.getClassLoader());
        int ok = 0, fail = 0;
        for (String fqn : world.appClassNames()) {
            try {
                Class.forName(fqn, false, loader);
                ok++;
            } catch (Throwable t) {
                fail++;
                System.err.println("FAIL " + fqn + ": " + t);
                Throwable c = t.getCause();
                if (c != null) System.err.println("   cause: " + c);
            }
        }
        System.out.println("verified ok=" + ok + " fail=" + fail);
    }
}
