package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.CartMass;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainRoute;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Computed (transient) physical state aggregated from the actual carts
 * in a train.  Recomputed whenever links change or cargo shifts.
 * <p>
 * NOT persisted — derived entirely from cart state.
 */
public final class TrainPhysicsState {

    // ── Mass ───────────────────────────────────────────────────────────
    private final double totalMass;
    private final double drivenMass;

    // ── Traction / engines ─────────────────────────────────────────────
    private final double totalPower;
    private final int engineCount;

    // ── Braking ────────────────────────────────────────────────────────
    private final double brakeCoeff;        // mass-weighted average

    // ── Couplers (aggregated) ──────────────────────────────────────────
    private final double minSlack;
    private final double avgStiffnessK;
    private final double avgDampingC;
    private final double minMaxDraftForce;
    private final double minMaxBuffForce;

    // ── Derived ────────────────────────────────────────────────────────
    private final int cartCount;

    private TrainPhysicsState(double totalMass, double drivenMass,
                              double totalPower, int engineCount,
                              double brakeCoeff,
                              double minSlack, double avgStiffnessK,
                              double avgDampingC,
                              double minMaxDraftForce, double minMaxBuffForce,
                              int cartCount) {
        this.totalMass        = totalMass;
        this.drivenMass       = drivenMass;
        this.totalPower       = totalPower;
        this.engineCount      = engineCount;
        this.brakeCoeff       = brakeCoeff;
        this.minSlack         = minSlack;
        this.avgStiffnessK    = avgStiffnessK;
        this.avgDampingC      = avgDampingC;
        this.minMaxDraftForce = minMaxDraftForce;
        this.minMaxBuffForce  = minMaxBuffForce;
        this.cartCount        = cartCount;
    }

    // ── Getters ────────────────────────────────────────────────────────

    public double totalMass()         { return totalMass; }
    public double drivenMass()        { return drivenMass; }
    public double totalPower()        { return totalPower; }
    public int engineCount()          { return engineCount; }
    public double brakeCoeff()        { return brakeCoeff; }
    public double minSlack()          { return minSlack; }
    public double avgStiffnessK()     { return avgStiffnessK; }
    public double avgDampingC()       { return avgDampingC; }
    public double minMaxDraftForce()  { return minMaxDraftForce; }
    public double minMaxBuffForce()   { return minMaxBuffForce; }
    public int cartCount()            { return cartCount; }

    // ── Per-member snapshot (tension model only) ───────────────────────

    /**
     * One train member as the tension solver sees it, captured once per tick. Only built when
     * {@code minecartOverhaul.tension.enabled} is true.
     *
     * @param mass   {@link CartMass#getCartMass} (read once, includes cargo)
     * @param engine fueled Blast Furnace engine
     * @param vRated rated speed of that engine in horizontal b/s (0 for non-engines)
     * @param phi    grade in the cart's own direction of travel, -1..+1: +1 on a long climb, -1 descending, 0.5 on a
     *               1:2 staircase (weighted over the rail behind, under and ahead), 0 flat / not on a rail
     * @param rail   standing on an active powered rail
     */
    public record Member(AbstractMinecart cart, double mass, boolean engine, double vRated, double phi, boolean rail) {}

    /** Below this vertical tangent component a rail counts as flat (vanilla slopes are 0.707). */
    private static final double FLAT_TANGENT_Y = 1.0e-3;

    /** Builds the snapshot in link order. One CartMass read per member. */
    static Member[] snapshotMembers(List<AbstractMinecart> train, TensionSettings ts) {
        Member[] out = new Member[train.size()];
        for (int i = 0; i < out.length; i++) {
            AbstractMinecart cart = train.get(i);
            boolean engine = false;
            double vRated = 0.0;
            if (cart instanceof BlastFurnaceMinecartEntity bf && bf.isFueled()) {
                engine = true;
                vRated = TrainTension.engineRatedSpeed(bf, ts);
            }
            double phi = 0.0;
            TrainRoute.Segment seg = TrainRoute.at(cart);
            if (seg != null) phi = grade(cart, seg, TrainRoute.travelTangent(cart, seg));
            out[i] = new Member(cart, CartMass.getCartMass(cart), engine, vRated, phi,
                    SpeedLimitService.isOnActivePoweredRail(cart));
        }
        return out;
    }

    /** {@link #grade} taken toward the horizontal direction {@code forward}; 0 when the cart is not on a rail. */
    static double gradeToward(AbstractMinecart cart, Vec3 forward) {
        TrainRoute.Segment seg = TrainRoute.at(cart);
        if (seg == null) return 0.0;
        Vec3 t = seg.tangent();
        return grade(cart, seg, t.x * forward.x + t.z * forward.z < 0.0 ? t.scale(-1.0) : t);
    }

    /** Grade over the cart's neighbourhood: 1/4 the rail behind, 1/2 the rail under it, 1/4 the rail ahead. */
    private static double grade(AbstractMinecart cart, TrainRoute.Segment seg, Vec3 travel) {
        int here = slopeSign(travel.y);
        int dir = travel.dot(seg.tangent()) >= 0.0 ? 1 : -1;
        TrainRoute.Step ahead = TrainRoute.next(cart, seg, dir);
        TrainRoute.Step behind = TrainRoute.next(cart, seg, -dir);
        // A step's direction is the way it was walked, so the rail behind is travelled against it.
        int a = ahead == null ? here : slopeSign(ahead.segment().tangent().y * ahead.direction());
        int b = behind == null ? here : slopeSign(-behind.segment().tangent().y * behind.direction());
        return 0.25 * b + 0.5 * here + 0.25 * a;
    }

    private static int slopeSign(double tangentY) {
        return tangentY > FLAT_TANGENT_Y ? 1 : tangentY < -FLAT_TANGENT_Y ? -1 : 0;
    }

    // ── Factory ────────────────────────────────────────────────────────

    /**
     * Aggregate physical properties from all carts in the train.
     * Default coupler values are used since individual carts don't
     * currently define their own — profiles supply the base.
     */
    public static TrainPhysicsState aggregate(List<AbstractMinecart> train,
                                              TrainPhysicsProfile profile) {
        double totalMass = 0;
        double drivenMass = 0;
        double totalPower = 0;
        int engineCount = 0;
        double brakeWeightedSum = 0;

        // Tension model on: reuse the per-tick member snapshot so each member's mass is read once.
        Member[] snap = TrainPhysicsRegistry.tensionEnabled() && train.size() > 1
                && !train.get(0).level().isClientSide() ? TrainTension.snapshot(train) : null;
        int memberIndex = 0;
        for (AbstractMinecart cart : train) {
            double mass = snap != null ? snap[memberIndex].mass() : CartMass.getCartMass(cart);
            memberIndex++;
            totalMass += mass;

            boolean isEngine = false;
            if (cart instanceof BlastFurnaceMinecartEntity bf && bf.isFueled()) {
                isEngine = true;
                totalPower += profile.maxPowerBps();
            }

            if (isEngine) {
                drivenMass += mass;
                engineCount++;
            }

            // All carts have uniform brake coefficient for now
            brakeWeightedSum += profile.brakeCoeff() * mass;
        }

        if (totalMass < 0.01) totalMass = 1.0;
        double brakeCoeff = brakeWeightedSum / totalMass;

        // Coupler properties: uniform per profile (individual cart differences
        // can be implemented later; for now aggregate == profile value)
        double minSlack        = profile.slack();
        double avgStiffnessK   = profile.stiffnessK();
        double avgDampingC     = profile.dampingC();
        double minMaxDraftForce = profile.maxDraftForce();
        double minMaxBuffForce  = profile.maxBuffForce();

        return new TrainPhysicsState(
                totalMass, drivenMass,
                totalPower, engineCount,
                brakeCoeff,
                minSlack, avgStiffnessK, avgDampingC,
                minMaxDraftForce, minMaxBuffForce,
                train.size()
        );
    }
}
