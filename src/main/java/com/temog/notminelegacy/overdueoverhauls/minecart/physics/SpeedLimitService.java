package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Centralized speed-cap provider.
 * <p>
 * Every system that needs to know "what is the speed limit for this cart?"
 * calls this service instead of reading config directly or using magic
 * constants.
 * <p>
 * When the Motion Governor Finalizer is enabled, Phase-A clamps use
 * {@link #getFailsafeCapBpt()} (64 b/s) and the real caps are enforced
 * exclusively by the finalizer.  When the finalizer is disabled, all
 * clamp sites use the real cap.
 */
public final class SpeedLimitService {

    private SpeedLimitService() {}

    /** Failsafe ceiling = 64 b/s = 3.2 bpt. Phase A uses this when governor is on. */
    private static final double FAILSAFE_CAP_BPS = 64.0;
    private static final double FAILSAFE_CAP_BPT = FAILSAFE_CAP_BPS / 20.0;

    // ── Primary API ────────────────────────────────────────────────────

    /**
     * Authoritative speed cap for a cart, in blocks/tick.
     * <p>
     * Uses TrainPhysicsParams if available (train with profile); otherwise
     * falls back to global config.  If the cart's train is in boosted mode
     * (powered-rail streak threshold met), the powered cap is used; otherwise
     * the base cap applies.
     */
    public static double getCapBpt(AbstractMinecart cart) {
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        boolean boosted = TrainBoostState.isBoosted(cart);
        double capBps = boosted ? params.vCapPoweredBps() : params.vCapBaseBps();
        // Safety clamp against global max
        capBps = Math.min(capBps, params.globalMaxCapBps());
        return capBps / 20.0;
    }

    /**
     * Authoritative speed cap for a cart, in blocks/second.
     */
    public static double getCapBps(AbstractMinecart cart) {
        return getCapBpt(cart) * 20.0;
    }

    /**
     * High failsafe cap for Phase-A clamps (moveAlongTrack).
     * Always 64 b/s = 3.2 bpt.  This prevents runaway but does NOT
     * enforce the real 36/48 caps — the finalizer handles that.
     */
    public static double getFailsafeCapBpt() {
        return FAILSAFE_CAP_BPT;
    }

    /**
     * Whether the motion governor finalizer should do real cap enforcement.
     * When true, other clamp sites should use failsafe-only.
     */
    public static boolean isGovernorEnabled() {
        return MinecartOverhaulConfig.USE_MOTION_GOVERNOR.get();
    }

    /**
     * Returns the appropriate cap for a Phase-B clamp site:
     * - If governor enabled: failsafe only (let finalizer do real cap)
     * - If governor disabled: real cap
     */
    public static double getEffectiveClampBpt(AbstractMinecart cart) {
        return isGovernorEnabled() ? FAILSAFE_CAP_BPT : getCapBpt(cart);
    }

    // ── Helpers ────────────────────────────────────────────────────────

    /**
     * Whether the cart's train is currently in boosted mode (streak met).
     */
    public static boolean isBoosted(AbstractMinecart cart) {
        return TrainBoostState.isBoosted(cart);
    }

    /**
     * Base (non-boosted) speed cap in blocks/tick for the cart's train.
     */
    public static double getBaseCapBpt(AbstractMinecart cart) {
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        return Math.min(params.vCapBaseBps(), params.globalMaxCapBps()) / 20.0;
    }

    /**
     * Boosted speed cap in blocks/tick for the cart's train.
     */
    public static double getBoostedCapBpt(AbstractMinecart cart) {
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        return Math.min(params.vCapPoweredBps(), params.globalMaxCapBps()) / 20.0;
    }

    /**
     * Whether the cart is currently sitting on an active powered rail.
     * Uses the same detection as TrainManager.applyPoweredRailBoost().
     */
    public static boolean isOnActivePoweredRail(AbstractMinecart cart) {
        BlockState rail = cart.level().getBlockState(cart.blockPosition());
        return rail.getBlock() instanceof PoweredRailBlock
                && rail.hasProperty(PoweredRailBlock.POWERED)
                && rail.getValue(PoweredRailBlock.POWERED);
    }
}
