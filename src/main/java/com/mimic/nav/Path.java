package com.mimic.nav;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** A planned route: steps with the move used to enter each one, plus a risk summary. */
public final class Path {

    public enum Move {
        START, WALK, ASCEND, DROP, PARKOUR, SWIM, SWIM_UP, SWIM_DOWN, CLIMB_UP, CLIMB_DOWN, DOOR
    }

    /**
     * One node of the route. {@code floor} is the exact feet height. {@code fall} is the drop height
     * for DROP, {@code gap} the blocks jumped for PARKOUR. {@code dir} is the wall direction for
     * climbing (which way to face) or the travel direction for PARKOUR and DOOR.
     */
    public record Step(BlockPos cell, double floor, Move move, double risk, String why, double fall, int gap, Direction dir) {
        public Vec3 center() {
            return new Vec3(cell.getX() + 0.5, floor, cell.getZ() + 0.5);
        }
    }

    public final List<Step> steps;
    public final boolean complete;
    public final double cost;
    public final int expanded;
    public final long planMs;

    Path(List<Step> steps, boolean complete, double cost, int expanded, long planMs) {
        this.steps = steps;
        this.complete = complete;
        this.cost = cost;
        this.expanded = expanded;
        this.planMs = planMs;
    }

    public double maxRisk() {
        double m = 0;
        for (Step s : steps) m = Math.max(m, s.risk());
        return m;
    }

    public Step riskiest() {
        Step best = null;
        for (Step s : steps) if (s.why() != null && (best == null || s.risk() > best.risk())) best = s;
        return best;
    }

    public double length() {
        double l = 0;
        for (int i = 1; i < steps.size(); i++) l += steps.get(i).center().distanceTo(steps.get(i - 1).center());
        return l;
    }

    public long count(Move m) {
        return steps.stream().filter(s -> s.move() == m).count();
    }
}
