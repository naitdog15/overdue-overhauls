package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

/**
 * Immutable profile of physics defaults for a train.
 * Profiles are loaded from the {@link TrainPhysicsRegistry} (built-in or JSON).
 * All speed values are in blocks/second; tick conversion happens in
 * {@link TrainPhysicsParams#compute}.
 * <p>
 * Tension model note: the force-style fields ({@code c0}, {@code c2}, {@code maxTractiveForce},
 * {@code maxDraftForce}, {@code maxBuffForce}) are filled from config for the default profile only. The tension
 * solver reads {@link TensionSettings} (via {@link TrainPhysicsParams#tension()}) and applies this profile's
 * {@code resistanceMultiplier}, {@code gradeMultiplier} and {@code tractionMultiplier}; raw JSON force fields
 * are ignored by it.
 */
public final class TrainPhysicsProfile {

    private final String id;

    // ── Speed / acceleration governance ────────────────────────────────
    private final double vCapBaseBps;       // base cruise cap (default 36)
    private final double vCapPoweredBps;    // powered-rail cap (default 48)
    private final double aCapUpBps2;        // max positive accel (b/s²)
    private final double aCapDownBps2;      // max negative accel (b/s²)
    private final double jerkCapBps3;       // jerk limit (b/s³), 0 = disabled
    private final double gamma;             // headroom exponent near cap, 0 = linear

    // ── Resistance ─────────────────────────────────────────────────────
    private final double c0;                // constant drag term
    private final double c1;                // linear drag coefficient
    private final double c2;                // quadratic (aero) drag coefficient
    private final double curveK;            // curve resistance factor (0 = no curve penalty)
    private final double resistanceMultiplier; // overall resistance scaler
    private final double gradeMultiplier;       // slope/gravity force scaler (1.0 = neutral)

    // ── Traction ───────────────────────────────────────────────────────
    private final double tractionMultiplier;
    private final double maxPowerBps;       // engine power in b/s equivalent
    private final double maxTractiveForce;  // N-equivalent torque cap
    private final double adhesionMu;        // wheel/rail adhesion coefficient

    // ── Braking ────────────────────────────────────────────────────────
    private final double brakeMultiplier;
    private final double brakeCoeff;        // base brake coefficient

    // ── Couplers ───────────────────────────────────────────────────────
    private final double slack;             // coupler slack in blocks
    private final double stiffnessK;        // spring stiffness
    private final double dampingC;          // spring damping
    private final double maxDraftForce;     // max pull force before break
    private final double maxBuffForce;      // max push force before break

    // ── Safety ─────────────────────────────────────────────────────────
    private final double globalMaxCapBps;   // absolute ceiling (e.g. 64)

    /** Hard ceiling for any speed cap (the SpeedLimitService failsafe, 64 b/s). */
    private static final double HARD_CAP_BPS = 64.0;

    private static double clampCap(double v) {
        return Math.min(v, HARD_CAP_BPS);
    }

    private TrainPhysicsProfile(Builder b) {
        this.id                  = b.id;
        this.vCapBaseBps         = clampCap(b.vCapBaseBps);
        this.vCapPoweredBps      = clampCap(b.vCapPoweredBps);
        this.aCapUpBps2          = b.aCapUpBps2;
        this.aCapDownBps2        = b.aCapDownBps2;
        this.jerkCapBps3         = b.jerkCapBps3;
        this.gamma               = b.gamma;
        this.c0                  = b.c0;
        this.c1                  = b.c1;
        this.c2                  = b.c2;
        this.curveK              = b.curveK;
        this.resistanceMultiplier = b.resistanceMultiplier;
        this.gradeMultiplier     = b.gradeMultiplier;
        this.tractionMultiplier  = b.tractionMultiplier;
        this.maxPowerBps         = b.maxPowerBps;
        this.maxTractiveForce    = b.maxTractiveForce;
        this.adhesionMu          = b.adhesionMu;
        this.brakeMultiplier     = b.brakeMultiplier;
        this.brakeCoeff          = b.brakeCoeff;
        this.slack               = b.slack;
        this.stiffnessK          = b.stiffnessK;
        this.dampingC            = b.dampingC;
        this.maxDraftForce       = b.maxDraftForce;
        this.maxBuffForce        = b.maxBuffForce;
        this.globalMaxCapBps     = clampCap(b.globalMaxCapBps);
    }

    // ── Getters ────────────────────────────────────────────────────────

    public String id()                  { return id; }
    public double vCapBaseBps()         { return vCapBaseBps; }
    public double vCapPoweredBps()      { return vCapPoweredBps; }
    public double aCapUpBps2()          { return aCapUpBps2; }
    public double aCapDownBps2()        { return aCapDownBps2; }
    public double jerkCapBps3()         { return jerkCapBps3; }
    public double gamma()               { return gamma; }
    public double c0()                  { return c0; }
    public double c1()                  { return c1; }
    public double c2()                  { return c2; }
    public double curveK()              { return curveK; }
    public double resistanceMultiplier(){ return resistanceMultiplier; }
    public double gradeMultiplier()     { return gradeMultiplier; }
    public double tractionMultiplier()  { return tractionMultiplier; }
    public double maxPowerBps()         { return maxPowerBps; }
    public double maxTractiveForce()    { return maxTractiveForce; }
    public double adhesionMu()          { return adhesionMu; }
    public double brakeMultiplier()     { return brakeMultiplier; }
    public double brakeCoeff()          { return brakeCoeff; }
    public double slack()               { return slack; }
    public double stiffnessK()          { return stiffnessK; }
    public double dampingC()            { return dampingC; }
    public double maxDraftForce()       { return maxDraftForce; }
    public double maxBuffForce()        { return maxBuffForce; }
    public double globalMaxCapBps()     { return globalMaxCapBps; }

    // ── Builder ────────────────────────────────────────────────────────

    public static Builder builder(String id) { return new Builder(id); }

    public static final class Builder {
        private final String id;
        private double vCapBaseBps       = 36.0;
        private double vCapPoweredBps    = 48.0;
        private double aCapUpBps2        = 16.0;
        private double aCapDownBps2      = 32.0;
        private double jerkCapBps3       = 0.0;
        private double gamma             = 0.0;
        private double c0                = 0.0;
        private double c1                = 0.002;
        private double c2                = 0.0001;
        private double curveK            = 0.0;
        private double resistanceMultiplier = 1.0;
        private double gradeMultiplier    = 1.0;
        private double tractionMultiplier = 1.0;
        private double maxPowerBps       = 32.0;
        private double maxTractiveForce  = 100.0;
        private double adhesionMu        = 0.35;
        private double brakeMultiplier   = 1.0;
        private double brakeCoeff        = 1.0;
        private double slack             = 0.05;
        private double stiffnessK        = 80.0;
        private double dampingC          = 12.0;
        private double maxDraftForce     = 200.0;
        private double maxBuffForce      = 200.0;
        private double globalMaxCapBps   = 64.0;

        private Builder(String id) { this.id = id; }

        public Builder vCapBaseBps(double v)        { this.vCapBaseBps = v; return this; }
        public Builder vCapPoweredBps(double v)     { this.vCapPoweredBps = v; return this; }
        public Builder aCapUpBps2(double v)         { this.aCapUpBps2 = v; return this; }
        public Builder aCapDownBps2(double v)       { this.aCapDownBps2 = v; return this; }
        public Builder jerkCapBps3(double v)        { this.jerkCapBps3 = v; return this; }
        public Builder gamma(double v)              { this.gamma = v; return this; }
        public Builder c0(double v)                 { this.c0 = v; return this; }
        public Builder c1(double v)                 { this.c1 = v; return this; }
        public Builder c2(double v)                 { this.c2 = v; return this; }
        public Builder curveK(double v)             { this.curveK = v; return this; }
        public Builder resistanceMultiplier(double v){ this.resistanceMultiplier = v; return this; }
        public Builder gradeMultiplier(double v)     { this.gradeMultiplier = v; return this; }
        public Builder tractionMultiplier(double v) { this.tractionMultiplier = v; return this; }
        public Builder maxPowerBps(double v)        { this.maxPowerBps = v; return this; }
        public Builder maxTractiveForce(double v)   { this.maxTractiveForce = v; return this; }
        public Builder adhesionMu(double v)         { this.adhesionMu = v; return this; }
        public Builder brakeMultiplier(double v)    { this.brakeMultiplier = v; return this; }
        public Builder brakeCoeff(double v)         { this.brakeCoeff = v; return this; }
        public Builder slack(double v)              { this.slack = v; return this; }
        public Builder stiffnessK(double v)         { this.stiffnessK = v; return this; }
        public Builder dampingC(double v)           { this.dampingC = v; return this; }
        public Builder maxDraftForce(double v)      { this.maxDraftForce = v; return this; }
        public Builder maxBuffForce(double v)       { this.maxBuffForce = v; return this; }
        public Builder globalMaxCapBps(double v)    { this.globalMaxCapBps = v; return this; }

        public TrainPhysicsProfile build() { return new TrainPhysicsProfile(this); }
    }
}
