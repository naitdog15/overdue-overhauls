package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsParams;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Universal gravity/slope physics for minecarts and trains.
 * <p>
 * Replaces the flat constant slope forces in {@link DirectionController} with
 * physics-based equations that account for:
 * <ul>
 *   <li><b>Elevation</b> — steeper grades produce stronger forces</li>
 *   <li><b>Speed</b> — downhill acceleration is bounded; uphill drain
 *       scales with gross weight</li>
 *   <li><b>Train tension</b> — heavier trains (more carts) struggle more
 *       uphill and gain more momentum downhill (gravitational PE)</li>
 * </ul>
 * <p>
 * Also provides a slope-awareness query used by {@link CrashHandler} and
 * {@link TrainWatcher} to suppress false triggers during elevation changes.
 */
public final class GravityCoordinator {

    private static final Logger LOGGER = LogUtils.getLogger();

    private GravityCoordinator() {}

    // ════════════════════════════════════════════════════════════════════
    //  Constants
    // ════════════════════════════════════════════════════════════════════

    /** Gravity constant (blocks/tick²). Minecraft's gravity for entities is
     *  0.04 b/t², but rails have shallower effective angles. This tuned
     *  value gives a 1-block rise over 2 blocks run (~26.6°). */
    private static final double GRAVITY_BPT2 = 0.006;

    /** Maximum downhill speed gain per tick (blocks/tick). Prevents
     *  runaway acceleration on long descents. */
    private static final double MAX_DOWNHILL_GAIN_BPT = 0.035;

    /** Maximum uphill drain per tick (blocks/tick). Prevents instant stall
     *  for heavy trains on a single ascending rail. */
    private static final double MAX_UPHILL_DRAIN_BPT = 0.025;

    // ── Per-tick slope cache ────────────────────────────────────────
    // Block state doesn't change within a single tick, so slope results
    // are valid for the entire tick.  Eliminates hundreds of redundant
    // block lookups when isTrainOnSlope() is called 3-5× per train.
    private static final Map<UUID, Boolean> SLOPE_CACHE = new HashMap<>();
    private static long slopeCacheTick = Long.MIN_VALUE;

    /** Clear per-tick slope cache. Call once at the start of each server tick. */
    public static void beginTick(long serverTick) {
        if (serverTick != slopeCacheTick) {
            SLOPE_CACHE.clear();
            slopeCacheTick = serverTick;
        }
    }

    // Mass is now computed by CartMass (per-cart tare + cargo).

    // ════════════════════════════════════════════════════════════════════
    //  Public API
    // ════════════════════════════════════════════════════════════════════

    /**
     * Result of a gravity computation for one cart on one tick.
     * <p>
     * A single reusable instance ({@link #RESULT}) is returned from
     * {@link #computeGravity} to avoid per-cart allocation. Callers must
     * consume the result immediately before the next call.
     */
    public static final class GravityResult {
        /** Additive speed change in blocks/tick. Positive = speed up
         *  (downhill), negative = slow down (uphill). */
        public double deltaSpeedBpt;

        /** The detected slope for this cart. */
        public DirectionController.Slope slope;

        GravityResult() {}

        GravityResult set(double deltaSpeedBpt, DirectionController.Slope slope) {
            this.deltaSpeedBpt = deltaSpeedBpt;
            this.slope = slope;
            return this;
        }
    }

    /** Reusable result instance — single-threaded server tick only. */
    private static final GravityResult RESULT = new GravityResult();

    /**
     * Compute the gravity-based speed adjustment for a single cart,
     * taking into account the full train it belongs to.
     *
     * @param cart  the cart to evaluate
     * @param train the ordered train list (may be size 1 for solo carts)
     * @return gravity result with delta speed and slope info
     */
    public static GravityResult computeGravity(AbstractMinecart cart,
                                                List<AbstractMinecart> train) {
        DirectionController.Slope slope = DirectionController.getSlope(cart);
        if (slope == DirectionController.Slope.FLAT) {
            return RESULT.set(0.0, slope);
        }

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.003) {
            return RESULT.set(0.0, slope);
        }

        double mass = CartMass.getTrainMass(train);

        // Fetch grade multiplier from physics profile
        // (affects slope gravity strength; independent of rolling resistance).
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        double gradeMul = params.gradeMultiplier();

        // Boosted-mode grade penalty: slopes are harder to climb at high speed
        if (com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState.isBoosted(cart)) {
            gradeMul *= MinecartOverhaulConfig.BOOSTED_GRADE_PENALTY.get();
        }

        if (slope == DirectionController.Slope.DOWNHILL) {
            // Downhill: gravity accelerates — heavier trains gain slightly
            // more (more gravitational PE converted to KE) but capped.
            // Force = gravity * mass_factor, but diminish at higher speeds
            // so we don't get infinite acceleration.
            double speedFraction = hSpeed / (MinecartOverhaulConfig.MAX_SPEED.get() / 20.0);
            double diminish = Math.max(1.0 - speedFraction * 0.7, 0.1);
            double gain = GRAVITY_BPT2 * (1.0 + Math.log(mass)) * diminish * gradeMul;
            gain = Math.min(gain, MAX_DOWNHILL_GAIN_BPT);
            return RESULT.set(gain, slope);
        } else {
            // Uphill: gravity resists — heavier trains lose more speed.
            // drain = gravity * mass, capped to prevent instant stall.
            double drain = GRAVITY_BPT2 * mass * gradeMul;
            drain = Math.min(drain, MAX_UPHILL_DRAIN_BPT);
            return RESULT.set(-drain, slope);
        }
    }

    /**
     * Apply the computed gravity result to the cart's velocity.
     * Call this once per tick instead of
     * {@link DirectionController#applySlopeForce}.
     *
     * @param cart   the cart to adjust
     * @param result the gravity computation result
     */
    public static void applyGravity(AbstractMinecart cart, GravityResult result) {
        if (result.slope == DirectionController.Slope.FLAT) return;

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.003) return;

        double dirX = motion.x / hSpeed;
        double dirZ = motion.z / hSpeed;

        double newSpeed = hSpeed + result.deltaSpeedBpt;
        if (newSpeed < 0.002) {
            cart.setDeltaMovement(0, motion.y, 0);
        } else {
            cart.setDeltaMovement(dirX * newSpeed, motion.y, dirZ * newSpeed);
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  Slope-awareness queries (for crash/break suppression)
    // ════════════════════════════════════════════════════════════════════

    /**
     * Returns {@code true} if <em>any</em> cart in the train is currently
     * on, or immediately adjacent to, an ascending rail.
     * <p>
     * Used as a "slope glue" pre-check by crash and chain-break systems
     * to suppress false positives during elevation transitions.
     */
    public static boolean isTrainOnSlope(List<AbstractMinecart> train) {
        for (AbstractMinecart cart : train) {
            if (isCartOnOrNearSlope(cart)) return true;
        }
        return false;
    }

    /**
     * Returns {@code true} if this individual cart is on or adjacent to
     * an ascending rail (checking current position, below, and all four
     * cardinal neighbours at Y and Y+1).
     * <p>
     * Results are cached per tick to avoid redundant block lookups.
     */
    public static boolean isCartOnOrNearSlope(AbstractMinecart cart) {
        UUID id = cart.getUUID();
        Boolean cached = SLOPE_CACHE.get(id);
        if (cached != null) return cached;

        boolean result = isCartOnOrNearSlopeUncached(cart);
        SLOPE_CACHE.put(id, result);
        return result;
    }

    private static boolean isCartOnOrNearSlopeUncached(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        net.minecraft.world.level.Level level = cart.level();

        // Current position
        if (hasAscendingRail(level, pos)) return true;

        // One block below (cart may be at top of ascending rail)
        if (hasAscendingRail(level, pos.below())) return true;

        // Two blocks below (cart at Y+1 flat rail, ascending at Y-1)
        if (hasAscendingRail(level, pos.below(2))) return true;

        // Cardinal neighbours at same Y, Y+1, and Y-1
        // Use direct offsets to avoid allocating a BlockPos array.
        BlockPos north = pos.north();
        if (hasAscendingRail(level, north)) return true;
        if (level.getBlockState(north.above()).getBlock() instanceof BaseRailBlock) return true;
        if (hasAscendingRail(level, north.below())) return true;

        BlockPos south = pos.south();
        if (hasAscendingRail(level, south)) return true;
        if (level.getBlockState(south.above()).getBlock() instanceof BaseRailBlock) return true;
        if (hasAscendingRail(level, south.below())) return true;

        BlockPos east = pos.east();
        if (hasAscendingRail(level, east)) return true;
        if (level.getBlockState(east.above()).getBlock() instanceof BaseRailBlock) return true;
        if (hasAscendingRail(level, east.below())) return true;

        BlockPos west = pos.west();
        if (hasAscendingRail(level, west)) return true;
        if (level.getBlockState(west.above()).getBlock() instanceof BaseRailBlock) return true;
        if (hasAscendingRail(level, west.below())) return true;

        return false;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Internals
    // ════════════════════════════════════════════════════════════════════

    private static boolean hasAscendingRail(net.minecraft.world.level.Level level,
                                            BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof BaseRailBlock rail)) return false;
        RailShape shape = state.getValue(rail.getShapeProperty());
        return shape == RailShape.ASCENDING_NORTH
            || shape == RailShape.ASCENDING_SOUTH
            || shape == RailShape.ASCENDING_EAST
            || shape == RailShape.ASCENDING_WEST;
    }
}
