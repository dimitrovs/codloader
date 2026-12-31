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

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;

/** Desktop display: a Swing window that blits the front buffer and feeds AWT keys to InputMapper. */
final class SwingDisplay implements DisplayBackend {
    private JFrame frame;
    private volatile JPanel panel;

    @Override public void open(String title) {
        try {
            SwingUtilities.invokeAndWait(() -> {
                frame = new JFrame(title);
                frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
                frame.addWindowListener(new WindowAdapter() {
                    @Override public void windowClosing(WindowEvent e) { Device.requestExit(0); }
                });
                JPanel p = new JPanel() {
                    @Override protected void paintComponent(Graphics g) {
                        BufferedImage shown = Device.get().currentFrame();
                        synchronized (shown) {
                            g.drawImage(shown, 0, 0, getWidth(), getHeight(), null);
                        }
                    }
                };
                p.setPreferredSize(new Dimension(Device.WIDTH, Device.HEIGHT));
                p.setFocusable(true);
                p.addKeyListener(new KeyAdapter() {
                    @Override public void keyPressed(KeyEvent e) { InputMapper.keyPressed(e); }
                    @Override public void keyReleased(KeyEvent e) { InputMapper.keyReleased(e); }
                    @Override public void keyTyped(KeyEvent e) { InputMapper.keyTyped(e); }
                });
                frame.getContentPane().add(p);
                frame.pack();
                frame.setLocationByPlatform(true);
                frame.setVisible(true);
                p.requestFocusInWindow();
                panel = p;
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override public void frameReady() {
        JPanel p = panel;
        if (p != null) p.repaint();
    }
}
