package com.mimic.ui;

import com.mimic.rec.Recorder;
import com.mimic.task.Task;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.resources.Identifier;

/** Top-left recording indicator, plus short-lived flash messages ("Saved", "Marker #3"). */
public final class RecHud {

    private static String flash;
    private static long flashUntil;

    private RecHud() {}

    public static void flash(String msg) {
        flash = msg;
        flashUntil = System.currentTimeMillis() + 3000;
    }

    public static void register() {
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("mimic", "rec_hud"), (g, tracker) -> {
            Minecraft mc = Minecraft.getInstance();
            Font font = mc.font;
            int x = 4, y = 4;
            if (Recorder.active()) {
                Task t = Recorder.task();
                long s = Recorder.elapsedMs() / 1000;
                boolean blink = (System.currentTimeMillis() / 500) % 2 == 0;
                String line = String.format("REC %02d:%02d  %s", s / 60, s % 60, t == null ? "" : t.title);
                int w = font.width(line) + 14;
                g.fill(x - 2, y - 2, x + w, y + 20, 0x90000000);
                if (blink) g.fill(x, y + 1, x + 6, y + 7, 0xFFFF3030);
                g.text(font, line, x + 10, y, 0xFFFFFFFF);
                g.text(font, "F8 done  F7 menu  F9 marker", x + 10, y + 10, 0xFFAAAAAA);
                y += 24;
            }
            java.util.List<String> nav = com.mimic.nav.Navigator.hudLines();
            if (!nav.isEmpty()) {
                int w = 0;
                for (String s : nav) w = Math.max(w, font.width(s));
                g.fill(x - 2, y - 2, x + w + 4, y + nav.size() * 10, 0x90000000);
                for (int i = 0; i < nav.size(); i++) {
                    String s = nav.get(i);
                    int color = i == 0 ? 0xFF7FD4FF : s.startsWith("risk HIGH") ? 0xFFFF5555 : s.startsWith("risk medium") ? 0xFFFFC040 : 0xFFAAAAAA;
                    g.text(font, s, x + 1, y + i * 10, color);
                }
                y += nav.size() * 10 + 4;
            }
            if (flash != null && System.currentTimeMillis() < flashUntil) {
                int w = font.width(flash) + 6;
                g.fill(x - 2, y - 2, x + w, y + 10, 0x90000000);
                g.text(font, flash, x + 1, y, 0xFF55FF55);
            }
        });
    }
}
