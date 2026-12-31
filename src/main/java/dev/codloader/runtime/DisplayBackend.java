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

/**
 * Where completed frames go. The backend shows {@code Device.currentFrame()}
 * (the application's 640x480 frame, or the system UI's frame at its own
 * size) and must hold that image's monitor while reading it.
 * Selected with -Dcodloader.display=swing|fbdev|none.
 */
interface DisplayBackend {
    /** Bring the display up. Called once, before the first frame. */
    void open(String title);

    /** There is new content to show. Called from the painting thread; must not block. */
    void frameReady();

    /**
     * Stop (true) or resume (false) drawing to the display, while another
     * program owns it. Resuming redraws the current frame.
     */
    default void setSuspended(boolean suspended) {}

    /**
     * Socket on which the display accepts a web page's GPU buffers to show
     * underneath codloader's frame; null if this display cannot do that.
     */
    default String pageSocket() { return null; }

    /**
     * Let the web page show through the system UI frame wherever that frame
     * is transparent (true), or show codloader's frames opaque as usual.
     */
    default void setPageVisible(boolean visible) {}

    /**
     * True when codloader is one window among others on a compositor: other
     * programs show their own windows and take the input focus themselves.
     */
    default boolean hostsWindows() { return false; }

    /**
     * Where other programs have windows: keep the top {@code height} rows of the
     * system surface on screen above them, and their windows below (0 ends it).
     */
    default void setTopBar(int height) {}

    /** Bring the window with this application id to the front ("codloader" is our own). */
    default void focusWindow(String appId) {}

    /** Put text on the system clipboard (where the display has one). */
    default void clipboardSet(String text) {}

    /** Text on the system clipboard, or null. */
    default String clipboardGet() { return null; }

    /** Testing aid: write the web page buffer being shown to a file (see the display's notes). */
    default void dumpPage() {}

    /** The display's own pixel size, used for the system UI; null if it has none. */
    default java.awt.Dimension nativeSize() { return null; }
}
