package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import net.minecraft.nbt.CompoundTag;

/**
 * Per-train mutable overrides / multipliers that persists in NBT.
 * Stored on the lead cart alongside the profileId.
 * <p>
 * Multiplier fields default to 1.0 (no change).
 * Override fields default to -1.0 (unused — profile value is kept).
 */
public final class TrainPhysicsModifiers {

    // Multipliers (applied on top of profile defaults)
    private double tractionMultiplier    = 1.0;
    private double resistanceMultiplier  = 1.0;
    private double brakeMultiplier       = 1.0;

    // Direct overrides (-1 = not set, use profile)
    private double vCapBaseOverrideBps   = -1.0;
    private double vCapPoweredOverrideBps = -1.0;
    private double aCapUpOverrideBps2    = -1.0;
    private double aCapDownOverrideBps2  = -1.0;
    private double jerkCapOverrideBps3   = -1.0;

    public TrainPhysicsModifiers() {}

    // ── Getters ────────────────────────────────────────────────────────

    public double tractionMultiplier()       { return tractionMultiplier; }
    public double resistanceMultiplier()     { return resistanceMultiplier; }
    public double brakeMultiplier()          { return brakeMultiplier; }
    public double vCapBaseOverrideBps()      { return vCapBaseOverrideBps; }
    public double vCapPoweredOverrideBps()   { return vCapPoweredOverrideBps; }
    public double aCapUpOverrideBps2()       { return aCapUpOverrideBps2; }
    public double aCapDownOverrideBps2()     { return aCapDownOverrideBps2; }
    public double jerkCapOverrideBps3()      { return jerkCapOverrideBps3; }

    // ── Setters ────────────────────────────────────────────────────────

    public void setTractionMultiplier(double v)       { this.tractionMultiplier = v; }
    public void setResistanceMultiplier(double v)     { this.resistanceMultiplier = v; }
    public void setBrakeMultiplier(double v)          { this.brakeMultiplier = v; }
    public void setVCapBaseOverrideBps(double v)      { this.vCapBaseOverrideBps = v; }
    public void setVCapPoweredOverrideBps(double v)   { this.vCapPoweredOverrideBps = v; }
    public void setACapUpOverrideBps2(double v)       { this.aCapUpOverrideBps2 = v; }
    public void setACapDownOverrideBps2(double v)     { this.aCapDownOverrideBps2 = v; }
    public void setJerkCapOverrideBps3(double v)      { this.jerkCapOverrideBps3 = v; }

    // ── NBT ────────────────────────────────────────────────────────────

    private static final String TAG_TRACTION_MUL  = "TractionMul";
    private static final String TAG_RESIST_MUL    = "ResistMul";
    private static final String TAG_BRAKE_MUL     = "BrakeMul";
    private static final String TAG_VCAP_BASE     = "VCapBase";
    private static final String TAG_VCAP_POWERED  = "VCapPowered";
    private static final String TAG_ACAP_UP       = "ACapUp";
    private static final String TAG_ACAP_DOWN     = "ACapDown";
    private static final String TAG_JERK_CAP      = "JerkCap";

    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        if (tractionMultiplier != 1.0)       tag.putDouble(TAG_TRACTION_MUL, tractionMultiplier);
        if (resistanceMultiplier != 1.0)     tag.putDouble(TAG_RESIST_MUL, resistanceMultiplier);
        if (brakeMultiplier != 1.0)          tag.putDouble(TAG_BRAKE_MUL, brakeMultiplier);
        if (vCapBaseOverrideBps >= 0)        tag.putDouble(TAG_VCAP_BASE, vCapBaseOverrideBps);
        if (vCapPoweredOverrideBps >= 0)     tag.putDouble(TAG_VCAP_POWERED, vCapPoweredOverrideBps);
        if (aCapUpOverrideBps2 >= 0)         tag.putDouble(TAG_ACAP_UP, aCapUpOverrideBps2);
        if (aCapDownOverrideBps2 >= 0)       tag.putDouble(TAG_ACAP_DOWN, aCapDownOverrideBps2);
        if (jerkCapOverrideBps3 >= 0)        tag.putDouble(TAG_JERK_CAP, jerkCapOverrideBps3);
        return tag;
    }

    /** Multiplier sanity range applied on load. */
    private static final double MUL_MIN = 0.0;
    private static final double MUL_MAX = 10.0;

    /** NaN/Infinite -> default 1.0, otherwise clamp to [0, 10]. */
    private static double sanitizeMultiplier(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 1.0;
        return Math.max(MUL_MIN, Math.min(v, MUL_MAX));
    }

    public static TrainPhysicsModifiers load(CompoundTag tag) {
        TrainPhysicsModifiers m = new TrainPhysicsModifiers();
        if (tag.contains(TAG_TRACTION_MUL))  m.tractionMultiplier    = sanitizeMultiplier(tag.getDouble(TAG_TRACTION_MUL));
        if (tag.contains(TAG_RESIST_MUL))    m.resistanceMultiplier  = sanitizeMultiplier(tag.getDouble(TAG_RESIST_MUL));
        if (tag.contains(TAG_BRAKE_MUL))     m.brakeMultiplier       = sanitizeMultiplier(tag.getDouble(TAG_BRAKE_MUL));
        if (tag.contains(TAG_VCAP_BASE))     m.vCapBaseOverrideBps   = tag.getDouble(TAG_VCAP_BASE);
        if (tag.contains(TAG_VCAP_POWERED))  m.vCapPoweredOverrideBps = tag.getDouble(TAG_VCAP_POWERED);
        if (tag.contains(TAG_ACAP_UP))       m.aCapUpOverrideBps2    = tag.getDouble(TAG_ACAP_UP);
        if (tag.contains(TAG_ACAP_DOWN))     m.aCapDownOverrideBps2  = tag.getDouble(TAG_ACAP_DOWN);
        if (tag.contains(TAG_JERK_CAP))      m.jerkCapOverrideBps3   = tag.getDouble(TAG_JERK_CAP);
        return m;
    }

    /** Returns true if all values are at defaults (nothing worth persisting). */
    public boolean isDefault() {
        return tractionMultiplier == 1.0
            && resistanceMultiplier == 1.0
            && brakeMultiplier == 1.0
            && vCapBaseOverrideBps < 0
            && vCapPoweredOverrideBps < 0
            && aCapUpOverrideBps2 < 0
            && aCapDownOverrideBps2 < 0
            && jerkCapOverrideBps3 < 0;
    }
}
