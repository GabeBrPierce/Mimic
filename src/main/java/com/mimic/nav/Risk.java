package com.mimic.nav;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.util.ArrayList;
import java.util.List;

/**
 * Risk assessment.
 *
 * <b>Static (per node)</b>, used as extra path cost and shown on the HUD:
 * <ul>
 *   <li>lava or fire within 2 blocks (adjacent counts most: one misstep and you're in it)</li>
 *   <li>cactus or berry bushes touching the body</li>
 *   <li>cliff edges: an open side whose drop would hurt; void or lava below counts as the worst</li>
 *   <li>being fully underwater (air)</li>
 *   <li>darkness (light ≤ 7, where hostile mobs spawn)</li>
 * </ul>
 * <b>Situational (the player right now)</b>: health, fire, lava, air, falling, hunger, nearby mobs.
 */
public final class Risk {

    /** Static risk of one node plus the main reason, for display. */
    public record NodeRisk(double value, String why) {
        static final NodeRisk ZERO = new NodeRisk(0, null);
    }

    private final Terrain t;
    private final Long2ObjectOpenHashMap<NodeRisk> cache = new Long2ObjectOpenHashMap<>();
    private final boolean dark;

    public Risk(Terrain t) {
        this.t = t;
        this.dark = t.level.isDarkOutside();
    }

    public NodeRisk at(int x, int y, int z) {
        long k = Terrain.key(x, y, z);
        NodeRisk r = cache.get(k);
        if (r == null) {
            r = compute(x, y, z);
            cache.put(k, r);
        }
        return r;
    }

    private NodeRisk compute(int x, int y, int z) {
        double f = t.floor(x, y, z);
        if (Double.isNaN(f)) return NodeRisk.ZERO;
        double total = 0, worst = 0;
        String why = null;

        // lava / fire nearby
        double heat = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                int ring = Math.max(Math.abs(dx), Math.abs(dz));
                if (ring == 0) continue;
                for (int dy = -1; dy <= 2; dy++) {
                    byte k = t.kind(x + dx, y + dy, z + dz);
                    if (k == Terrain.LAVA) heat = Math.max(heat, ring == 1 ? (dy == -1 ? 5 : 4) : 1.2);
                    else if (k == Terrain.HAZARD && ring == 1 && dy >= 0 && dy <= 1) {
                        // cactus / berries / fire touching the body
                        heat = Math.max(heat, 1.5);
                    }
                }
            }
        }
        // lava directly under a thin floor
        if (t.kind(x, y - 2, z) == Terrain.LAVA) heat = Math.max(heat, 1.0);
        if (heat > 0) {
            total += heat;
            if (heat > worst) {
                worst = heat;
                why = heat >= 1.5 ? "lava/fire adjacent" : "lava nearby";
            }
        }

        // cliff edges (only for ground nodes)
        byte nk = t.nodeKind(x, y, z);
        if (nk == Terrain.N_GROUND || nk == Terrain.N_DOOR) {
            double edge = 0;
            int open = 0;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                int nx = x + d[0], nz = z + d[1];
                if (!t.bodyClear(nx, nz, f, f + 1.0, false)) continue; // walled off on that side
                if (t.isNode(nx, y, nz) || t.isNode(nx, y - 1, nz)) continue; // flat or a single step down
                double e = edgeDanger(nx, y - 1, nz, f);
                if (e > 0) open++;
                edge = Math.max(edge, e);
            }
            if (edge > 0) {
                edge += 0.4 * (open - 1); // narrow ridge / pillar
                total += edge;
                if (edge > worst) {
                    worst = edge;
                    why = edge >= 3 ? "deadly drop beside" : "drop beside";
                }
            }
        }

        if (nk == Terrain.N_SWIM && t.kind(x, y + 1, z) == Terrain.WATER) { // head under water
            total += 0.6;
            if (0.6 > worst) {
                worst = 0.6;
                why = "underwater";
            }
        }

        if (nk != Terrain.N_SWIM) {
            int light = t.level.getMaxLocalRawBrightness(BlockPos.containing(x, f + 0.5, z));
            if (light <= 7 && (dark || light <= 3)) {
                total += 0.25;
                if (why == null) why = "dark";
            }
        }
        return new NodeRisk(total, why);
    }

    /** How bad a fall down column (x,z) from floor height f would be: 0 harmless .. 4 deadly. */
    private double edgeDanger(int x, int y, int z, double f) {
        int land = t.landing(x, y, z, 48);
        if (land == Integer.MIN_VALUE) return 4; // void, lava, or a very long way
        double fall = f - t.floor(x, land, z);
        double dmg = Math.max(0, fall - 3) * t.landingMultiplier(x, land, z);
        if (dmg <= 0) return 0;
        return Math.min(4, 0.6 + dmg / 4);
    }

    /** Fall damage in half-hearts for a fall of {@code dist} blocks. */
    public static double fallDamage(double dist, double safeFall, double multiplier) {
        return Math.ceil(Math.max(0, dist - safeFall) * multiplier);
    }

    public static double safeFall(LocalPlayer p) {
        try {
            return p.getAttributeValue(Attributes.SAFE_FALL_DISTANCE);
        } catch (RuntimeException e) {
            return 3;
        }
    }

    // ------------------------------------------------------------------ situational assessment

    public record Report(double level, List<String> reasons) {
        public String label() {
            return level >= 3 ? "HIGH" : level >= 1.2 ? "medium" : "low";
        }
    }

    /** What's dangerous about the player's situation right now. */
    public static Report assess(LocalPlayer p, Threats threats, Terrain terrain) {
        List<String> why = new ArrayList<>();
        double lvl = 0;
        float hp = p.getHealth();
        if (hp <= 6) {
            lvl += 3;
            why.add("health " + (int) hp);
        } else if (hp <= 12) {
            lvl += 1;
            why.add("health " + (int) hp);
        }
        if (p.isInLava()) {
            lvl += 5;
            why.add("in lava");
        } else if (p.isOnFire()) {
            lvl += 2;
            why.add("on fire");
        }
        if (p.isUnderWater()) {
            int air = p.getAirSupply();
            if (air < 100) {
                lvl += 3;
                why.add("air low");
            } else {
                lvl += 0.5;
                why.add("underwater");
            }
        }
        if (p.fallDistance > safeFall(p) + 1 && !p.onGround()) {
            lvl += 2;
            why.add("falling " + (int) p.fallDistance);
        }
        if (p.getFoodData().getFoodLevel() <= 6) {
            lvl += 0.5;
            why.add("hungry (no sprint)");
        }
        for (Threats.Threat th : threats.list) {
            double d = th.pos.distanceTo(p.position());
            if (d > th.radius * 1.5) continue;
            double w = th.weight * (1 - Math.min(1, d / (th.radius * 1.5)));
            lvl += w * 0.5;
            why.add(th.type + (th.ignited ? " (hissing!)" : "") + " " + Math.round(d) + "m");
        }
        if (terrain != null) {
            BlockPos c = Navigator.nodeAt(terrain, p);
            if (c != null) {
                NodeRisk nr = new Risk(terrain).at(c.getX(), c.getY(), c.getZ());
                if (nr.value() >= 1) {
                    lvl += nr.value() * 0.5;
                    why.add(nr.why());
                }
            }
        }
        return new Report(lvl, why);
    }
}
