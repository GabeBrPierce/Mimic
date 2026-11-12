package com.mimic.nav;

import com.mimic.motion.HumanLook;
import com.mimic.motion.HumanModel;
import com.mimic.nav.Path.Move;
import com.mimic.nav.Path.Step;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Navigation: plan a risk-weighted route, then walk it the way the recorded player moves.
 *
 * <b>Human-like execution</b> (fitted from the recordings, see HumanModel):
 * the route is split into legs; straight walkable runs are string-pulled to far waypoints. Heading
 * is not steered continuously: the error grows until it passes a threshold sampled from the
 * player's re-aim distribution, then one recorded-style mouse movement corrects it. Idle glances,
 * strafe taps, the jump lead before steps and the glide on arrival are all fitted. Special legs
 * add their own human behaviour: lining up carefully before a parkour jump, looking down before a
 * big drop, facing the wall while climbing, stopping to look at a door and right-clicking it, and
 * glancing at hostile mobs when they appear.
 *
 * <b>Risk monitoring</b> while walking: hostile mobs are rescanned every 5 ticks (reroute when one
 * comes near the route, back off from creepers), health is watched (stop at the profile's floor),
 * air (surface when low), the route ahead is re-validated against block changes, and falling off
 * the route triggers a replan.
 */
public final class Navigator {

    public enum Speed { WALK, SPRINT }

    enum LegType { RUN, ASCEND, DROP, PARKOUR, SWIM, SWIM_UP, SWIM_DOWN, CLIMB_UP, CLIMB_DOWN, DOOR }

    static final class Leg {
        final LegType type;
        final int startIdx, endIdx;
        final Step end;
        final Vec3 target;
        boolean started, glanced, backedUp;

        Leg(LegType type, int startIdx, int endIdx, Step end) {
            this.type = type;
            this.startIdx = startIdx;
            this.endIdx = endIdx;
            this.end = end;
            this.target = end.center();
        }
    }

    private static Navigator active;
    private static RiskProfile defaultProfile = RiskProfile.NORMAL;
    private static boolean showPath;
    private static volatile List<String> hud = List.of();

    // ---- task
    private Goal goal;
    private final Goal mainGoal;
    private final Speed speed;
    private final RiskProfile prof;
    private final Consumer<String> report;

    // ---- plan
    private Path path;
    private List<Leg> legs = List.of();
    private int li;
    private Terrain terrain;
    private Threats threats = Threats.NONE;
    private final Int2ObjectOpenHashMap<Vec3> planThreats = new Int2ObjectOpenHashMap<>();
    private final LongOpenHashSet avoid = new LongOpenHashSet();
    private int replans;
    private Risk.Report lastReport;

    // ---- human state
    private double reaimThreshold, pitchBase, jumpLead, parkourJumpAt;
    private long nextGlanceMs, strafeUntilMs, nextStrafeAllowedMs, wResumeAtMs;
    private int strafeDir, jumpTicks;
    private boolean wWanted = true, stopping;

    // ---- progress
    private double bestDist = Double.MAX_VALUE;
    private int ticksSinceProgress, ticks;

    // ---- doors
    private int doorPhase, doorTimer, doorTries;
    private boolean backingUp;

    // ---- threats
    private final IntOpenHashSet seen = new IntOpenHashSet();
    private Threats.Threat pendingGlance;
    private long glanceAtMs, lastThreatReplanMs, fleeUntilMs;
    private boolean fleeing;
    private float lastHp = -1;

    private Navigator(Goal goal, Speed speed, RiskProfile prof, Consumer<String> report) {
        this.goal = goal;
        this.mainGoal = goal;
        this.speed = speed;
        this.prof = prof;
        this.report = report;
        HumanModel m = HumanModel.get();
        pitchBase = HumanModel.clamp(HumanModel.gauss(m.walkPitchMean, 3), -5, 35);
        resampleThreshold();
        jumpLead = sampleJumpLead();
        nextGlanceMs = now() + (long) HumanModel.lognormal(900, 2500);
    }

    // ------------------------------------------------------------------ public API

    public static boolean active() {
        return active != null;
    }

    public static RiskProfile defaultProfile() {
        return defaultProfile;
    }

    public static void setDefaultProfile(RiskProfile p) {
        defaultProfile = p;
    }

    public static boolean toggleShowPath() {
        return showPath = !showPath;
    }

    public static List<String> hudLines() {
        return hud;
    }

    public static Path currentPath() {
        return active == null ? null : active.path;
    }

    public static void start(Goal goal, Speed speed, RiskProfile prof, Consumer<String> report) {
        stop(null);
        Navigator n = new Navigator(goal, speed, prof == null ? defaultProfile : prof, report);
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null) return;
        n.threats = Threats.scan(p, 24, n.prof.threatRadius);
        if (!n.replan()) {
            report.accept("No safe route to " + goal.describe() + " (" + n.prof.name().toLowerCase() + " profile)");
            return;
        }
        active = n;
        Path path = n.path;
        Step worst = path.riskiest();
        report.accept(String.format("Going to %s: %.0f m, %d legs%s, %s profile%s",
                goal.describe(), path.length(), n.legs.size(), path.complete ? "" : " (first stretch)",
                n.prof.name().toLowerCase(),
                worst != null && worst.risk() >= 1 ? ", riskiest: " + worst.why() + " at " + worst.cell().toShortString() : ""));
        if (path.count(Move.PARKOUR) > 0 || path.count(Move.DOOR) > 0 || path.count(Move.CLIMB_UP) > 0)
            report.accept(String.format("Route uses %d jumps across gaps, %d doors, %d ladder steps, %d drops",
                    path.count(Move.PARKOUR), path.count(Move.DOOR), path.count(Move.CLIMB_UP) + path.count(Move.CLIMB_DOWN), path.count(Move.DROP)));
    }

    public static void stop(String why) {
        if (active == null) return;
        Navigator n = active;
        active = null;
        hud = List.of();
        releaseKeys();
        HumanLook.cancel();
        if (why != null && n.report != null) n.report.accept(why);
    }

    /** The node the player is in right now. */
    public static BlockPos nodeAt(Terrain t, LocalPlayer p) {
        return Planner.nodeNear(t, p.getX(), p.getY(), p.getZ());
    }

    /** Plan without walking: for /mimic route. */
    public static Path preview(Goal goal, RiskProfile prof) {
        LocalPlayer p = Minecraft.getInstance().player;
        Terrain t = new Terrain(p.level());
        Risk r = new Risk(t);
        Threats th = Threats.scan(p, 24, prof.threatRadius);
        BlockPos s = nodeAt(t, p);
        if (s == null) s = p.blockPosition();
        return new Planner(t, r, th, prof, p.getHealth(), Risk.safeFall(p), null).plan(s, goal);
    }

    // ------------------------------------------------------------------ planning

    private boolean replan() {
        LocalPlayer p = Minecraft.getInstance().player;
        if (p == null) return false;
        Level level = p.level();
        Terrain t = new Terrain(level);
        Risk r = new Risk(t);
        BlockPos s = nodeAt(t, p);
        if (s == null) s = p.blockPosition();
        Path np = new Planner(t, r, threats, prof, p.getHealth(), Risk.safeFall(p), avoid).plan(s, goal);
        boolean atGoal = goal.reached(s.getX(), s.getY(), s.getZ(), t.floor(s.getX(), s.getY(), s.getZ()));
        if (np.steps.size() < 2 && !atGoal) return false;
        path = np;
        terrain = t;
        legs = buildLegs(t, r, np);
        li = 0;
        planThreats.clear();
        for (Threats.Threat th : threats.list) planThreats.put(th.id, th.pos);
        resetProgress();
        doorPhase = 0;
        stopping = false;
        return true;
    }

    private void resetProgress() {
        bestDist = Double.MAX_VALUE;
        ticksSinceProgress = 0;
    }

    /** Split the route into legs; straight runs of walking are string-pulled into far waypoints. */
    private static List<Leg> buildLegs(Terrain t, Risk r, Path path) {
        List<Leg> out = new ArrayList<>();
        List<Step> s = path.steps;
        int i = 1;
        while (i < s.size()) {
            Move m = s.get(i).move();
            if (m == Move.WALK || m == Move.SWIM) {
                int j = i;
                while (j + 1 < s.size() && s.get(j + 1).move() == m) j++;
                int a = i - 1;
                while (a < j) {
                    int k = a + 1;
                    for (int c = Math.min(j, a + 16); c > a + 1; c--) {
                        if (straightOk(t, r, s, a, c, m == Move.SWIM)) {
                            k = c;
                            break;
                        }
                    }
                    out.add(new Leg(m == Move.SWIM ? LegType.SWIM : LegType.RUN, a, k, s.get(k)));
                    a = k;
                }
                i = j + 1;
            } else if (m == Move.CLIMB_UP || m == Move.CLIMB_DOWN || m == Move.SWIM_UP || m == Move.SWIM_DOWN) {
                int j = i;
                while (j + 1 < s.size() && s.get(j + 1).move() == m) j++;
                LegType lt = switch (m) {
                    case CLIMB_UP -> LegType.CLIMB_UP;
                    case CLIMB_DOWN -> LegType.CLIMB_DOWN;
                    case SWIM_UP -> LegType.SWIM_UP;
                    default -> LegType.SWIM_DOWN;
                };
                out.add(new Leg(lt, i - 1, j, s.get(j)));
                i = j + 1;
            } else {
                LegType lt = switch (m) {
                    case ASCEND -> LegType.ASCEND;
                    case DROP -> LegType.DROP;
                    case PARKOUR -> LegType.PARKOUR;
                    case DOOR -> LegType.DOOR;
                    default -> LegType.RUN;
                };
                out.add(new Leg(lt, i - 1, i, s.get(i)));
                i++;
            }
        }
        return out;
    }

    /**
     * Can the player walk in a straight line from step a to step c? Every column under the body
     * (centre and ±0.3 to each side) must be a plain node within auto-step of the last, and no riskier
     * than what the planned route itself passes.
     */
    private static boolean straightOk(Terrain t, Risk r, List<Step> s, int a, int c, boolean swim) {
        double maxRisk = 0;
        for (int n = a; n <= c; n++) maxRisk = Math.max(maxRisk, s.get(n).risk());
        Vec3 va = s.get(a).center(), vc = s.get(c).center();
        double len = Math.sqrt((vc.x - va.x) * (vc.x - va.x) + (vc.z - va.z) * (vc.z - va.z));
        if (len < 1e-6) return true;
        double nx = -(vc.z - va.z) / len, nz = (vc.x - va.x) / len;
        double[] lastF = {va.y, va.y, va.y};
        int baseY = s.get(a).cell().getY();
        for (double d = 0; d <= len; d += 0.25) {
            double x = va.x + (vc.x - va.x) * d / len, z = va.z + (vc.z - va.z) * d / len;
            double[] offs = {-0.3, 0, 0.3};
            for (int o = 0; o < 3; o++) {
                int bx = Mth.floor(x + nx * offs[o]), bz = Mth.floor(z + nz * offs[o]);
                int found = Integer.MIN_VALUE;
                double bestErr = 0.61;
                for (int y = baseY + 1; y >= baseY - 1; y--) {
                    double f = t.floor(bx, y, bz);
                    if (Double.isNaN(f)) continue;
                    if (Math.abs(f - lastF[o]) < bestErr) {
                        bestErr = Math.abs(f - lastF[o]);
                        found = y;
                    }
                }
                if (found == Integer.MIN_VALUE) return false;
                byte kind = t.nodeKind(bx, found, bz);
                if (swim ? kind != Terrain.N_SWIM : kind != Terrain.N_GROUND) return false;
                if (r.at(bx, found, bz).value() > maxRisk + 0.3) return false;
                lastF[o] = t.floor(bx, found, bz);
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ per-tick driver

    private static Path previewPath;
    private static int previewTicks;

    /** Show a planned-but-not-walked route with particles for a while. */
    public static void showPreview(Path p) {
        previewPath = p;
        previewTicks = 300;
    }

    public static void onTick() {
        Minecraft mc = Minecraft.getInstance();
        if (previewTicks > 0 && mc.player != null) {
            if (previewTicks-- % 10 == 0) {
                for (Step s : previewPath.steps) {
                    var type = s.risk() >= 1.5 ? ParticleTypes.ANGRY_VILLAGER : ParticleTypes.HAPPY_VILLAGER;
                    mc.player.level().addParticle(type, s.cell().getX() + 0.5, s.floor() + 0.15, s.cell().getZ() + 0.5, 0, 0, 0);
                }
            }
        }
        if (active == null) return;
        if (mc.player == null) {
            stop(null);
            return;
        }
        if (mc.gui.screen() != null) { // never walk while a menu or chat is open
            releaseKeys();
            return;
        }
        try {
            active.tick(mc, mc.player);
            if (active != null) {
                active.updateHud(mc.player);
                if (showPath && active.ticks % 10 == 0) active.drawPath(mc.player.level());
            }
        } catch (RuntimeException e) {
            System.err.println("[mimic] nav tick failed: " + e);
            e.printStackTrace();
            stop("Navigation failed: " + e);
        }
    }

    private void tick(Minecraft mc, LocalPlayer p) {
        ticks++;
        long now = now();
        if (!monitor(p, now)) return;

        Vec3 pos = p.position();
        boolean inWater = p.isInWater();

        // ---------------- arrival
        if (li >= legs.size()) {
            if (!path.complete) {
                nextStretch("Couldn't find a way further toward " + goal.describe());
                return;
            }
            stopping = true;
        } else if (li == legs.size() - 1 && path.complete && legs.get(li).type == LegType.RUN
                && horiz(pos, legs.get(li).target) < 0.6 + HumanModel.get().glideBlocks
                && Math.abs(pos.y - legs.get(li).target.y) < 1.2) {
            stopping = true; // let go of W early and glide in, like a person
        }
        if (stopping) {
            releaseKeys();
            if (horiz(p.getDeltaMovement(), Vec3.ZERO) < 0.03 || li >= legs.size()) arrive(p);
            return;
        }

        Leg leg = legs.get(li);
        if (!leg.started) {
            leg.started = true;
            resetProgress();
            onLegStart(leg, p);
        }

        // ---------------- leg completion
        if (legDone(leg, p, pos, inWater)) {
            li++;
            if (li < legs.size() && legs.get(li).type == LegType.PARKOUR) parkourJumpAt = HumanModel.clamp(HumanModel.gauss(0.5, 0.1), 0.3, 0.72);
            return;
        }
        if (legFailed(leg, p, pos)) {
            nextStretch("Lost the route and couldn't find another to " + goal.describe());
            return;
        }

        // ---------------- per-leg control
        Vec3 aim = leg.target;
        boolean forward = true, back = false, jump = false, sneak = false, tight = false, lookOverride = false, strafeOk = false;
        boolean sprintOk = speed == Speed.SPRINT || fleeing;
        double pitch = pitchBase;
        double edgeDist = horiz(pos, aim) - 0.5;

        switch (leg.type) {
            case RUN -> {
                strafeOk = true;
                if (prof.sneakOnEdges && onRiskyEdge(p) && !nextIsDrop()) {
                    sneak = true;
                    sprintOk = false;
                }
            }
            case ASCEND -> {
                if ((p.onGround() || p.onClimbable()) && edgeDist <= jumpLead) {
                    jumpTicks = 2 + HumanModel.RNG.nextInt(3);
                    jumpLead = sampleJumpLead();
                }
                if (inWater) jump = true;
            }
            case DROP -> {
                pitch = pitchBase + 8;
                if (!leg.glanced && leg.end.fall() >= 3 && edgeDist < 2.0) {
                    leg.glanced = true;
                    if (HumanModel.RNG.nextDouble() < 0.65 && !HumanLook.busy()) { // peek over the edge
                        float[] a = HumanLook.anglesTo(leg.target);
                        HumanLook.steer(a[0], HumanModel.clamp(a[1], 10, 70), true);
                        lookOverride = true;
                    }
                }
                sprintOk = sprintOk && leg.end.fall() < 3;
            }
            case PARKOUR -> {
                tight = true;
                sprintOk = leg.end.gap() >= 2 || sprintOk;
                float[] a = HumanLook.anglesTo(leg.target);
                pitch = HumanModel.clamp(a[1], 5, 45); // eyes on the landing block
                Step takeoff = path.steps.get(leg.startIdx);
                Direction d = leg.end.dir();
                double sAlong = (pos.x - (takeoff.cell().getX() + 0.5)) * d.getStepX() + (pos.z - (takeoff.cell().getZ() + 0.5)) * d.getStepZ();
                double err = Math.abs(Mth.wrapDegrees(yawTo(pos, aim) - p.getYRot()));
                double vAlong = p.getDeltaMovement().x * d.getStepX() + p.getDeltaMovement().z * d.getStepZ();
                if (leg.end.gap() >= 2 && p.onGround() && !leg.backedUp && sAlong > -0.5 && vAlong < 0.12 && err <= 10) {
                    leg.backedUp = true; // too slow to clear it: step back for a run-up, like a person
                    backingUp = true;
                }
                if (backingUp) {
                    if (sAlong <= -0.85 || !p.onGround()) backingUp = false;
                    else {
                        forward = false;
                        back = true;
                        sprintOk = false;
                    }
                } else if (p.onGround() && sAlong > -0.8 && sAlong < parkourJumpAt && err > 10) {
                    forward = false; // not lined up: stop at the edge and re-aim first
                    sprintOk = false;
                } else if (p.onGround() && sAlong >= parkourJumpAt) {
                    jumpTicks = 2;
                }
            }
            case SWIM -> {
                pitch = pitchBase - 6;
                jump = aim.y >= pos.y - 0.2 || p.horizontalCollision;
                sprintOk = false;
            }
            case SWIM_UP -> {
                jump = true;
                forward = false;
                lookOverride = true;
            }
            case SWIM_DOWN -> {
                sneak = true;
                forward = false;
                lookOverride = true;
            }
            case CLIMB_UP -> {
                lookOverride = true;
                sprintOk = false;
                aim = wallPoint(leg, pos);
            }
            case CLIMB_DOWN -> {
                lookOverride = true;
                forward = false;
                sprintOk = false;
            }
            case DOOR -> {
                sprintOk = false;
                if (!doorStep(p, leg)) {
                    forward = false;
                    lookOverride = true;
                }
            }
        }
        if (p.isUnderWater() && p.getAirSupply() < 90) jump = true; // surface for air

        // ---------------- progress / stuck
        double prog = switch (leg.type) {
            case CLIMB_UP, CLIMB_DOWN, SWIM_UP, SWIM_DOWN -> Math.abs(pos.y - leg.target.y);
            default -> horiz(pos, leg.target);
        };
        if (prog < bestDist - 0.25) {
            bestDist = prog;
            ticksSinceProgress = 0;
        } else if (!(leg.type == LegType.DOOR && doorPhase > 0 && doorPhase < 4)) {
            ticksSinceProgress++;
        }
        if (ticksSinceProgress == 30 && p.onGround()) jumpTicks = 3;
        if (ticksSinceProgress > 90) {
            nextStretch("Stuck - giving up on " + goal.describe());
            return;
        }

        // ---------------- heading: discrete, threshold-triggered re-aims
        double desiredYaw = yawTo(pos, aim);
        double err = Mth.wrapDegrees(desiredYaw - p.getYRot());
        double absErr = Math.abs(err);
        if (!lookOverride && !HumanLook.busy()) {
            double thr = tight ? Math.min(reaimThreshold, 3.5) : reaimThreshold;
            if (pendingGlance != null && now >= glanceAtMs && (leg.type == LegType.RUN || leg.type == LegType.SWIM)) {
                lookAtThreat(p);
            } else if (absErr > thr || absErr > 45) {
                double pt = HumanModel.clamp(pitch + HumanModel.gauss(0, tight ? 1 : 3), -10, 50);
                HumanLook.steer(desiredYaw + HumanModel.gauss(0, tight ? 0.5 : 1.5), pt, true);
                resampleThreshold();
            } else if (now >= nextGlanceMs && !tight) {
                glance(p, desiredYaw);
            }
        }

        // ---------------- W: release for sharp turns, re-press after a human gap
        if (absErr > 75 && !lookOverride) {
            wWanted = false;
        } else if (!wWanted) {
            if (wResumeAtMs == 0) wResumeAtMs = now + (long) HumanModel.lognormal(HumanModel.get().wGapMsP50 * 0.4, HumanModel.get().wGapMsP50);
            if (now >= wResumeAtMs) {
                wWanted = true;
                wResumeAtMs = 0;
            }
        }

        // ---------------- strafe taps to correct sideways drift
        HumanModel m = HumanModel.get();
        if (now >= strafeUntilMs) strafeDir = 0;
        if (strafeOk && strafeDir == 0 && now >= nextStrafeAllowedMs && absErr < 20 && !inWater) {
            Vec3 from = path.steps.get(leg.startIdx).center();
            double lateral = lateralOffset(from, leg.target, pos);
            if (Math.abs(lateral) > 0.45) {
                strafeDir = lateral > 0 ? -1 : 1;
                strafeUntilMs = now + (long) HumanModel.clamp(HumanModel.lognormal(m.strafeTapMsP50, m.strafeTapMsP90), 80, 700);
                nextStrafeAllowedMs = strafeUntilMs + (long) (1000 / Math.max(0.1, m.strafeTapsPerSec) * HumanModel.RNG.nextDouble());
            }
        }
        if (!strafeOk) strafeDir = 0;

        // ---------------- jump
        if (p.horizontalCollision && p.onGround() && absErr < 30 && ticksSinceProgress > 4 && leg.type != LegType.DOOR) jumpTicks = Math.max(jumpTicks, 2);
        if (jumpTicks > 0) {
            jump = true;
            jumpTicks--;
        }

        boolean sprint = sprintOk && absErr < 25 && p.getFoodData().getFoodLevel() > 6 && !inWater && !sneak;
        boolean w = forward && (wWanted || lookOverride);
        if (leg.type == LegType.CLIMB_UP) w = true;

        press(mc.options.keyUp, w);
        press(mc.options.keyLeft, strafeDir == -1);
        press(mc.options.keyRight, strafeDir == 1);
        press(mc.options.keyJump, jump);
        press(mc.options.keySprint, sprint);
        press(mc.options.keyShift, sneak);
        press(mc.options.keyDown, back);
    }

    // ------------------------------------------------------------------ legs

    private void onLegStart(Leg leg, LocalPlayer p) {
        switch (leg.type) {
            case CLIMB_UP, CLIMB_DOWN -> {
                Direction wall = leg.end.dir();
                double yaw = wall == null ? p.getYRot() : wall.toYRot();
                double pitch = leg.type == LegType.CLIMB_UP ? HumanModel.gauss(-35, 8) : HumanModel.gauss(30, 10);
                HumanLook.steer(yaw + HumanModel.gauss(0, 4), HumanModel.clamp(pitch, -70, 70), true);
            }
            case SWIM_UP -> HumanLook.steer(p.getYRot(), HumanModel.clamp(HumanModel.gauss(-40, 10), -80, 0), true);
            case SWIM_DOWN -> HumanLook.steer(p.getYRot(), HumanModel.clamp(HumanModel.gauss(45, 10), 10, 85), true);
            case PARKOUR -> {
                parkourJumpAt = HumanModel.clamp(HumanModel.gauss(0.5, 0.1), 0.3, 0.72);
                backingUp = false;
            }
            case DOOR -> {
                doorPhase = 0;
                doorTries = 0;
            }
            default -> {
            }
        }
    }

    private boolean legDone(Leg leg, LocalPlayer p, Vec3 pos, boolean inWater) {
        Vec3 t = leg.target;
        double hd = horiz(pos, t);
        return switch (leg.type) {
            case RUN -> {
                if (Math.abs(pos.y - t.y) > 1.0) yield false;
                Vec3 from = path.steps.get(leg.startIdx).center();
                boolean passed = dotHoriz(t.subtract(from), pos.subtract(t)) > 0 && hd < 2.0;
                yield hd < 0.7 || passed;
            }
            case ASCEND -> (p.onGround() || inWater) && pos.y >= t.y - 0.15 && hd < 0.9;
            case DROP -> (p.onGround() || inWater || p.onClimbable()) && pos.y <= t.y + 0.6 && hd < 1.2;
            case PARKOUR -> p.onGround() && Math.abs(pos.y - t.y) < 0.7 && hd < 1.3;
            case SWIM -> hd < 0.9 && Math.abs(pos.y - t.y) < 1.3;
            case SWIM_UP -> pos.y >= t.y - 0.3;
            case SWIM_DOWN -> pos.y <= t.y + 0.3;
            case CLIMB_UP -> pos.y >= t.y - 0.05;
            case CLIMB_DOWN -> pos.y <= t.y + 0.15 || p.onGround() && pos.y <= t.y + 0.6;
            case DOOR -> hd < 0.45 && doorPhase >= 4 || hd < 0.3;
        };
    }

    /** Fell off, missed a jump, or got knocked away from the route. */
    private boolean legFailed(Leg leg, LocalPlayer p, Vec3 pos) {
        Step from = path.steps.get(leg.startIdx);
        double lowest = Math.min(from.floor(), leg.end.floor());
        if (p.onGround() && pos.y < lowest - 1.4) return true;
        if (leg.type == LegType.RUN || leg.type == LegType.SWIM) {
            double off = Math.abs(lateralOffset(from.center(), leg.target, pos));
            return off > 3.0;
        }
        return false;
    }

    /** Partial route used up, stuck, or knocked off: plan the next stretch from here. */
    private void nextStretch(String failMsg) {
        if (++replans > 40 || !replan()) stop(failMsg);
    }

    private void arrive(LocalPlayer p) {
        if (fleeing) {
            fleeing = false;
            goal = mainGoal;
            report.accept("Clear - resuming");
            nextStretch("No route back to " + goal.describe());
            return;
        }
        Vec3 look = goal.lookTarget();
        String what = goal.describe();
        stop(null);
        if (look != null) {
            double dist = Math.max(0.5, p.getEyePosition().distanceTo(look));
            HumanLook.lookAt(look, Math.toDegrees(Math.atan(0.35 / dist)), () -> report.accept("Arrived, looking at " + what));
        } else {
            report.accept("Arrived at " + what);
        }
    }

    /** Door leg. Returns true while it should walk (approach / pass through), false while stopped to open it. */
    private boolean doorStep(LocalPlayer p, Leg leg) {
        BlockPos door = leg.end.cell();
        Level level = p.level();
        boolean open = isOpen(level, door);
        Vec3 c = leg.target;
        switch (doorPhase) {
            case 0 -> {
                if (open) {
                    doorPhase = 4;
                    return true;
                }
                if (horiz(p.position(), c) > 1.9) return true;
                doorPhase = 1;
                HumanLook.cancel();
                Vec3 mid = new Vec3(door.getX() + 0.5, door.getY() + (level.getBlockState(door).is(net.minecraft.tags.BlockTags.FENCE_GATES) ? 0.5 : 0.9), door.getZ() + 0.5);
                HumanLook.lookAt(mid, 7, () -> {
                    if (doorPhase == 1) doorPhase = 2;
                });
                return false;
            }
            case 1 -> {
                if (++doorTimer > 60) doorRetry(p, leg);
                return false;
            }
            case 2 -> {
                HitResult hr = Minecraft.getInstance().hitResult;
                boolean onDoor = hr instanceof BlockHitResult bh && hr.getType() == HitResult.Type.BLOCK
                        && (bh.getBlockPos().equals(door) || bh.getBlockPos().equals(door.above()));
                if (!onDoor) {
                    doorRetry(p, leg);
                    return false;
                }
                Minecraft.getInstance().options.keyUse.setDown(true); // one tick of right-click
                doorPhase = 3;
                doorTimer = 3 + HumanModel.RNG.nextInt(5); // reaction before walking on
                return false;
            }
            case 3 -> {
                Minecraft.getInstance().options.keyUse.setDown(false);
                if (--doorTimer > 0) return false;
                if (open) {
                    doorPhase = 4;
                    return true;
                }
                doorRetry(p, leg);
                return false;
            }
            default -> {
                return true;
            }
        }
    }

    private void doorRetry(LocalPlayer p, Leg leg) {
        doorTimer = 0;
        if (++doorTries >= 3) {
            avoid.add(leg.end.cell().asLong());
            report.accept("Door at " + leg.end.cell().toShortString() + " won't open - finding another way");
            nextStretch("No way around the door at " + leg.end.cell().toShortString());
            return;
        }
        doorPhase = 0;
    }

    private static boolean isOpen(Level level, BlockPos door) {
        BlockState s = level.getBlockState(door);
        return s.hasProperty(BlockStateProperties.OPEN) && s.getValue(BlockStateProperties.OPEN);
    }

    private Vec3 wallPoint(Leg leg, Vec3 pos) {
        Direction wall = leg.end.dir();
        Vec3 c = leg.target;
        return wall == null ? c : new Vec3(c.x + wall.getStepX(), pos.y, c.z + wall.getStepZ());
    }

    private boolean onRiskyEdge(LocalPlayer p) {
        if (terrain == null) return false;
        BlockPos c = nodeAt(terrain, p);
        if (c == null) return false;
        Risk.NodeRisk r = new Risk(terrain).at(c.getX(), c.getY(), c.getZ());
        return r.why() != null && r.why().contains("drop") && r.value() >= 1.5;
    }

    private boolean nextIsDrop() {
        return li + 1 < legs.size() && legs.get(li + 1).type == LegType.DROP && horiz(Minecraft.getInstance().player.position(), legs.get(li).target) < 2;
    }

    // ------------------------------------------------------------------ risk monitor

    /** Returns false if navigation was stopped or restarted this tick. */
    private boolean monitor(LocalPlayer p, long now) {
        float hp = p.getHealth();
        if (lastHp >= 0 && hp < lastHp && prof.abortHp > 0 && hp <= prof.abortHp) {
            stop(String.format("Stopped: health down to %.0f (%s profile stops at %.0f)", hp, prof.name().toLowerCase(), prof.abortHp));
            return false;
        }
        lastHp = hp;

        if (ticks % 5 == 0) {
            threats = Threats.scan(p, 24, prof.threatRadius);
            for (Threats.Threat th : threats.list) {
                if (seen.contains(th.id)) continue;
                double d = th.pos.distanceTo(p.position());
                if (d > 16) continue;
                seen.add(th.id);
                if (pendingGlance == null && p.hasLineOfSight(th.entity)) {
                    pendingGlance = th;
                    glanceAtMs = now + (long) HumanModel.clamp(HumanModel.lognormal(350, 800), 150, 1500); // reaction time
                }
            }
            // creepers: back off
            for (Threats.Threat th : threats.list) {
                if (!th.creeper) continue;
                double d = th.pos.distanceTo(p.position());
                if (!fleeing && (d < 3.2 || th.ignited && d < 5.5)) {
                    fleeing = true;
                    fleeUntilMs = now + 6000;
                    goal = Goal.awayFrom(th.pos, 9);
                    report.accept("Creeper " + Math.round(d) + "m away - backing off");
                    nextStretch("Can't get away from the creeper");
                    return active == this;
                }
            }
            // a mob turned up near the route: reroute (rate-limited)
            if (!fleeing && now - lastThreatReplanMs > 2500 && routeThreatened()) {
                lastThreatReplanMs = now;
                Threats.Threat n = threats.nearest();
                report.accept("Rerouting around " + (n == null ? "a mob" : n.type));
                nextStretch("No safe route with mobs around");
                return active == this;
            }
        }
        if (fleeing && now > fleeUntilMs) {
            fleeing = false;
            goal = mainGoal;
            nextStretch("No route back to " + goal.describe());
            return active == this;
        }

        // the world changed under the route (block broken/placed, door closed)
        if (ticks % 10 == 0 && !routeStillValid(p)) {
            nextStretch("The way to " + goal.describe() + " is blocked now");
            return active == this;
        }
        return true;
    }

    private boolean routeThreatened() {
        if (threats.isEmpty() || li >= legs.size()) return false;
        boolean changed = false;
        for (Threats.Threat th : threats.list) {
            Vec3 was = planThreats.get(th.id);
            if (was == null || was.distanceTo(th.pos) > 3) {
                changed = true;
                break;
            }
        }
        if (!changed) return false;
        int from = legs.get(li).startIdx;
        for (int i = from; i < Math.min(path.steps.size(), from + 24); i++) {
            Step s = path.steps.get(i);
            if (threats.field(s.cell().getX() + 0.5, s.floor(), s.cell().getZ() + 0.5) > 1.0) return true;
        }
        return false;
    }

    private boolean routeStillValid(LocalPlayer p) {
        if (li >= legs.size()) return true;
        Terrain fresh = new Terrain(p.level());
        int from = legs.get(li).startIdx + 1;
        for (int i = from; i < Math.min(path.steps.size(), from + 6); i++) {
            Step s = path.steps.get(i);
            BlockPos c = s.cell();
            double f = fresh.floor(c.getX(), c.getY(), c.getZ());
            if (Double.isNaN(f) || Math.abs(f - s.floor()) > 0.2) return false;
        }
        return true;
    }

    private void lookAtThreat(LocalPlayer p) {
        Threats.Threat th = pendingGlance;
        pendingGlance = null;
        if (th == null || !th.entity.isAlive()) return;
        float[] a = HumanLook.anglesTo(th.entity.getEyePosition());
        HumanLook.steer(a[0], HumanModel.clamp(a[1], -40, 40), true);
        nextGlanceMs = now() + (long) HumanModel.clamp(HumanModel.lognormal(1200, 3000), 600, 5000);
    }

    // ------------------------------------------------------------------ human bits

    /** Small idle look movement, staying near the heading. */
    private void glance(LocalPlayer p, double desiredYaw) {
        HumanModel m = HumanModel.get();
        double amp = HumanModel.clamp(HumanModel.lognormal(2.0, 7.0), 0.4, 14);
        double ang = HumanModel.RNG.nextDouble() * Math.PI * 2;
        double ty = p.getYRot() + Math.cos(ang) * amp;
        double tp = p.getXRot() + Math.sin(ang) * amp * 0.6;
        ty += Mth.wrapDegrees(desiredYaw - ty) * 0.35;
        tp += (pitchBase - tp) * 0.35;
        HumanLook.steer(ty, HumanModel.clamp(tp, -20, 50), true);
        nextGlanceMs = now() + (long) HumanModel.clamp(HumanModel.lognormal(m.idleGapP50 * 4, m.idleGapP90 * 3), 250, 6000);
    }

    private void resampleThreshold() {
        HumanModel m = HumanModel.get();
        reaimThreshold = HumanModel.clamp(HumanModel.lognormalIqr(m.reaimP25, m.reaimP50, m.reaimP75), 3, 45);
    }

    private double sampleJumpLead() {
        HumanModel m = HumanModel.get();
        return HumanModel.clamp(HumanModel.gauss(m.jumpLeadMean, m.jumpLeadStd), 0.35, 1.8);
    }

    // ------------------------------------------------------------------ HUD / debug

    private void updateHud(LocalPlayer p) {
        if (ticks % 10 == 1 || lastReport == null) {
            lastReport = Risk.assess(p, threats, new Terrain(p.level()));
        }
        double left = 0;
        Vec3 prev = p.position();
        for (int i = li; i < legs.size(); i++) {
            left += prev.distanceTo(legs.get(i).target);
            prev = legs.get(i).target;
        }
        String legName = li < legs.size() ? legs.get(li).type.name().toLowerCase() : "arriving";
        List<String> lines = new ArrayList<>();
        lines.add(String.format("NAV %s  %.0fm%s  %s  [%s]", goal.describe(), left, path.complete ? "" : "+", legName, prof.name().toLowerCase()));
        String reasons = lastReport.reasons().isEmpty() ? "" : "  " + String.join(", ", lastReport.reasons());
        lines.add("risk " + lastReport.label() + reasons);
        hud = lines;
    }

    private void drawPath(Level level) {
        if (path == null || li >= legs.size()) return;
        int from = legs.get(li).startIdx;
        for (int i = from; i < Math.min(path.steps.size(), from + 96); i++) {
            Step s = path.steps.get(i);
            var type = s.risk() >= 1.5 ? ParticleTypes.ANGRY_VILLAGER : ParticleTypes.HAPPY_VILLAGER;
            level.addParticle(type, s.cell().getX() + 0.5, s.floor() + 0.15, s.cell().getZ() + 0.5, 0, 0, 0);
        }
        for (int i = li; i < legs.size(); i++) {
            Vec3 t = legs.get(i).target;
            level.addParticle(ParticleTypes.ELECTRIC_SPARK, t.x, t.y + 0.6, t.z, 0, 0, 0);
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void press(KeyMapping k, boolean down) {
        k.setDown(down);
    }

    public static void releaseKeys() {
        var o = Minecraft.getInstance().options;
        for (KeyMapping k : new KeyMapping[]{o.keyUp, o.keyDown, o.keyLeft, o.keyRight, o.keyJump, o.keySprint, o.keyShift, o.keyUse}) k.setDown(false);
    }

    private static double yawTo(Vec3 from, Vec3 to) {
        return Math.toDegrees(Math.atan2(-(to.x - from.x), to.z - from.z));
    }

    private static double horiz(Vec3 a, Vec3 b) {
        double dx = a.x - b.x, dz = a.z - b.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double dotHoriz(Vec3 a, Vec3 b) {
        return a.x * b.x + a.z * b.z;
    }

    /** Signed horizontal distance of p from the line a->b; positive = to the right when facing b. */
    private static double lateralOffset(Vec3 a, Vec3 b, Vec3 p) {
        double dx = b.x - a.x, dz = b.z - a.z;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1e-6) return 0;
        return ((p.x - a.x) * (-dz) + (p.z - a.z) * dx) / len;
    }

    private static long now() {
        return System.currentTimeMillis();
    }
}
