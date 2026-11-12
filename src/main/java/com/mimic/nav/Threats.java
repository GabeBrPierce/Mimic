package com.mimic.nav;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Snapshot of hostile mobs near the player. Each one projects a danger field (radius and weight by
 * type) that the planner adds to path cost, so routes bend around mobs; the navigator rescans while
 * walking and reroutes or flees when one gets close.
 */
public final class Threats {

    public static final class Threat {
        public final int id;
        public final String type;
        public final Vec3 pos;
        public final double radius, weight;
        public final boolean creeper, ranged, ignited;
        public final Entity entity;

        Threat(Entity e, String type, double radius, double weight, boolean creeper, boolean ranged, boolean ignited) {
            this.id = e.getId();
            this.type = type;
            this.pos = e.position();
            this.radius = radius;
            this.weight = weight;
            this.creeper = creeper;
            this.ranged = ranged;
            this.ignited = ignited;
            this.entity = e;
        }
    }

    public static final Threats NONE = new Threats(List.of());

    public final List<Threat> list;

    private Threats(List<Threat> list) {
        this.list = list;
    }

    public static Threats scan(LocalPlayer p, double range, double radiusMul) {
        List<Threat> out = new ArrayList<>();
        AABB box = p.getBoundingBox().inflate(range);
        for (Entity e : p.level().getEntities(p, box, e -> e instanceof Enemy && e.isAlive())) {
            String type = EntityType.getKey(e.getType()).getPath();
            double r, w;
            boolean creeper = e instanceof Creeper, ranged = false, ignited = false;
            switch (type) {
                case "creeper" -> { r = 7; w = 6; }
                case "skeleton", "stray", "bogged", "pillager", "blaze", "witch", "ghast", "breeze" -> { r = 11; w = 3; ranged = true; }
                case "enderman" -> { r = 2.5; w = 1; } // neutral unless provoked
                case "zombified_piglin", "piglin" -> { r = 2.5; w = 1; }
                case "slime", "magma_cube" -> { r = 4; w = 2; }
                case "warden" -> { r = 20; w = 10; }
                default -> { r = 5.5; w = 4; }
            }
            if (creeper) {
                Creeper c = (Creeper) e;
                ignited = c.getSwellDir() > 0 || c.isIgnited();
                if (ignited) w *= 2;
            }
            out.add(new Threat(e, type, r * radiusMul, w, creeper, ranged, ignited));
        }
        out.sort(Comparator.comparingDouble(t -> t.pos.distanceToSqr(p.position())));
        return new Threats(out);
    }

    /** Danger at a node (feet floor height f). Vertical distance counts half, mobs rarely reach you across a floor. */
    public double field(double x, double f, double z) {
        double sum = 0;
        for (Threat t : list) {
            double dx = x - t.pos.x, dz = z - t.pos.z, dy = (f - t.pos.y) * 2;
            double d = Math.sqrt(dx * dx + dz * dz + dy * dy);
            if (d < t.radius) {
                double k = 1 - d / t.radius;
                sum += t.weight * k * k;
                if (d < 1.5) sum += 20; // never path through a mob
            }
        }
        return sum;
    }

    public Threat nearest() {
        return list.isEmpty() ? null : list.get(0);
    }

    public boolean isEmpty() {
        return list.isEmpty();
    }

    static double hp(Entity e) {
        return e instanceof LivingEntity le ? le.getHealth() : 0;
    }
}
