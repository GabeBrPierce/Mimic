package com.mimic.nav;

import com.mimic.nav.Path.Move;
import com.mimic.nav.Path.Step;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Risk-weighted A*.
 *
 * Moves: walk (8 directions, auto-step ≤ 0.6, no corner cutting), jump up ≤ 1.25 (cardinal),
 * drop (any height whose fall damage the profile accepts; water, hay, slime and beds soften it),
 * parkour across 1–3 block gaps (profile-limited, and never over lava or the void), swim
 * (surface, up, down), climb ladders and vines, and open wooden doors and fence gates.
 *
 * Cost = distance × terrain factor + move penalty + profile.riskWeight × static risk
 *        + profile.mobWeight × hostile-mob field.
 *
 * When the goal isn't reached within the budget it returns the route to the explored node closest
 * to the goal, so long trips are planned in legs (re-planned as each one is walked).
 */
public final class Planner {

    public static final int MAX_NODES = 40_000;
    public static final long TIME_BUDGET_NS = 70_000_000L;
    private static final double HEURISTIC_WEIGHT = 1.15; // "good enough" routes, found faster
    private static final double JUMP_APEX = 1.25;
    private static final int[][] DIRS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    private final Terrain t;
    private final Risk risk;
    private final Threats threats;
    private final RiskProfile prof;
    private final double hp, safeFall;
    private final LongSet avoid;

    public Planner(Terrain t, Risk risk, Threats threats, RiskProfile prof, double hp, double safeFall, LongSet avoid) {
        this.t = t;
        this.risk = risk;
        this.threats = threats;
        this.prof = prof;
        this.hp = hp;
        this.safeFall = safeFall;
        this.avoid = avoid;
    }

    private static final class N implements Comparable<N> {
        final int x, y, z;
        final double floor;
        double g, f;
        N parent;
        Move move;
        double fall;
        int gap;
        Direction dir;
        boolean closed;

        N(int x, int y, int z, double floor) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.floor = floor;
        }

        public int compareTo(N o) {
            return Double.compare(f, o.f);
        }
    }

    private final Long2ObjectOpenHashMap<N> nodes = new Long2ObjectOpenHashMap<>();
    private final PriorityQueue<N> open = new PriorityQueue<>();
    private Goal goal;

    public Path plan(BlockPos start, Goal goal) {
        long t0 = System.nanoTime();
        this.goal = goal;
        double sf = t.floor(start.getX(), start.getY(), start.getZ());
        if (Double.isNaN(sf)) sf = start.getY();
        N first = new N(start.getX(), start.getY(), start.getZ(), sf);
        first.move = Move.START;
        first.f = h(first);
        nodes.put(Terrain.key(first.x, first.y, first.z), first);
        open.add(first);
        N closest = first;
        double closestH = goal.h(first.x, first.y, first.z);
        int expanded = 0;
        while (!open.isEmpty() && expanded < MAX_NODES) {
            N n = open.poll();
            if (n.closed) continue;
            n.closed = true;
            expanded++;
            if ((expanded & 255) == 0 && System.nanoTime() - t0 > TIME_BUDGET_NS) break;
            if (goal.reached(n.x, n.y, n.z, n.floor)) return build(n, true, expanded, t0);
            double hn = goal.h(n.x, n.y, n.z);
            if (hn < closestH - 1e-6) {
                closestH = hn;
                closest = n;
            }
            expand(n);
        }
        return build(closest, false, expanded, t0);
    }

    private double h(N n) {
        return goal.h(n.x, n.y, n.z) * HEURISTIC_WEIGHT;
    }

    private void push(N from, int x, int y, int z, double floor, Move move, double stepCost, double fall, int gap, Direction dir) {
        long k = Terrain.key(x, y, z);
        if (avoid != null && avoid.contains(k)) return;
        double add = stepCost + nodePenalty(x, y, z, floor);
        double g = from.g + add;
        N n = nodes.get(k);
        if (n == null) {
            n = new N(x, y, z, floor);
            nodes.put(k, n);
        } else if (n.closed || g >= n.g - 1e-9) {
            return;
        }
        n.g = g;
        n.f = g + h(n);
        n.parent = from;
        n.move = move;
        n.fall = fall;
        n.gap = gap;
        n.dir = dir;
        open.add(n);
    }

    private double nodePenalty(int x, int y, int z, double floor) {
        double r = risk.at(x, y, z).value() * prof.riskWeight;
        if (!threats.isEmpty()) r += threats.field(x + 0.5, floor, z + 0.5) * prof.mobWeight;
        return r;
    }

    // ------------------------------------------------------------------ moves

    private void expand(N a) {
        byte ka = t.nodeKind(a.x, a.y, a.z);
        double fa = a.floor;
        boolean doorA = ka == Terrain.N_DOOR;

        for (int[] d : DIRS) {
            boolean diag = d[0] != 0 && d[1] != 0;
            int nx = a.x + d[0], nz = a.z + d[1];
            Direction dir = d[0] > 0 ? Direction.EAST : d[0] < 0 ? Direction.WEST : d[1] > 0 ? Direction.SOUTH : Direction.NORTH;
            if (doorA && (diag || !axisOk(a.x, a.y, a.z, d))) continue;

            // first node in the neighbouring column, from one above down to the fall limit
            int by = Integer.MIN_VALUE;
            for (int cy = a.y + 1; cy >= a.y - 48; cy--) {
                if (t.isNode(nx, cy, nz)) {
                    by = cy;
                    break;
                }
                byte k = t.kind(nx, cy, nz);
                if (!t.passable(k) && k != Terrain.DOOR && k != Terrain.GATE) break;
            }

            boolean walked = false;
            if (by != Integer.MIN_VALUE) {
                double fb = t.floor(nx, by, nz);
                byte kb = t.nodeKind(nx, by, nz);
                double dh = fb - fa;
                boolean doorB = kb == Terrain.N_DOOR;
                double base = diag ? 1.414 : 1.0;
                if (doorB && (diag || !axisOk(nx, by, nz, d))) {
                    // can't pass a door sideways
                } else if (dh <= 0.6 && dh >= -0.6) {
                    double hi = Math.max(fa, fb);
                    boolean ok = t.bodyClear(nx, nz, hi, hi + Terrain.PLAYER_H, doorB)
                            && (fb <= fa || t.bodyClear(a.x, a.z, fa, fb + Terrain.PLAYER_H, doorA))
                            && (!diag || corners(a, d, hi, hi + Terrain.PLAYER_H));
                    if (ok) {
                        Move m = Move.WALK;
                        double c = base * t.floorSlowdown(nx, by, nz);
                        if (ka == Terrain.N_SWIM || kb == Terrain.N_SWIM) {
                            m = Move.SWIM;
                            c = base * 2.2;
                        } else if (kb == Terrain.N_CLIMB) {
                            c = base * 1.2;
                        }
                        if (doorB && !t.doorOpen(nx, by, nz) && !t.doorOpen(nx, by + 1, nz)) {
                            if (!t.doorOpenable(nx, by, nz)) continue;
                            m = Move.DOOR;
                            c += 2.5;
                        }
                        push(a, nx, by, nz, fb, m, c, 0, 0, dir);
                        walked = dh >= -0.6;
                    }
                } else if (dh > 0.6 && dh <= JUMP_APEX && !diag && !doorB) {
                    if (t.bodyClear(a.x, a.z, fa, fb + Terrain.PLAYER_H, doorA) && t.bodyClear(nx, nz, fb, fb + Terrain.PLAYER_H, false)) {
                        push(a, nx, by, nz, fb, Move.ASCEND, 2.0 * t.floorSlowdown(nx, by, nz), 0, 0, dir);
                        walked = true;
                    }
                } else if (dh < -0.6 && !doorB) {
                    double fall = fa - fb;
                    double mult = t.landingMultiplier(nx, by, nz);
                    double dmg = Risk.fallDamage(fall, safeFall, mult);
                    boolean dmgOk = dmg <= 0 || (dmg <= prof.maxFallDamage && hp - dmg >= prof.minHpAfterFall);
                    if (dmgOk && t.bodyClear(nx, nz, fb, fa + Terrain.PLAYER_H, false)
                            && (!diag || corners(a, d, fa, fa + Terrain.PLAYER_H))) {
                        double c = base + 0.3 + 0.12 * fall + dmg * 1.5 * Math.max(0.5, prof.riskWeight);
                        push(a, nx, by, nz, fb, Move.DROP, c, fall, 0, dir);
                    }
                }
            }

            // parkour: only where you can't simply walk on
            if (!walked && !diag && prof.maxGap > 0 && ka == Terrain.N_GROUND) parkour(a, d, dir);
        }

        // vertical: ladders / vines
        if (ka == Terrain.N_CLIMB) {
            Direction wall = climbWall(a.x, a.y, a.z);
            if (t.nodeKind(a.x, a.y + 1, a.z) == Terrain.N_CLIMB) push(a, a.x, a.y + 1, a.z, a.y + 1, Move.CLIMB_UP, 1.6, 0, 0, wall);
            if (t.nodeKind(a.x, a.y - 1, a.z) == Terrain.N_CLIMB) push(a, a.x, a.y - 1, a.z, a.y - 1, Move.CLIMB_DOWN, 1.2, 0, 0, wall);
        }
        // vertical: water
        if (ka == Terrain.N_SWIM) {
            if (t.nodeKind(a.x, a.y + 1, a.z) == Terrain.N_SWIM) push(a, a.x, a.y + 1, a.z, a.y + 1, Move.SWIM_UP, 1.4, 0, 0, null);
            if (prof.swimDown && t.nodeKind(a.x, a.y - 1, a.z) == Terrain.N_SWIM) push(a, a.x, a.y - 1, a.z, a.y - 1, Move.SWIM_DOWN, 1.8, 0, 0, null);
        }
    }

    private void parkour(N a, int[] d, Direction dir) {
        double fa = a.floor;
        double apex = fa + JUMP_APEX + Terrain.PLAYER_H;
        if (!t.bodyClear(a.x, a.z, fa, apex, false)) return;
        double failDmg = 0;
        for (int g = 1; g <= prof.maxGap; g++) {
            int gx = a.x + d[0] * g, gz = a.z + d[1] * g;
            // the gap column itself: open for the whole jump arc, and not something you could walk on
            if (!t.bodyClear(gx, gz, fa, apex, false)) return;
            if (t.isNode(gx, a.y, gz) || t.isNode(gx, a.y + 1, gz)) return;
            int land = t.landing(gx, a.y - 1, gz, 48);
            if (land == Integer.MIN_VALUE) return; // lava / void / bottomless: never
            failDmg = Math.max(failDmg, Risk.fallDamage(fa - t.floor(gx, land, gz), safeFall, t.landingMultiplier(gx, land, gz)));
            if (failDmg > prof.maxGapFailDamage) return;

            // 2+ block gaps need a sprint jump, which needs a block of run-up behind the takeoff
            if (g >= 2) {
                int rx = a.x - d[0], rz = a.z - d[1];
                double fr = t.floor(rx, a.y, rz);
                if (Double.isNaN(fr) || Math.abs(fr - fa) > 0.1 || t.nodeKind(rx, a.y, rz) != Terrain.N_GROUND) return;
            }
            int lx = a.x + d[0] * (g + 1), lz = a.z + d[1] * (g + 1);
            for (int ly = a.y; ly >= a.y - 1; ly--) {
                if (!t.isNode(lx, ly, lz) || t.nodeKind(lx, ly, lz) != Terrain.N_GROUND) continue;
                double fl = t.floor(lx, ly, lz);
                double dh = fl - fa;
                double maxUp = g == 1 ? 0.6 : 0.1;
                if (dh > maxUp || dh < -1.6) continue;
                if (g == 3 && dh > -0.4 && prof != RiskProfile.BOLD) continue;
                if (!t.bodyClear(lx, lz, fl, apex, false)) continue;
                double c = 2.0 + 1.3 * g + failDmg * 0.3 * prof.riskWeight + (g >= 2 ? 0.5 : 0);
                push(a, lx, ly, lz, fl, Move.PARKOUR, c, 0, g, dir);
                return;
            }
        }
    }

    /** Diagonal moves need both side cells open at body height (no corner cutting). */
    private boolean corners(N a, int[] d, double from, double to) {
        return t.bodyClear(a.x + d[0], a.z, from, to, false) && t.bodyClear(a.x, a.z + d[1], from, to, false);
    }

    private boolean axisOk(int x, int y, int z, int[] d) {
        Direction.Axis travel = d[0] != 0 ? Direction.Axis.X : Direction.Axis.Z;
        return t.doorAxis(x, y, z) == travel;
    }

    /** Which way to face while climbing: into the wall the ladder hangs on. */
    Direction climbWall(int x, int y, int z) {
        BlockState s = t.state(x, y, z);
        if (s.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return s.getValue(BlockStateProperties.HORIZONTAL_FACING).getOpposite();
        for (Direction dd : Direction.Plane.HORIZONTAL) {
            if (t.kind(x + dd.getStepX(), y, z + dd.getStepZ()) == Terrain.SOLID) return dd;
        }
        return null;
    }

    // ------------------------------------------------------------------ output

    private Path build(N end, boolean complete, int expanded, long t0) {
        List<Step> out = new ArrayList<>();
        for (N n = end; n != null; n = n.parent) {
            Risk.NodeRisk r = risk.at(n.x, n.y, n.z);
            double mob = threats.isEmpty() ? 0 : threats.field(n.x + 0.5, n.floor, n.z + 0.5);
            String why = mob > r.value() && mob > 0.5 ? "near hostile mob" : r.why();
            out.add(new Step(new BlockPos(n.x, n.y, n.z), n.floor, n.move, r.value() + mob, why, n.fall, n.gap, n.dir));
        }
        Collections.reverse(out);
        return new Path(out, complete, end.g, expanded, (System.nanoTime() - t0) / 1_000_000);
    }

    /** The node the player is standing in (or just above), chosen by matching the floor to their feet. */
    public static BlockPos nodeNear(Terrain t, double px, double py, double pz) {
        int x = (int) Math.floor(px), z = (int) Math.floor(pz), y = (int) Math.floor(py);
        BlockPos best = null;
        double bestErr = 1.6;
        for (int dy = 1; dy >= -4; dy--) {
            double f = t.floor(x, y + dy, z);
            if (Double.isNaN(f)) continue;
            double err = Math.abs(f - py);
            if (err < bestErr) {
                bestErr = err;
                best = new BlockPos(x, y + dy, z);
            }
        }
        return best;
    }
}
