package com.mimic.nav;

/**
 * How much risk the navigator accepts. Weights scale the risk terms added to path cost; the hard
 * limits remove moves outright.
 */
public enum RiskProfile {
    //            riskW  mobW  fallDmg  hpAfterFall  maxGap  gapFailDmg  sneakEdges  abortHp  threatR  swimDown
    SAFE(         3.0,   3.0,  0,       20,          1,      0,          true,       10,      1.5,     false),
    NORMAL(       1.0,   1.5,  4,       8,           2,      4,          false,      4,       1.0,     true),
    BOLD(         0.35,  0.6,  99,      3,           3,      99,         false,      0,       0.7,     true);

    /** Multiplier on static terrain risk (lava nearby, cliff edges, darkness...). */
    public final double riskWeight;
    /** Multiplier on the hostile-mob avoidance field. */
    public final double mobWeight;
    /** Most fall damage (half-hearts) a planned drop may cost. */
    public final double maxFallDamage;
    /** Health that must remain after a planned drop. */
    public final double minHpAfterFall;
    /** Widest gap (blocks) it will jump across; 0 = never. */
    public final int maxGap;
    /** Most damage a missed jump may cost; lava or void under a gap always rules it out. */
    public final double maxGapFailDamage;
    /** Hold sneak next to big drops. */
    public final boolean sneakOnEdges;
    /** Stop if health falls to this or below while navigating (0 = never). */
    public final double abortHp;
    /** Multiplier on how far it keeps away from hostile mobs. */
    public final double threatRadius;
    /** Allow diving down through water. */
    public final boolean swimDown;

    RiskProfile(double riskWeight, double mobWeight, double maxFallDamage, double minHpAfterFall, int maxGap,
                double maxGapFailDamage, boolean sneakOnEdges, double abortHp, double threatRadius, boolean swimDown) {
        this.riskWeight = riskWeight;
        this.mobWeight = mobWeight;
        this.maxFallDamage = maxFallDamage;
        this.minHpAfterFall = minHpAfterFall;
        this.maxGap = maxGap;
        this.maxGapFailDamage = maxGapFailDamage;
        this.sneakOnEdges = sneakOnEdges;
        this.abortHp = abortHp;
        this.threatRadius = threatRadius;
        this.swimDown = swimDown;
    }

    public static RiskProfile parse(String s) {
        for (RiskProfile p : values()) if (p.name().equalsIgnoreCase(s)) return p;
        return null;
    }
}
