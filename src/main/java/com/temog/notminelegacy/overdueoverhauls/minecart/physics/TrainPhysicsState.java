package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.CartMass;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import net.minecraft.world.entity.vehicle.AbstractMinecart;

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

        for (AbstractMinecart cart : train) {
            double mass = CartMass.getCartMass(cart);
            totalMass += mass;

            boolean isEngine = false;
            if (cart instanceof BlastFurnaceMinecartEntity bf && bf.isFueled()) {
                isEngine = true;
                totalPower += profile.maxPowerBps();
            } else if (cart instanceof OOFurnaceMinecart fm && fm.isPushFueled()) {
                isEngine = true;
                totalPower += profile.maxPowerBps() * 0.75; // furnace has less power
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
        int couplerCount = Math.max(train.size() - 1, 1);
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
