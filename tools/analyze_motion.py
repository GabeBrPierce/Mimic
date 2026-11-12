"""
Fits a human motion model from Mimic recordings.

  python tools/analyze_motion.py <instance>/mimic-data/episodes [--out model.json]

Writes src/main/resources/assets/mimic/human_model.json by default (bundled into the mod and used
by the HumanLook / HumanWalk controllers), and prints a readable report of what it measured.

Camera: raw mouse counts (g=1, i.e. mouse grabbed) are converted to degrees and segmented into
"movements" (bursts separated by >60 ms of stillness). For each movement we measure amplitude,
duration, peak velocity and where the peak falls, and split movements into a primary submovement
plus corrections. That yields the main-sequence fits (duration and peak speed vs amplitude), the
undershoot ratio and correction timing.

Walking: from goto-style tasks ("goto rel dx=..") we know the goal, so for every tick we can measure
heading error, when the player chose to re-aim, how far ahead they jumped onto blocks, how they
used strafe taps, the pitch they held while walking and how early they let go of W.
"""
import argparse
import gzip
import json
import math
import os
import re
import sys

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_OUT = os.path.join(HERE, "..", "src", "main", "resources", "assets", "mimic", "human_model.json")

PASSABLE = re.compile(r"air|short_grass|tall_grass|fern|flower|dandelion|poppy|orchid|allium|tulip|daisy|cornflower|lily_of|"
                      r"torch|snow$|dead_bush|sapling|vine|rail|button|lever|pressure_plate|carpet|sugar_cane|seagrass|kelp|"
                      r"water|bush|mushroom|leaf_litter|wildflowers|firefly|petals|sign")


def load(path):
    out = []
    try:
        with gzip.open(path, "rt", encoding="utf-8") as f:
            for line in f:
                if line.strip():
                    out.append(json.loads(line))
    except (EOFError, gzip.BadGzipFile, json.JSONDecodeError):
        pass
    return out


def deg_per_count(sens):
    f = sens * 0.6 + 0.2
    return f * f * f * 8.0 * 0.15


def wrap(a):
    return (a + 180.0) % 360.0 - 180.0


def pct(a, q):
    return float(np.percentile(a, q)) if len(a) else float("nan")


# ------------------------------------------------------------------ camera

def mouse_movements(recs, k, gap_ms=60.0):
    """Segments grabbed-mouse counts into movements. Returns list of (t[], yaw_deg_cum[], pitch_deg_cum[])."""
    mm = [r for r in recs if r["type"] == "mmove" and r.get("g") == 1]
    segs, cur = [], []
    last_t = None
    for r in mm:
        if last_t is not None and r["t"] - last_t > gap_ms and cur:
            segs.append(cur)
            cur = []
        cur.append(r)
        last_t = r["t"]
    if cur:
        segs.append(cur)
    out = []
    for s in segs:
        t = np.array([r["t"] for r in s])
        dx = np.array([r["dx"] for r in s]) * k
        dy = np.array([r["dy"] for r in s]) * k
        out.append((t, np.cumsum(dx), np.cumsum(dy)))
    return out


def velocity_profile(t, yaw, pitch, bin_ms=8.0):
    """Speed (deg/s) on a fixed time grid from cumulative angle samples."""
    t0, t1 = t[0], t[-1]
    if t1 - t0 < bin_ms * 2:
        return None, None
    grid = np.arange(t0, t1 + bin_ms, bin_ms)
    ang = np.hypot(np.interp(grid, t, yaw), np.interp(grid, t, pitch))
    # path length rather than displacement, so curved/reversing moves still register speed
    py = np.interp(grid, t, yaw)
    pp = np.interp(grid, t, pitch)
    step = np.hypot(np.diff(py), np.diff(pp))
    speed = step / (bin_ms / 1000.0)
    # light smoothing (3-bin moving average) -- one count is 0.15 deg so raw bins are lumpy
    if len(speed) >= 3:
        speed = np.convolve(speed, np.ones(3) / 3, mode="same")
    return grid[:-1] - t0, speed


def split_submovements(time, speed, frac=0.15):
    """Splits a speed trace at valleys that drop below frac*local peak. Returns list of (i0, i1)."""
    if speed is None or len(speed) < 3:
        return []
    peak = speed.max()
    if peak <= 0:
        return []
    subs, start, in_move = [], 0, False
    for i, v in enumerate(speed):
        if not in_move and v > frac * peak:
            in_move, start = True, i
        elif in_move and v < frac * peak:
            subs.append((start, i))
            in_move = False
    if in_move:
        subs.append((start, len(speed)))
    return subs


def analyze_camera(episodes):
    amps, durs, peaks, tpeak, curv, ratio_pitch = [], [], [], [], [], []
    gains, corr_delay, corr_counts = [], [], []
    profiles = []
    idle_gaps = []
    for recs, k in episodes:
        movs = mouse_movements(recs, k)
        for a, b in zip(movs, movs[1:]):
            idle_gaps.append(b[0][0] - a[0][-1])
        for t, yaw, pitch in movs:
            A = math.hypot(yaw[-1], pitch[-1])
            D = t[-1] - t[0]
            if A < 0.6 or D < 16:
                continue
            time, speed = velocity_profile(t, yaw, pitch)
            if speed is None:
                continue
            ip = int(np.argmax(speed))
            amps.append(A)
            durs.append(D)
            peaks.append(float(speed.max()))
            tpeak.append(time[ip] / max(D, 1e-6))
            ratio_pitch.append(abs(pitch[-1]) / max(A, 1e-6))
            # curvature: max perpendicular distance from the straight start->end chord, over amplitude
            ex, ey = yaw[-1] / A, pitch[-1] / A
            perp = np.abs(yaw * ey - pitch * ex)
            curv.append(float(perp.max()) / A)
            subs = split_submovements(time, speed)
            corr_counts.append(max(0, len(subs) - 1))
            if len(subs) >= 1 and A >= 5:
                i0, i1 = subs[0]
                ti = time[min(i1, len(time) - 1)] + t[0]
                ycut = np.interp(ti, t, yaw)
                pcut = np.interp(ti, t, pitch)
                primary = (ycut * yaw[-1] + pcut * pitch[-1]) / A  # projection on the final direction
                gains.append(primary / A)
                if len(subs) >= 2:
                    corr_delay.append(time[subs[1][0]] - time[subs[0][1] - 1])
            if A >= 5 and len(time) >= 6:
                tt = np.linspace(0, 1, 21)
                profiles.append(np.interp(tt, time / time[-1], speed / speed.max()))

    amps, durs, peaks = np.array(amps), np.array(durs), np.array(peaks)
    res = {"n": int(len(amps))}
    if len(amps) < 10:
        return res
    # duration = a + b*ln(1+A)   (Fitts-like main sequence)
    X = np.vstack([np.ones_like(amps), np.log1p(amps)]).T
    (da, db), *_ = np.linalg.lstsq(X, durs, rcond=None)
    dur_resid = durs - X @ np.array([da, db])
    # peak = c * A^p
    Xp = np.vstack([np.ones_like(amps), np.log(amps)]).T
    (lc, pp), *_ = np.linalg.lstsq(Xp, np.log(peaks), rcond=None)
    res.update({
        "durationMs": {"a": float(da), "b": float(db), "residStdMs": float(np.std(dur_resid)), "form": "a + b*ln(1+A_deg)"},
        "peakSpeed": {"c": float(math.exp(lc)), "p": float(pp), "form": "c * A_deg^p (deg/s)"},
        "timeToPeakFrac": {"mean": float(np.mean(tpeak)), "std": float(np.std(tpeak))},
        "curvature": {"mean": float(np.mean(curv)), "std": float(np.std(curv))},
        "primaryGain": {"mean": float(np.mean(gains)) if gains else 0.92, "std": float(np.std(gains)) if gains else 0.06, "n": len(gains)},
        "correctionDelayMs": {"mean": float(np.mean(corr_delay)) if corr_delay else 120.0, "std": float(np.std(corr_delay)) if corr_delay else 40.0, "n": len(corr_delay)},
        "correctionsPerMove": float(np.mean(corr_counts)),
        "amplitudeDeg": {"p10": pct(amps, 10), "p50": pct(amps, 50), "p90": pct(amps, 90)},
        "idleGapMs": {"p10": pct(idle_gaps, 10), "p50": pct(idle_gaps, 50), "p90": pct(idle_gaps, 90)},
        "pitchShare": float(np.mean(ratio_pitch)),
    })
    if profiles:
        res["speedProfile"] = [round(float(v), 3) for v in np.mean(profiles, axis=0)]
    return res


# ------------------------------------------------------------------ walking

GOTO = re.compile(r"goto rel (d[xz])=(-?\d+)")


def analyze_walking(episodes):
    head_err, corr_trigger, walk_pitch, walk_pitch_std = [], [], [], []
    strafe_taps, strafe_ms, walk_secs = 0, [], 0.0
    stop_lead, final_err, jump_dist, jumps_total = [], [], [], 0
    w_gaps, sprint_frac = [], []
    for recs, k in episodes:
        h = recs[0]
        m = GOTO.search(h["task"]["cmd"]) if h["type"] == "header" else None
        ticks = [r for r in recs if r["type"] == "tick"]
        if not m or len(ticks) < 40:
            continue
        axis, dist = m.group(1), int(m.group(2))
        moving = [i for i, r in enumerate(ticks) if r["in"] & 1]
        if not moving:
            continue
        # Players walk "20 north" by eye, not to an exact block, so the real intent is where they stopped.
        end = ticks[moving[-1]]["pos"]
        goal = [end[0], end[2]]
        pitches = []
        prev_in = 0
        a_on = None
        last_w_off = None
        grids = {r["tick"]: r for r in recs if r["type"] == "grid"}
        last_grid = None
        movs = mouse_movements(recs, k)
        mov_starts = [mv[0][0] for mv in movs if math.hypot(mv[1][-1], mv[2][-1]) > 1.0]
        for i, r in enumerate(ticks):
            if r["tick"] in grids:
                last_grid = grids[r["tick"]]
            x, z = r["pos"][0], r["pos"][2]
            bearing = math.degrees(math.atan2(-(goal[0] - x), goal[1] - z))  # MC yaw convention
            d_goal = math.hypot(goal[0] - x, goal[1] - z)
            inp = r["in"]
            if inp & 1:
                walk_secs += 0.05
                if d_goal > 4:
                    head_err.append(wrap(r["yaw"] - bearing))
                pitches.append(r["pitch"])
                sprint_frac.append(1 if r["st"] & 1 else 0)
            # strafe taps
            side = inp & 12
            if side and not (prev_in & 12):
                a_on = r["t"]
                strafe_taps += 1
            if not side and (prev_in & 12) and a_on is not None:
                strafe_ms.append(r["t"] - a_on)
            # W release/re-press gaps
            if (prev_in & 1) and not (inp & 1):
                last_w_off = (r["t"], d_goal)
            if not (prev_in & 1) and (inp & 1) and last_w_off:
                w_gaps.append(r["t"] - last_w_off[0])
            # jumps onto blocks: distance to the first solid block ahead at feet level
            if (inp & 16) and not (prev_in & 16):
                jumps_total += 1
                if last_grid:
                    dd = dist_to_obstacle(last_grid, r)
                    if dd is not None:
                        jump_dist.append(dd)
            prev_in = inp
        # re-aim triggers: heading error at the moment a >1 deg camera movement starts while walking
        for ts in mov_starts:
            r = nearest_tick(ticks, ts)
            if r and r["in"] & 1:
                x, z = r["pos"][0], r["pos"][2]
                if math.hypot(goal[0] - x, goal[1] - z) > 4:
                    bearing = math.degrees(math.atan2(-(goal[0] - x), goal[1] - z))
                    corr_trigger.append(abs(wrap(r["yaw"] - bearing)))
        # glide after the last W release: distance from release point to the final resting point
        rel = ticks[moving[-1]]
        rest = ticks[min(len(ticks) - 1, moving[-1] + 20)]
        stop_lead.append(math.hypot(rest["pos"][0] - rel["pos"][0], rest["pos"][2] - rel["pos"][2]))
        # path straightness: travelled distance / straight-line distance
        sx, sz = ticks[moving[0]]["pos"][0], ticks[moving[0]]["pos"][2]
        trav = sum(math.hypot(ticks[i + 1]["pos"][0] - ticks[i]["pos"][0], ticks[i + 1]["pos"][2] - ticks[i]["pos"][2])
                   for i in range(moving[0], moving[-1]))
        final_err.append(trav / max(1e-6, math.hypot(goal[0] - sx, goal[1] - sz)))
        if pitches:
            walk_pitch.append(float(np.mean(pitches)))
            walk_pitch_std.append(float(np.std(pitches)))

    res = {"walkSeconds": round(walk_secs, 1)}
    if not head_err:
        return res
    he = np.abs(np.array(head_err))
    res.update({
        "headingErrorDeg": {"p50": pct(he, 50), "p90": pct(he, 90), "mean": float(np.mean(he))},
        "reaimTriggerDeg": {"p25": pct(corr_trigger, 25), "p50": pct(corr_trigger, 50), "p75": pct(corr_trigger, 75), "n": len(corr_trigger)},
        "walkPitchDeg": {"mean": float(np.mean(walk_pitch)), "std": float(np.mean(walk_pitch_std))},
        "strafeTapsPerSec": strafe_taps / max(walk_secs, 1e-6),
        "strafeTapMs": {"p50": pct(strafe_ms, 50), "p90": pct(strafe_ms, 90)},
        "wGapMs": {"p50": pct(w_gaps, 50), "n": len(w_gaps)},
        "glideAfterReleaseBlocks": {"mean": float(np.mean(stop_lead)), "std": float(np.std(stop_lead))} if stop_lead else None,
        "pathStraightness": {"mean": float(np.mean(final_err)), "max": float(np.max(final_err))},
        "jumpLeadBlocks": {"mean": float(np.mean(jump_dist)), "std": float(np.std(jump_dist)), "n": len(jump_dist)} if jump_dist else None,
        "jumpsPerSec": jumps_total / max(walk_secs, 1e-6),
        "sprintFrac": float(np.mean(sprint_frac)) if sprint_frac else 0.0,
    })
    return res


def nearest_tick(ticks, t):
    lo, hi = 0, len(ticks) - 1
    while lo < hi:
        mid = (lo + hi) // 2
        if ticks[mid]["t"] < t:
            lo = mid + 1
        else:
            hi = mid
    return ticks[lo] if ticks else None


def dist_to_obstacle(grid, tick):
    """Horizontal distance from the player to the first non-passable block at feet level along their velocity."""
    vx, vz = tick["vel"][0], tick["vel"][2]
    sp = math.hypot(vx, vz)
    if sp < 0.02:
        return None
    vx, vz = vx / sp, vz / sp
    ox, oy, oz = grid["origin"]
    pal, cells = grid["palette"], grid["cells"]
    px, pz = tick["pos"][0], tick["pos"][2]
    for step in np.arange(0.1, 4.0, 0.1):
        bx, bz = math.floor(px + vx * step), math.floor(pz + vz * step)
        dx, dz = bx - ox, bz - oz
        if abs(dx) > 4 or abs(dz) > 4:
            return None
        dy = math.floor(tick["pos"][1]) - oy
        if not -2 <= dy <= 3:
            return None
        idx = (dy + 2) * 81 + (dz + 4) * 9 + (dx + 4)
        name = pal[cells[idx]]
        if not PASSABLE.search(name):
            return float(step)
    return None


# ------------------------------------------------------------------ templates (motion matching)

def extract_templates(episodes, gap_ms=60.0):
    """Every recorded camera movement, as relative (dt_ms, dyaw_deg, dpitch_deg) events, tagged with
    whether W was held (walking glance/re-aim) or not (standing look). Played back by HumanLook after
    rotating/scaling onto the requested rotation."""
    out = []
    for recs, k in episodes:
        ticks = [r for r in recs if r["type"] == "tick"]
        for t, yaw, pitch in mouse_movements(recs, k, gap_ms):
            A = math.hypot(yaw[-1], pitch[-1])
            if A < 0.3 or len(t) < 3 or t[-1] - t[0] > 2500:
                continue
            r = nearest_tick(ticks, t[0])
            walking = bool(r and r["in"] & 1)
            dyaw = np.diff(np.concatenate([[0.0], yaw]))
            dpit = np.diff(np.concatenate([[0.0], pitch]))
            ev = []
            for i in range(len(t)):
                ev.append([round(float(t[i] - t[0]), 1), round(float(dyaw[i]), 3), round(float(dpit[i]), 3)])
            out.append({"a": round(A, 3), "dir": round(math.degrees(math.atan2(pitch[-1], yaw[-1])), 1),
                        "ms": round(float(t[-1] - t[0]), 1), "walk": walking, "ev": ev})
    out.sort(key=lambda m: m["a"])
    return out


# ------------------------------------------------------------------ main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("episodes")
    ap.add_argument("--out", default=DEFAULT_OUT)
    args = ap.parse_args()
    files = sorted(os.path.join(args.episodes, f) for f in os.listdir(args.episodes) if f.endswith(".jsonl.gz") and "_discard" not in f)
    episodes = []
    for f in files:
        recs = load(f)
        if not recs or recs[0]["type"] != "header":
            continue
        k = deg_per_count(recs[0]["options"]["sensitivity"])
        episodes.append((recs, k))
    print(f"{len(episodes)} episodes")
    cam = analyze_camera(episodes)
    walk = analyze_walking(episodes)
    model = {"version": 1, "source": {"episodes": len(episodes)}, "look": cam, "walk": walk}
    print(json.dumps(model, indent=2))
    with open(args.out, "w", encoding="utf-8") as fh:
        json.dump(model, fh, indent=2)
    print("wrote", os.path.normpath(args.out))
    tpl = extract_templates(episodes)
    tpl_out = os.path.join(os.path.dirname(args.out), "look_templates.json")
    with open(tpl_out, "w", encoding="utf-8") as fh:
        json.dump(tpl, fh, separators=(",", ":"))
    walk_n = sum(1 for m in tpl if m["walk"])
    print(f"wrote {len(tpl)} look templates ({walk_n} while walking) -> {os.path.normpath(tpl_out)} ({os.path.getsize(tpl_out)//1024} KB)")


if __name__ == "__main__":
    sys.exit(main())
