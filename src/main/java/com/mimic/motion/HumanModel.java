package com.mimic.motion;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Parameters fitted from the player's own recordings by tools/analyze_motion.py, plus the library of
 * recorded camera movements used for motion matching. Bundled defaults live in the jar
 * (assets/mimic/human_model.json, look_templates.json); a copy in config/mimic/ overrides them, so
 * re-running the analysis on more data doesn't need a rebuild.
 */
public final class HumanModel {

    /** One recorded camera movement. ev[i] = {dt_ms, dyaw_deg, dpitch_deg}, dt relative to start. */
    public static final class Template {
        public double a;      // amplitude, degrees
        public double dir;    // direction atan2(pitch, yaw), degrees
        public double ms;     // duration
        public boolean walk;  // recorded while holding W
        public double[][] ev;
    }

    public static final Random RNG = new Random();
    private static final Gson GSON = new Gson();
    private static HumanModel instance;

    // ---- look (camera)
    public double durA = -28, durB = 133;              // ms = durA + durB*ln(1+A)
    public double gainMean = 0.85, gainStd = 0.08;     // fraction of the remaining error a parametric primary move covers
    public double corrDelayMean = 90, corrDelayStd = 40;
    public double curvMean = 0.10, curvStd = 0.10;
    public double tPeakMean = 0.435, tPeakStd = 0.15;
    public double idleGapP10 = 70, idleGapP50 = 173, idleGapP90 = 740;

    // ---- walk
    public double reaimP25 = 4.4, reaimP50 = 12.5, reaimP75 = 26.3;
    public double walkPitchMean = 13.7, walkPitchStd = 6.0;
    public double strafeTapsPerSec = 0.5, strafeTapMsP50 = 200, strafeTapMsP90 = 430;
    public double glideBlocks = 0.41;
    public double jumpLeadMean = 1.03, jumpLeadStd = 0.42;
    public double wGapMsP50 = 350;

    public List<Template> templates = new ArrayList<>();
    public List<Template> walkTemplates = new ArrayList<>();
    public List<Template> standTemplates = new ArrayList<>();

    private HumanModel() {}

    public static synchronized HumanModel get() {
        if (instance == null) instance = load();
        return instance;
    }

    public static synchronized void reload() {
        instance = load();
    }

    private static HumanModel load() {
        HumanModel m = new HumanModel();
        try (Reader r = open("human_model.json")) {
            if (r != null) m.apply(GSON.fromJson(r, JsonObject.class));
        } catch (Exception e) {
            System.err.println("[mimic] failed to load human_model.json, using defaults: " + e);
        }
        try (Reader r = open("look_templates.json")) {
            if (r != null) {
                List<Template> list = GSON.fromJson(r, new TypeToken<List<Template>>() {}.getType());
                if (list != null) m.templates = list;
            }
        } catch (Exception e) {
            System.err.println("[mimic] failed to load look_templates.json: " + e);
        }
        m.templates.removeIf(t -> t == null || t.ev == null || t.ev.length < 2 || t.a <= 0);
        m.templates.sort((x, y) -> Double.compare(x.a, y.a));
        for (Template t : m.templates) (t.walk ? m.walkTemplates : m.standTemplates).add(t);
        System.out.println("[mimic] human model: " + m.templates.size() + " look templates");
        return m;
    }

    private static Reader open(String name) throws Exception {
        Path override = FabricLoader.getInstance().getConfigDir().resolve("mimic").resolve(name);
        if (Files.exists(override)) return Files.newBufferedReader(override);
        InputStream in = HumanModel.class.getResourceAsStream("/assets/mimic/" + name);
        return in == null ? null : new InputStreamReader(in, StandardCharsets.UTF_8);
    }

    private void apply(JsonObject o) {
        JsonObject look = obj(o, "look"), walk = obj(o, "walk");
        if (look != null) {
            JsonObject d = obj(look, "durationMs");
            if (d != null) { durA = num(d, "a", durA); durB = num(d, "b", durB); }
            JsonObject g = obj(look, "primaryGain");
            // Measured gains are noisy with little data; keep them in a plausible human range.
            if (g != null) { gainMean = clamp(num(g, "mean", gainMean), 0.70, 0.95); gainStd = clamp(num(g, "std", gainStd), 0.03, 0.12); }
            JsonObject c = obj(look, "correctionDelayMs");
            if (c != null) { corrDelayMean = clamp(num(c, "mean", corrDelayMean), 40, 250); corrDelayStd = clamp(num(c, "std", corrDelayStd), 10, 120); }
            JsonObject cv = obj(look, "curvature");
            if (cv != null) { curvMean = clamp(num(cv, "mean", curvMean), 0, 0.3); curvStd = clamp(num(cv, "std", curvStd), 0, 0.3); }
            JsonObject tp = obj(look, "timeToPeakFrac");
            if (tp != null) { tPeakMean = clamp(num(tp, "mean", tPeakMean), 0.2, 0.7); tPeakStd = clamp(num(tp, "std", tPeakStd), 0.02, 0.2); }
            JsonObject ig = obj(look, "idleGapMs");
            if (ig != null) { idleGapP10 = num(ig, "p10", idleGapP10); idleGapP50 = num(ig, "p50", idleGapP50); idleGapP90 = num(ig, "p90", idleGapP90); }
        }
        if (walk != null) {
            JsonObject r = obj(walk, "reaimTriggerDeg");
            if (r != null) { reaimP25 = num(r, "p25", reaimP25); reaimP50 = num(r, "p50", reaimP50); reaimP75 = num(r, "p75", reaimP75); }
            JsonObject p = obj(walk, "walkPitchDeg");
            if (p != null) { walkPitchMean = num(p, "mean", walkPitchMean); walkPitchStd = clamp(num(p, "std", walkPitchStd), 1, 8); }
            strafeTapsPerSec = num(walk, "strafeTapsPerSec", strafeTapsPerSec);
            JsonObject st = obj(walk, "strafeTapMs");
            if (st != null) { strafeTapMsP50 = num(st, "p50", strafeTapMsP50); strafeTapMsP90 = num(st, "p90", strafeTapMsP90); }
            JsonObject gl = obj(walk, "glideAfterReleaseBlocks");
            if (gl != null) glideBlocks = num(gl, "mean", glideBlocks);
            JsonObject j = obj(walk, "jumpLeadBlocks");
            if (j != null) { jumpLeadMean = num(j, "mean", jumpLeadMean); jumpLeadStd = num(j, "std", jumpLeadStd); }
            JsonObject wg = obj(walk, "wGapMs");
            if (wg != null) wGapMsP50 = num(wg, "p50", wGapMsP50);
        }
    }

    // ---------------------------------------------------------------- sampling helpers

    public static double gauss(double mean, double std) {
        return mean + RNG.nextGaussian() * std;
    }

    /** Lognormal through a median and a 90th percentile -- right-skewed like reaction/hold times. */
    public static double lognormal(double p50, double p90) {
        double mu = Math.log(Math.max(1e-6, p50));
        double sigma = Math.max(0.05, (Math.log(Math.max(p90, p50 * 1.01)) - mu) / 1.2816);
        return Math.exp(mu + RNG.nextGaussian() * sigma);
    }

    /** Lognormal through the interquartile range. */
    public static double lognormalIqr(double p25, double p50, double p75) {
        double mu = Math.log(Math.max(1e-6, p50));
        double sigma = Math.max(0.05, (Math.log(Math.max(p75, p50 * 1.01)) - Math.log(Math.max(1e-6, p25))) / (2 * 0.6745));
        return Math.exp(mu + RNG.nextGaussian() * sigma);
    }

    public static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    public double durationMs(double ampDeg) {
        return Math.max(40, durA + durB * Math.log1p(ampDeg));
    }

    private static JsonObject obj(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static double num(JsonObject o, String k, double def) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : def;
    }
}
