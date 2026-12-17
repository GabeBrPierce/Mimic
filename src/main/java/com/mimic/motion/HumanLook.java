package com.mimic.motion;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Human-like camera control by motion matching.
 *
 * To rotate by (dyaw, dpitch), pick one of the player's own recorded mouse movements of similar
 * size (from the same context, walking or standing), rotate and scale it in yaw/pitch space so its
 * endpoint lands on the requested rotation, and play its events back at their recorded timing. The
 * result keeps the player's real velocity profile, overshoot, tremor and micro-corrections. A
 * slight gain/direction error is added on purpose. When a move ends off target, a corrective move
 * follows after a human-like pause, the same way people actually aim.
 *
 * Output is applied every render frame through Entity.turn and quantized to whole mouse counts at
 * the current sensitivity, so the camera moves in the same discrete steps a real mouse produces.
 * Falls back to a fitted minimum-jerk model when no template is close enough in size.
 */
public final class HumanLook {

    /** One planned movement: absolute times (ms since plan start) and per-event deltas in degrees. */
    private static final class Plan {
        final double[] t, dy, dp;
        int idx;
        final long startNs = System.nanoTime();

        Plan(List<double[]> ev) {
            t = new double[ev.size()];
            dy = new double[ev.size()];
            dp = new double[ev.size()];
            for (int i = 0; i < ev.size(); i++) {
                t[i] = ev.get(i)[0];
                dy[i] = ev.get(i)[1];
                dp[i] = ev.get(i)[2];
            }
        }

        boolean done() {
            return idx >= t.length;
        }
    }

    private static Plan plan;
    private static long pauseUntilNs;
    private static double accY, accP; // sub-count remainder carried between frames

    // goal-directed mode (lookAt): keep correcting until within tolerance
    private static Supplier<float[]> goal;
    private static double toleranceDeg;
    private static boolean goalWalking;
    private static Runnable onDone;
    private static int corrections;

    private HumanLook() {}

    public static boolean busy() {
        return plan != null || goal != null || System.nanoTime() < pauseUntilNs;
    }

    public static boolean planning() {
        return plan != null;
    }

    public static void cancel() {
        plan = null;
        goal = null;
        onDone = null;
        pauseUntilNs = 0;
    }

    // ------------------------------------------------------------------ public API

    /** Look at a world point until the crosshair is within {@code tolDeg}, correcting as needed. */
    public static void lookAt(Vec3 point, double tolDeg, Runnable done) {
        lookAt(() -> anglesTo(point), tolDeg, false, done);
    }

    public static void lookAt(Supplier<float[]> target, double tolDeg, boolean walking, Runnable done) {
        goal = target;
        toleranceDeg = Math.max(0.3, tolDeg);
        goalWalking = walking;
        onDone = done;
        corrections = 0;
        plan = null;
        pauseUntilNs = 0;
    }

    /** One open-loop movement toward an absolute yaw/pitch (no follow-up corrections). Used by the Navigator. */
    public static void steer(double targetYaw, double targetPitch, boolean walking) {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null) return;
        double dyaw = Mth.wrapDegrees(targetYaw - p.getYRot());
        double dpitch = Math.clamp(targetPitch, -90, 90) - p.getXRot();
        plan = makePlan(dyaw, dpitch, walking, true);
    }

    /** Yaw/pitch (degrees, MC convention) from the eyes to a point. */
    public static float[] anglesTo(Vec3 point) {
        LocalPlayer p = Minecraft.getInstance().player;
        Vec3 eye = p.getEyePosition();
        double dx = point.x - eye.x, dy = point.y - eye.y, dz = point.z - eye.z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        return new float[]{yaw, pitch};
    }

    // ------------------------------------------------------------------ per-frame driver (MouseHandler mixin)

    public static void onFrame() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.gui.screen() != null) return;
        long now = System.nanoTime();

        if (plan == null && goal != null && now >= pauseUntilNs) {
            float[] g = goal.get();
            double ey = Mth.wrapDegrees(g[0] - p.getYRot());
            double ep = g[1] - p.getXRot();
            if (Math.hypot(ey, ep) <= toleranceDeg || corrections > 6) {
                Runnable cb = onDone;
                goal = null;
                onDone = null;
                if (cb != null) cb.run();
            } else {
                // Submovements after the first are corrections: human corrections are small and
                // undershoot less, so don't add the deliberate primary-move gain error to them.
                plan = makePlan(ey, ep, goalWalking, corrections == 0);
                corrections++;
            }
        }

        if (plan == null) return;
        double elapsed = (now - plan.startNs) / 1e6;
        while (!plan.done() && plan.t[plan.idx] <= elapsed) {
            accY += plan.dy[plan.idx];
            accP += plan.dp[plan.idx];
            plan.idx++;
        }
        // Quantize to whole mouse counts at the player's sensitivity; carry the remainder.
        double k = degPerCount(mc);
        long cy = (long) (accY / k), cp = (long) (accP / k);
        if (cy != 0 || cp != 0) {
            accY -= cy * k;
            accP -= cp * k;
            p.turn(cy * k / 0.15, cp * k / 0.15);
        }
        if (plan.done()) {
            plan = null;
            accY = accP = 0;
            pauseUntilNs = now + (long) (HumanModel.clamp(HumanModel.gauss(
                    HumanModel.get().corrDelayMean, HumanModel.get().corrDelayStd), 25, 400) * 1e6);
        }
    }

    private static double degPerCount(Minecraft mc) {
        double f = mc.options.sensitivity().get() * 0.6 + 0.2;
        return f * f * f * 8.0 * 0.15;
    }

    // ------------------------------------------------------------------ planning

    private static Plan makePlan(double dyaw, double dpitch, boolean walking, boolean primary) {
        HumanModel m = HumanModel.get();
        double A = Math.hypot(dyaw, dpitch);
        // Deliberate human imprecision: primary moves land a little short/long and a little off-axis.
        double gain = primary ? HumanModel.clamp(HumanModel.gauss(0.97, 0.05), 0.85, 1.06) : HumanModel.clamp(HumanModel.gauss(1.0, 0.04), 0.9, 1.08);
        double rot = Math.toRadians(HumanModel.gauss(0, primary ? 2.0 : 1.0));
        double cr = Math.cos(rot) * gain, sr = Math.sin(rot) * gain;
        double ty = dyaw * cr - dpitch * sr, tp = dyaw * sr + dpitch * cr;

        HumanModel.Template tpl = pickTemplate(m, A, walking);
        List<double[]> ev = new ArrayList<>();
        if (tpl != null) {
            double sy = 0, sp = 0;
            for (double[] e : tpl.ev) { sy += e[1]; sp += e[2]; }
            double den = sy * sy + sp * sp;
            if (den > 1e-9) {
                // complex division (ty + i tp) / (sy + i sp): rotation + uniform scale onto the target
                double zr = (ty * sy + tp * sp) / den, zi = (tp * sy - ty * sp) / den;
                double timeScale = HumanModel.clamp(m.durationMs(A) / m.durationMs(tpl.a), 0.7, 1.4);
                for (double[] e : tpl.ev) {
                    ev.add(new double[]{e[0] * timeScale, e[1] * zr - e[2] * zi, e[1] * zi + e[2] * zr});
                }
                return new Plan(ev);
            }
        }
        return new Plan(minimumJerk(m, ty, tp));
    }

    /** Random pick among the few templates closest in log-amplitude, same context if possible, within 1.6x. */
    private static HumanModel.Template pickTemplate(HumanModel m, double A, boolean walking) {
        if (A < 0.05) return null;
        List<HumanModel.Template> pool = walking ? m.walkTemplates : m.standTemplates;
        if (pool.size() < 8) pool = m.templates;
        List<HumanModel.Template> near = new ArrayList<>();
        double la = Math.log(A);
        for (HumanModel.Template t : pool) {
            if (Math.abs(Math.log(t.a) - la) <= Math.log(1.6)) near.add(t);
        }
        if (near.isEmpty()) return null;
        near.sort((x, y) -> Double.compare(Math.abs(Math.log(x.a) - la), Math.abs(Math.log(y.a) - la)));
        int k = Math.min(near.size(), 6);
        return near.get(HumanModel.RNG.nextInt(k));
    }

    /**
     * Fallback when no recording is a close enough size: minimum-jerk position profile, time-warped
     * so the velocity peak falls at the fitted fraction, with a fitted sideways bow, in 4 ms events.
     */
    private static List<double[]> minimumJerk(HumanModel m, double ty, double tp) {
        double A = Math.hypot(ty, tp);
        double D = Math.max(40, HumanModel.gauss(m.durationMs(A), m.durationMs(A) * 0.15));
        double tPeak = HumanModel.clamp(HumanModel.gauss(m.tPeakMean, m.tPeakStd), 0.25, 0.65);
        double warp = Math.log(0.5) / Math.log(tPeak);
        double bow = HumanModel.gauss(m.curvMean, m.curvStd) * A * (HumanModel.RNG.nextBoolean() ? 1 : -1);
        double nx = A > 0 ? -tp / A : 0, ny = A > 0 ? ty / A : 0; // unit perpendicular
        List<double[]> ev = new ArrayList<>();
        double prevY = 0, prevP = 0;
        for (double t = 4; t <= D + 1e-6; t += 4) {
            double tau = Math.pow(Math.min(1, t / D), warp);
            double s = 10 * Math.pow(tau, 3) - 15 * Math.pow(tau, 4) + 6 * Math.pow(tau, 5);
            double off = bow * Math.sin(Math.PI * tau);
            double y = ty * s + nx * off, p = tp * s + ny * off;
            ev.add(new double[]{t, y - prevY, p - prevP});
            prevY = y;
            prevP = p;
        }
        if (ev.isEmpty()) ev.add(new double[]{1, ty, tp});
        return ev;
    }
}
