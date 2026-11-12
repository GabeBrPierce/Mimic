package com.mimic.motion;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;

/**
 * The real player always wins: pressing a movement key or clearly moving the mouse while the
 * controller is driving stops it immediately. The controller's own input never goes through these
 * hooks -- it sets KeyMappings and calls Entity.turn directly -- so only real devices land here.
 */
public final class Takeover {

    private static double recentCounts;
    private static long windowStartMs;

    private Takeover() {}

    private static boolean driving() {
        return com.mimic.nav.Navigator.active() || HumanLook.busy();
    }

    public static void onRealKey(int action, KeyEvent e) {
        if (action != 1 || !driving() || Minecraft.getInstance().gui.screen() != null) return;
        var o = Minecraft.getInstance().options;
        for (KeyMapping k : new KeyMapping[]{o.keyUp, o.keyDown, o.keyLeft, o.keyRight, o.keyJump, o.keyShift, o.keySprint}) {
            if (k.matches(e)) {
                interrupt();
                return;
            }
        }
    }

    public static void onRealMouseMove(double dx, double dy) {
        Minecraft mc = Minecraft.getInstance();
        if (!driving() || !mc.mouseHandler.isMouseGrabbed() || mc.gui.screen() != null) return;
        long now = System.currentTimeMillis();
        if (now - windowStartMs > 300) {
            windowStartMs = now;
            recentCounts = 0;
        }
        recentCounts += Math.abs(dx) + Math.abs(dy);
        if (recentCounts > 25) interrupt(); // ignore a bumped desk; react to deliberate movement
    }

    public static void onRealMouseButton(int action) {
        if (action == 1 && driving() && Minecraft.getInstance().gui.screen() == null) interrupt();
    }

    private static void interrupt() {
        boolean walking = com.mimic.nav.Navigator.active();
        com.mimic.nav.Navigator.stop(walking ? "Stopped - you took over" : null);
        HumanLook.cancel();
    }
}
