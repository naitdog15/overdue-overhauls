package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Effective (final) physics parameters for a train this tick.
 * <p>
 * Computed from: {@link TrainPhysicsState} (aggregated cart data)
 *   × {@link TrainPhysicsProfile} (defaults)
 *   × {@link TrainPhysicsModifiers} (per-train overrides)
 *   × global config safety clamps.
 * <p>
 * This is the SINGLE SOURCE OF TRUTH for any speed/accel/resistance
 * value used by the physics pipeline.  All systems must read from here.
 */
public final class TrainPhysicsParams {
    private static final Logger LOGGER = LoggerFactory.getLogger("OO_PhysicsParams");
    /** "profileId:field" keys whose sanity-clamp warning has already been logged. */
    private static final java.util.Set<String> WARNED_CLAMPS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    // ── Speed / acceleration governance ────────────────────────────────
    private final double vCapBaseBps;
    private final double vCapPoweredBps;
    private final double vCapBaseBpt;       // convenience: vCapBaseBps / 20
    private final double vCapPoweredBpt;    // convenience: vCapPoweredBps / 20
    private final double aCapUpBps2;
    private final double aCapDownBps2;
    private final double jerkCapBps3;
    private final double gamma;

    // ── Tick-rate convenience (derived — single conversion site) ─────────
    private final double aCapUpBpt2;        // aCapUpBps2  / 400
    private final double aCapDownBpt2;      // aCapDownBps2 / 400
    private final double jerkCapBpt3;       // jerkCapBps3 / 8000

    // ── Resistance ─────────────────────────────────────────────────────
    private final double c0;
    private final double c1;
    private final double c2;
    private final double curveK;
    private final double resistanceMultiplier;
    private final double gradeMultiplier;

    // ── Traction ───────────────────────────────────────────────────────
    private final double tractionMultiplier;
    private final double maxPowerBps;
    private final double maxTractiveForce;
    private final double adhesionMu;

    // ── Braking ────────────────────────────────────────────────────────
    private final double brakeMultiplier;
    private final double brakeCoeff;

    // ── Couplers ───────────────────────────────────────────────────────
    private final double slack;
    private final double stiffnessK;
    private final double dampingC;
    private final double maxDraftForce;
    private final double maxBuffForce;

    // ── Safety ─────────────────────────────────────────────────────────
    private final double globalMaxCapBps;
    private final double globalMaxCapBpt;

    // ── Derived info from state ────────────────────────────────────────
    private final double totalMass;
    private final int cartCount;

    // ── Tension model (effective values; see Tension) ───────────────────
    private final Tension tension;

    private TrainPhysicsParams(
            double vCapBaseBps, double vCapPoweredBps,
            double aCapUpBps2, double aCapDownBps2,
            double jerkCapBps3, double gamma,
            double c0, double c1, double c2, double curveK,
            double resistanceMultiplier, double gradeMultiplier,
            double tractionMultiplier, double maxPowerBps,
            double maxTractiveForce, double adhesionMu,
            double brakeMultiplier, double brakeCoeff,
            double slack, double stiffnessK, double dampingC,
            double maxDraftForce, double maxBuffForce,
            double globalMaxCapBps,
            double totalMass, int cartCount, Tension tension) {
        this.vCapBaseBps         = vCapBaseBps;
        this.vCapPoweredBps      = vCapPoweredBps;
        this.vCapBaseBpt         = vCapBaseBps / 20.0;
        this.vCapPoweredBpt      = vCapPoweredBps / 20.0;
        this.aCapUpBps2          = aCapUpBps2;
        this.aCapDownBps2        = aCapDownBps2;
        this.jerkCapBps3         = jerkCapBps3;
        this.gamma               = gamma;
        // Tick-rate conversions — single canonical site
        this.aCapUpBpt2          = aCapUpBps2 / 400.0;   // b/s² → bpt²
        this.aCapDownBpt2        = aCapDownBps2 / 400.0;
        this.jerkCapBpt3         = jerkCapBps3 / 8000.0;  // b/s³ → bpt³
        this.c0                  = c0;
        this.c1                  = c1;
        this.c2                  = c2;
        this.curveK              = curveK;
        this.resistanceMultiplier = resistanceMultiplier;
        this.gradeMultiplier     = gradeMultiplier;
        this.tractionMultiplier  = tractionMultiplier;
        this.maxPowerBps         = maxPowerBps;
        this.maxTractiveForce    = maxTractiveForce;
        this.adhesionMu          = adhesionMu;
        this.brakeMultiplier     = brakeMultiplier;
        this.brakeCoeff          = brakeCoeff;
        this.slack               = slack;
        this.stiffnessK          = stiffnessK;
        this.dampingC            = dampingC;
        this.maxDraftForce       = maxDraftForce;
        this.maxBuffForce        = maxBuffForce;
        this.globalMaxCapBps     = globalMaxCapBps;
        this.globalMaxCapBpt     = globalMaxCapBps / 20.0;
        this.totalMass           = totalMass;
        this.cartCount           = cartCount;
        this.tension             = tension;
    }

    /**
     * Effective tension-model values for one train: config values multiplied by the profile/modifier
     * multipliers. Pull is mass x b/s^2, speeds are horizontal b/s. Read by {@link TrainTension}; the
     * solver never reads config.
     *
     * @param enginePull       per fueled engine, x tractionMultiplier
     * @param riderPull        rider-driven train without an engine, x tractionMultiplier
     * @param rolling          b/s^2 per mass, x resistance multipliers
     * @param airDrag          per cart per (b/s)^2, x resistance multipliers
     * @param gradeAccel       b/s^2 per mass on 45 degrees, x gradeMultiplier
     * @param draftLimit       couplerTearLimit
     * @param bufferLimit      bufferLimit
     */
    public record Tension(boolean enabled, double enginePull, boolean fuelDurationOnly,
                          double riderPull, double riderRatedSpeed,
                          double rolling, double airDrag, double gradeAccel,
                          double draftLimit, double bufferLimit, double railAssist,
                          double tearOverload, int tearTicks, double tearInstantRatio,
                          double strainWarn, boolean feedback,
                          double underwaterEngineMult, double boostedGradePenalty,
                          double lavaRatedBps) {}

    // ── Getters ────────────────────────────────────────────────────────

    public double vCapBaseBps()          { return vCapBaseBps; }
    public double vCapPoweredBps()       { return vCapPoweredBps; }
    public double vCapBaseBpt()          { return vCapBaseBpt; }
    public double vCapPoweredBpt()       { return vCapPoweredBpt; }
    public double aCapUpBps2()           { return aCapUpBps2; }
    public double aCapDownBps2()         { return aCapDownBps2; }
    public double jerkCapBps3()          { return jerkCapBps3; }
    public double gamma()                { return gamma; }
    public double aCapUpBpt2()           { return aCapUpBpt2; }
    public double aCapDownBpt2()         { return aCapDownBpt2; }
    public double jerkCapBpt3()          { return jerkCapBpt3; }
    public double c0()                   { return c0; }
    public double c1()                   { return c1; }
    public double c2()                   { return c2; }
    public double curveK()               { return curveK; }
    public double resistanceMultiplier() { return resistanceMultiplier; }
    public double gradeMultiplier()      { return gradeMultiplier; }
    public double tractionMultiplier()   { return tractionMultiplier; }
    public double maxPowerBps()          { return maxPowerBps; }
    public double maxTractiveForce()     { return maxTractiveForce; }
    public double adhesionMu()           { return adhesionMu; }
    public double brakeMultiplier()      { return brakeMultiplier; }
    public double brakeCoeff()           { return brakeCoeff; }
    public double slack()                { return slack; }
    public double stiffnessK()           { return stiffnessK; }
    public double dampingC()             { return dampingC; }
    public double maxDraftForce()        { return maxDraftForce; }
    public double maxBuffForce()         { return maxBuffForce; }
    public double globalMaxCapBps()      { return globalMaxCapBps; }
    public double globalMaxCapBpt()      { return globalMaxCapBpt; }
    public double totalMass()            { return totalMass; }
    public int cartCount()               { return cartCount; }
    /** Effective tension-model values (never null). */
    public Tension tension()             { return tension; }

    // ── Compute ────────────────────────────────────────────────────────

    /**
     * Compute effective parameters from profile + state + modifiers.
     *
     * @param profile   the base profile (never null)
     * @param state     aggregated train state (never null)
     * @param modifiers per-train overrides (may be null → defaults)
     */
    public static TrainPhysicsParams compute(TrainPhysicsProfile profile,
                                             TrainPhysicsState state,
                                             TrainPhysicsModifiers modifiers) {
        double maxCap = profile.globalMaxCapBps();

        // Speed caps: modifier override > profile default; then safety clamp
        double vCapBase = pick(modifiers != null ? modifiers.vCapBaseOverrideBps() : -1,
                               profile.vCapBaseBps());
        double vCapPowered = pick(modifiers != null ? modifiers.vCapPoweredOverrideBps() : -1,
                                   profile.vCapPoweredBps());

        // Sanity: clamp caps that exceed globalMaxCap and log a warning
        vCapBase    = sanityClamp(vCapBase, maxCap, profile.id(), "vCapBase");
        vCapPowered = sanityClamp(vCapPowered, maxCap, profile.id(), "vCapPowered");
        vCapBase    = clamp(vCapBase, 1.0, maxCap);
        vCapPowered = clamp(vCapPowered, vCapBase, maxCap);

        // Accel caps
        double aCapUp = pick(modifiers != null ? modifiers.aCapUpOverrideBps2() : -1,
                              profile.aCapUpBps2());
        double aCapDown = pick(modifiers != null ? modifiers.aCapDownOverrideBps2() : -1,
                                profile.aCapDownBps2());
        double jerkCap = pick(modifiers != null ? modifiers.jerkCapOverrideBps3() : -1,
                               profile.jerkCapBps3());
        aCapUp   = clamp(aCapUp, 0.1, 200.0);
        aCapDown = clamp(aCapDown, 0.1, 400.0);
        jerkCap  = Math.max(jerkCap, 0.0);

        double gamma = profile.gamma();

        // Grade (slope) multiplier — independent of rolling resistance
        double gradeMul = profile.gradeMultiplier();

        // Resistance: profile base × modifier multiplier
        double resistMul = modifiers != null ? modifiers.resistanceMultiplier() : 1.0;
        double c0 = profile.c0() * resistMul;
        double c1 = profile.c1() * resistMul;
        double c2 = profile.c2() * resistMul;
        double curveK = profile.curveK();
        double totalResistMul = profile.resistanceMultiplier() * resistMul;

        // Traction
        double tractMul = (modifiers != null ? modifiers.tractionMultiplier() : 1.0)
                         * profile.tractionMultiplier();
        double maxPower = profile.maxPowerBps() * tractMul;
        double maxForce = profile.maxTractiveForce() * tractMul;
        double adhesion = profile.adhesionMu();

        // Braking
        double brakeMul = (modifiers != null ? modifiers.brakeMultiplier() : 1.0)
                         * profile.brakeMultiplier();
        double brakeCoeff = state.brakeCoeff() * brakeMul;

        // Couplers: from state aggregation
        double slack        = state.minSlack();
        double stiffK       = state.avgStiffnessK();
        double dampC        = state.avgDampingC();
        double draftForce   = state.minMaxDraftForce();
        double buffForce    = state.minMaxBuffForce();

        TensionSettings ts = TrainPhysicsRegistry.tension();
        Tension tension = new Tension(
                ts.enabled(),
                ts.enginePull() * tractMul, ts.fuelDurationOnly(),
                ts.riderPull() * tractMul, ts.riderRatedSpeed(),
                ts.rollingResistance() * totalResistMul, ts.airDrag() * totalResistMul,
                ts.gradeAccel() * gradeMul,
                ts.couplerTearLimit(), ts.bufferLimit(), ts.poweredRailAssist(),
                ts.tearOverload(), ts.tearTicks(), ts.tearInstantRatio(),
                ts.strainWarn(), ts.feedback(),
                ts.underwaterEngineMult(), ts.boostedGradePenalty(), ts.lavaRatedBps());

        return new TrainPhysicsParams(
                vCapBase, vCapPowered,
                aCapUp, aCapDown, jerkCap, gamma,
                c0, c1, c2, curveK, totalResistMul, gradeMul,
                tractMul, maxPower, maxForce, adhesion,
                brakeMul, brakeCoeff,
                slack, stiffK, dampC, draftForce, buffForce,
                maxCap,
                state.totalMass(), state.cartCount(), tension
        );
    }

    /** Pick override if >= 0, else use profileDefault. */
    private static double pick(double override, double profileDefault) {
        return override >= 0 ? override : profileDefault;
    }

    /** Clamp to maxCap; logs a warning once per (profile id + field). */
    private static double sanityClamp(double value, double maxCap, String profileId, String name) {
        if (value > maxCap) {
            if (WARNED_CLAMPS.add(profileId + ":" + name)) {
                LOGGER.warn("[OO Physics] profile '{}' {} ({} bps) exceeds globalMaxCap ({} bps) — clamped",
                        profileId, name, String.format("%.1f", value), String.format("%.1f", maxCap));
            }
            return maxCap;
        }
        return value;
    }

    /** Forget which clamp warnings were logged (so a reload can warn again). */
    static void resetClampWarnings() {
        WARNED_CLAMPS.clear();
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(v, max));
    }
}
