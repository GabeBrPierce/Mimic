package com.mimic.nav;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

/** Where the planner is trying to get. */
public interface Goal {

    /** True if standing at this node (feet floor f) satisfies the goal. */
    boolean reached(int x, int y, int z, double f);

    /** Admissible-ish distance estimate. */
    double h(int x, int y, int z);

    String describe();

    /** Point to look at on arrival, or null. */
    default Vec3 lookTarget() {
        return null;
    }

    /** Stand on this block (same column, within a block of height). */
    static Goal block(BlockPos p) {
        return new Goal() {
            public boolean reached(int x, int y, int z, double f) {
                return x == p.getX() && z == p.getZ() && Math.abs(y - p.getY()) <= 1;
            }

            public double h(int x, int y, int z) {
                return octile(x - p.getX(), z - p.getZ()) + Math.abs(y - p.getY()) * 0.5;
            }

            public String describe() {
                return p.toShortString();
            }
        };
    }

    /** Within {@code r} blocks (horizontal) of a point. */
    static Goal near(BlockPos p, double r) {
        return new Goal() {
            public boolean reached(int x, int y, int z, double f) {
                double dx = x - p.getX(), dz = z - p.getZ();
                return dx * dx + dz * dz <= r * r && Math.abs(y - p.getY()) <= 2;
            }

            public double h(int x, int y, int z) {
                return Math.max(0, octile(x - p.getX(), z - p.getZ()) - r) + Math.abs(y - p.getY()) * 0.5;
            }

            public String describe() {
                return "within " + (int) r + " of " + p.toShortString();
            }
        };
    }

    /** Close enough to reach a block (eyes within {@code reach} of its centre), then look at it. */
    static Goal reachBlock(BlockPos b, double reach, String name) {
        Vec3 c = Vec3.atCenterOf(b);
        return new Goal() {
            public boolean reached(int x, int y, int z, double f) {
                if (x == b.getX() && z == b.getZ() && (y == b.getY() || y == b.getY() + 1 && f < b.getY() + 1)) return false;
                double dx = x + 0.5 - c.x, dy = f + 1.62 - c.y, dz = z + 0.5 - c.z;
                return dx * dx + dy * dy + dz * dz <= reach * reach;
            }

            public double h(int x, int y, int z) {
                return Math.max(0, octile(x - b.getX(), z - b.getZ()) - reach + 1) + Math.max(0, Math.abs(y - b.getY()) - 2) * 0.5;
            }

            public String describe() {
                return name + " at " + b.toShortString();
            }

            public Vec3 lookTarget() {
                return c;
            }
        };
    }

    /** Get at least {@code dist} blocks away from a point (fleeing). */
    static Goal awayFrom(Vec3 from, double dist) {
        return new Goal() {
            public boolean reached(int x, int y, int z, double f) {
                double dx = x + 0.5 - from.x, dz = z + 0.5 - from.z;
                return dx * dx + dz * dz >= dist * dist;
            }

            public double h(int x, int y, int z) {
                double dx = x + 0.5 - from.x, dz = z + 0.5 - from.z;
                return Math.max(0, dist - Math.sqrt(dx * dx + dz * dz));
            }

            public String describe() {
                return "away from danger";
            }
        };
    }

    static double octile(double dx, double dz) {
        dx = Math.abs(dx);
        dz = Math.abs(dz);
        return Math.max(dx, dz) + 0.414 * Math.min(dx, dz);
    }
}
