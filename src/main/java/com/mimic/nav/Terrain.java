package com.mimic.nav;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Cached view of the world for one planning pass.
 *
 * A <b>node</b> is a cell the player's feet can occupy, keyed by the cell that contains (or sits
 * just above) the floor. Its floor height F is exact, so slabs, carpets, snow layers, paths,
 * farmland and soul sand are walked on (with auto-step) instead of being jumped onto:
 * <ul>
 *   <li>cell holds a low shape (top ≤ 0.6): F = cell.y + top (carpet, bottom slab, snow)</li>
 *   <li>cell is empty and the block below is 0.6–1.0 tall: F = below.y + top (full blocks, farmland)</li>
 *   <li>cell is water: a swim node</li>
 *   <li>cell is a ladder/vine: a climb node</li>
 *   <li>cell is a door or fence gate over a floor: a door node</li>
 * </ul>
 * Body clearance is checked as a vertical interval [F, F+1.8] per column, so a low ceiling or a top
 * slab is handled exactly.
 */
public final class Terrain {

    // cell kinds
    static final byte UNKNOWN = 0, AIR = 1, SOLID = 2, WATER = 3, LAVA = 4, HAZARD = 5, CLIMB = 6, DOOR = 7, GATE = 8, UNLOADED = 9;

    // node kinds
    public static final byte N_NONE = 0, N_GROUND = 1, N_SWIM = 2, N_CLIMB = 3, N_DOOR = 4;

    public static final double PLAYER_H = 1.8;

    final Level level;
    final int minY, maxY;
    private final BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
    private final Long2ObjectOpenHashMap<BlockState> states = new Long2ObjectOpenHashMap<>();
    private final Long2ByteOpenHashMap kinds = new Long2ByteOpenHashMap();
    private final Long2DoubleOpenHashMap tops = new Long2DoubleOpenHashMap();
    private final Long2DoubleOpenHashMap bottoms = new Long2DoubleOpenHashMap();
    private final Long2DoubleOpenHashMap floors = new Long2DoubleOpenHashMap();
    private final Long2ByteOpenHashMap nodeKinds = new Long2ByteOpenHashMap();

    public Terrain(Level level) {
        this.level = level;
        this.minY = level.getMinY();
        this.maxY = level.getMaxY();
    }

    static long key(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }

    // ------------------------------------------------------------------ raw cells

    public BlockState state(int x, int y, int z) {
        long k = key(x, y, z);
        BlockState s = states.get(k);
        if (s == null) {
            mp.set(x, y, z);
            s = level.getBlockState(mp);
            states.put(k, s);
        }
        return s;
    }

    boolean loaded(int x, int z) {
        mp.set(x, 0, z);
        return level.hasChunkAt(mp);
    }

    byte kind(int x, int y, int z) {
        long k = key(x, y, z);
        byte c = kinds.getOrDefault(k, UNKNOWN);
        if (c != UNKNOWN) return c;
        c = classify(x, y, z);
        kinds.put(k, c);
        return c;
    }

    private byte classify(int x, int y, int z) {
        if (y < minY || y >= maxY) return y < minY ? AIR : AIR; // void below is air (and deadly, see Risk)
        if (!loaded(x, z)) return UNLOADED;
        BlockState s = state(x, y, z);
        if (isHazard(s)) return HAZARD;
        FluidState f = s.getFluidState();
        if (!f.isEmpty() && f.is(FluidTags.LAVA)) return LAVA;
        if (s.is(BlockTags.CLIMBABLE) && !s.is(Blocks.SCAFFOLDING)) return CLIMB;
        if (s.getBlock() instanceof DoorBlock) return DOOR;
        if (s.is(BlockTags.FENCE_GATES)) return GATE;
        mp.set(x, y, z);
        VoxelShape shape = s.getCollisionShape(level, mp);
        long k = key(x, y, z);
        if (shape.isEmpty()) {
            tops.put(k, -1);
            return !f.isEmpty() && f.is(FluidTags.WATER) ? WATER : AIR;
        }
        tops.put(k, shape.max(Direction.Axis.Y));
        bottoms.put(k, shape.min(Direction.Axis.Y));
        return SOLID;
    }

    /** Top of the collision shape within the cell (0..1.5), or -1 if empty. Only meaningful for SOLID. */
    double top(int x, int y, int z) {
        kind(x, y, z);
        return tops.getOrDefault(key(x, y, z), -1);
    }

    double bottom(int x, int y, int z) {
        kind(x, y, z);
        return bottoms.getOrDefault(key(x, y, z), 0);
    }

    static boolean isHazard(BlockState s) {
        return s.is(Blocks.FIRE) || s.is(Blocks.SOUL_FIRE) || s.is(Blocks.CACTUS) || s.is(Blocks.MAGMA_BLOCK)
                || s.is(Blocks.SWEET_BERRY_BUSH) || s.is(Blocks.POWDER_SNOW) || s.is(Blocks.CAMPFIRE)
                || s.is(Blocks.SOUL_CAMPFIRE) || s.is(Blocks.WITHER_ROSE) || s.is(Blocks.COBWEB)
                || s.is(Blocks.POINTED_DRIPSTONE);
    }

    /** Body can be in this cell without colliding. */
    boolean passable(byte k) {
        return k == AIR || k == WATER || k == CLIMB;
    }

    /**
     * Nothing blocks a player-sized body occupying heights [from, to] in this column. Shapes that end
     * below {@code from} (the floor itself, a slab) or start above {@code to} (a top slab) are fine.
     * Door/gate cells count as passable only when {@code doorOk}.
     */
    boolean bodyClear(int x, int z, double from, double to, boolean doorOk) {
        int y0 = (int) Math.floor(from + 1e-4), y1 = (int) Math.floor(to - 1e-4);
        for (int y = y0; y <= y1; y++) {
            byte k = kind(x, y, z);
            if (passable(k)) continue;
            if ((k == DOOR || k == GATE) && doorOk) continue;
            if (k == SOLID) {
                if (y + top(x, y, z) <= from + 0.01) continue;
                if (y + bottom(x, y, z) >= to - 0.01) continue;
            }
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ nodes

    /** Floor height of the node at this cell, or NaN if the player can't be here. */
    public double floor(int x, int y, int z) {
        long k = key(x, y, z);
        if (floors.containsKey(k)) return floors.get(k);
        computeNode(x, y, z);
        return floors.get(k);
    }

    public byte nodeKind(int x, int y, int z) {
        long k = key(x, y, z);
        if (!nodeKinds.containsKey(k)) computeNode(x, y, z);
        return nodeKinds.get(k);
    }

    public boolean isNode(int x, int y, int z) {
        return !Double.isNaN(floor(x, y, z));
    }

    private void computeNode(int x, int y, int z) {
        double f = Double.NaN;
        byte nk = N_NONE;
        byte c = kind(x, y, z);
        if (c == UNLOADED || y <= minY) {
            // nothing
        } else if (c == WATER) {
            byte up = kind(x, y + 1, z);
            if (passable(up)) {
                f = y;
                nk = N_SWIM;
            }
        } else if (c == CLIMB) {
            if (passable(kind(x, y + 1, z))) {
                f = y;
                nk = N_CLIMB;
            }
        } else if (c == SOLID) {
            double t = top(x, y, z);
            if (t <= 0.6 && bottom(x, y, z) < 0.01) {
                double ff = y + t;
                if (bodyClear(x, z, ff, ff + PLAYER_H, false)) {
                    f = ff;
                    nk = N_GROUND;
                }
            }
        } else if (c == AIR || c == DOOR || c == GATE) {
            byte b = kind(x, y - 1, z);
            if (b == SOLID) {
                double t = top(x, y - 1, z);
                if (t > 0.6 && t <= 1.0 + 1e-6) {
                    double ff = y - 1 + t;
                    boolean door = c != AIR;
                    if (door) {
                        // doors: the upper half is part of the door; gates: one block tall
                        boolean headOk = c == GATE ? bodyClear(x, z, y + 1, ff + PLAYER_H, false)
                                : kind(x, y + 1, z) == DOOR && bodyClear(x, z, y + 2, ff + PLAYER_H, false);
                        if (headOk) {
                            f = ff;
                            nk = N_DOOR;
                        }
                    } else if (bodyClear(x, z, ff, ff + PLAYER_H, false)) {
                        f = ff;
                        nk = N_GROUND;
                    }
                }
            }
        }
        long k = key(x, y, z);
        floors.put(k, f);
        nodeKinds.put(k, nk);
    }

    // ------------------------------------------------------------------ doors

    /** Axis a player must move along to pass through this door/gate cell. */
    Direction.Axis doorAxis(int x, int y, int z) {
        BlockState s = state(x, y, z);
        if (!s.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return Direction.Axis.Y;
        return s.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis();
    }

    public boolean doorOpen(int x, int y, int z) {
        BlockState s = state(x, y, z);
        return s.hasProperty(BlockStateProperties.OPEN) && s.getValue(BlockStateProperties.OPEN);
    }

    /** Wooden doors and all fence gates can be opened by hand. */
    public boolean doorOpenable(int x, int y, int z) {
        BlockState s = state(x, y, z);
        return s.is(BlockTags.FENCE_GATES) || DoorBlock.isWoodenDoor(s);
    }

    // ------------------------------------------------------------------ falls

    /**
     * Where a body falling from height {@code fromFeet} down column (x,z) lands: the first node at or
     * below cell y. Returns the landing cell's y, or Integer.MIN_VALUE if it hits lava/hazard/void
     * or nothing within {@code maxScan}.
     */
    int landing(int x, int y, int z, int maxScan) {
        for (int cy = y; cy >= y - maxScan; cy--) {
            if (cy <= minY) return Integer.MIN_VALUE;
            if (isNode(x, cy, z)) return cy;
            byte k = kind(x, cy, z);
            if (!passable(k)) return Integer.MIN_VALUE;
        }
        return Integer.MIN_VALUE;
    }

    /** Fall damage multiplier of whatever the node at this cell lands on. */
    double landingMultiplier(int x, int y, int z) {
        byte nk = nodeKind(x, y, z);
        if (nk == N_SWIM || nk == N_CLIMB) return 0;
        BlockState floorBlock = kind(x, y, z) == SOLID ? state(x, y, z) : state(x, y - 1, z);
        if (floorBlock.is(Blocks.SLIME_BLOCK)) return 0;
        if (floorBlock.is(Blocks.HAY_BLOCK) || floorBlock.is(Blocks.HONEY_BLOCK)) return 0.2;
        if (floorBlock.is(BlockTags.BEDS)) return 0.5;
        return 1;
    }

    /** Movement cost multiplier from the floor (soul sand, honey, etc.). */
    double floorSlowdown(int x, int y, int z) {
        BlockState fb = kind(x, y, z) == SOLID ? state(x, y, z) : state(x, y - 1, z);
        if (fb.is(Blocks.SOUL_SAND) || fb.is(Blocks.HONEY_BLOCK)) return 2.2;
        return 1;
    }
}
