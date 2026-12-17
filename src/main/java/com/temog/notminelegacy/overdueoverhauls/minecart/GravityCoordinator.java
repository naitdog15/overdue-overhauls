package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.SpeedLimitService;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsParams;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsRegistry;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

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
    // Keyed by (level dimension, blockPosition().asLong()): the result only depends on the
    // cart's block position, so carts sharing a block share the entry and dimensions never mix.
    // Per-pos value: -1 absent (default return), 0 false, 1 true.
    private static final Map<ResourceKey<Level>, SlopeMap> SLOPE_CACHE = new HashMap<>();
    private static long slopeCacheTick = Long.MIN_VALUE;

    /** Clear per-tick slope cache. Call once at the start of each server tick. */
    public static void beginTick(long serverTick) {
        if (serverTick != slopeCacheTick) {
            clearSlopeEntries();
            slopeCacheTick = serverTick;
        }
    }

    /** Unconditionally clear the per-tick slope cache (called at ServerTick START). */
    public static void clearTickCaches() {
        clearSlopeEntries();
    }

    /** A map whose peak size stays this far above current use is considered oversized. */
    private static final int SHRINK_RATIO = 8;
    /** Peak sizes below this are never worth shrinking (tiny arrays). */
    private static final int SHRINK_MIN_PEAK = 256;
    /** Consecutive oversized clears (two per tick, so ~5 s) before the map is replaced. */
    private static final int SHRINK_AFTER_CLEARS = 200;
    /** Consecutive empty clears (~30 s) before an idle or unloaded dimension's entry is dropped. */
    private static final int DROP_AFTER_CLEARS = 1200;

    /** One dimension's slope map plus the bookkeeping that lets it shrink or disappear. */
    private static final class SlopeMap {
        Long2ByteOpenHashMap map = newMap();
        int peak;
        int oversizedClears;
        int emptyClears;

        private static Long2ByteOpenHashMap newMap() {
            Long2ByteOpenHashMap m = new Long2ByteOpenHashMap();
            m.defaultReturnValue((byte) -1);
            return m;
        }

        /** Clears the map, and replaces it when it has stayed far larger than its use. */
        void clearAndMaybeShrink() {
            int size = map.size();
            if (size > peak) peak = size;
            if (size == 0) {
                emptyClears++;
            } else {
                emptyClears = 0;
            }
            // clear() keeps the backing arrays, so after a burst the peak-sized table would be
            // scanned on every later clear; swap in a fresh map once use stays far below the peak.
            if (peak >= SHRINK_MIN_PEAK && size * SHRINK_RATIO < peak) {
                if (++oversizedClears >= SHRINK_AFTER_CLEARS) {
                    map = newMap();
                    peak = 0;
                    oversizedClears = 0;
                    return;
                }
            } else {
                oversizedClears = 0;
            }
            map.clear();
        }
    }

    /**
     * Empties every per-dimension map. Steady-state ticks keep the map instances (and their
     * backing arrays); maps that stay far above recent use are replaced, and dimensions with no
     * queries for a while (including unloaded levels) are dropped. The whole outer map is also
     * dropped in {@link #resetAll()} (server stop).
     */
    private static void clearSlopeEntries() {
        Iterator<SlopeMap> it = SLOPE_CACHE.values().iterator();
        while (it.hasNext()) {
            SlopeMap entry = it.next();
            entry.clearAndMaybeShrink();
            if (entry.emptyClears >= DROP_AFTER_CLEARS) it.remove();
        }
    }

    /** Drop all static state (called on ServerStoppedEvent). */
    public static void resetAll() {
        SLOPE_CACHE.clear();
        HEIGHT_ENERGY.clear();
        slopeCacheTick = Long.MIN_VALUE;
    }

    // Train mass comes from TrainPhysicsParams.totalMass() (CartMass per-cart tare + cargo).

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
        // Tension model: linked trains use the same per-cart grade law up and down (works at rest).
        if (train.size() > 1 && TrainPhysicsRegistry.tensionEnabled()) {
            return tensionGravity(cart);
        }

        // Speed guard first: DirectionController.getSlope returns FLAT below this same
        // threshold, so the (0, FLAT) result is identical and the rail lookup is skipped.
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.003) {
            return RESULT.set(0.0, DirectionController.Slope.FLAT);
        }

        DirectionController.Slope slope = DirectionController.getSlope(cart);
        if (slope == DirectionController.Slope.FLAT) {
            return RESULT.set(0.0, slope);
        }

        // Fetch the train's physics params once: mass and grade multiplier
        // (grade affects slope gravity strength; independent of rolling resistance).
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        double mass = params.totalMass();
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
            double capBpt = SpeedLimitService.getCapBpt(cart);
            double speedFraction = capBpt > 1.0e-6 ? hSpeed / capBpt : 1.0;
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
     * Tension-model grade law for a linked cart: {@code -phi * gradeAccel/400 * gradeMul} b/t, phi = +1 when the
     * rail climbs in the cart's travel direction (route tangent, so it also works at a standstill). No train-mass
     * factor, no speed diminish; only the downhill gain cap stays.
     */
    private static GravityResult tensionGravity(AbstractMinecart cart) {
        TrainRoute.Segment segment = TrainRoute.at(cart);
        if (segment == null) return RESULT.set(0.0, DirectionController.Slope.FLAT);
        double ty = TrainRoute.travelTangent(cart, segment).y;
        int phi = ty > TENSION_FLAT_TANGENT_Y ? 1 : ty < -TENSION_FLAT_TANGENT_Y ? -1 : 0;
        if (phi == 0) return RESULT.set(0.0, DirectionController.Slope.FLAT);
        TrainPhysicsParams.Tension t = TrainPhysicsManager.getParams(cart).tension();
        double g = t.gradeAccel() / 400.0;
        if (TrainBoostState.isBoosted(cart)) g *= t.boostedGradePenalty();
        g = Math.min(g, MAX_DOWNHILL_GAIN_BPT);
        return RESULT.set(-phi * g, phi > 0 ? DirectionController.Slope.UPHILL : DirectionController.Slope.DOWNHILL);
    }

    /** Below this vertical tangent component a rail counts as flat (same as TrainPhysicsState). */
    private static final double TENSION_FLAT_TANGENT_Y = 1.0e-3;

    /**
     * Apply the computed gravity result to the cart's velocity.
     * Call this once per tick instead of
     * {@link DirectionController#applySlopeForce}.
     *
     * @param cart   the cart to adjust
     * @param result the gravity computation result
     */
    public static void applyGravity(AbstractMinecart cart, GravityResult result) {
        if (tryRollback(cart, result)) return;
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

    /** Rollback speed (blocks/tick) given to a cart that stalls on an ascending rail. */
    private static final double ROLLBACK_SPEED_BPT = 0.02;

    /**
     * Slope rollback: a solo, unridden, non-engine cart (Blast Furnace carts are excluded even when empty; furnace carts roll back like wagons) that stalls (or is stalled by the
     * uphill drain) on an ascending rail rolls back down it.  Powered and activator rails
     * are excluded entirely, so stations never slide.
     *
     * @return true when the cart's velocity was set and the normal gravity step is skipped
     */
    private static boolean tryRollback(AbstractMinecart cart, GravityResult result) {
        if (!MinecartOverhaulConfig.SLOPE_ROLLBACK.get()) return false;
        if (cart.level().isClientSide() || cart.isVehicle()) return false;
        if (TrainManager.hasFrontLink(cart) || TrainManager.hasBackLink(cart)) return false;
        // The Blast Furnace engine never rolls back
        if (cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity) return false;

        BlockPos railPos = RailQueries.railPos(cart);
        if (railPos == null) return false;
        net.minecraft.world.level.block.state.BlockState rail = cart.level().getBlockState(railPos);
        if (!(rail.getBlock() instanceof BaseRailBlock)) return false;
        if (rail.getBlock() instanceof net.minecraft.world.level.block.PoweredRailBlock) return false;

        net.minecraft.world.level.block.state.properties.RailShape shape =
                RailQueries.shape(rail, cart.level(), railPos, cart);
        if (shape == null || !shape.isAscending()) return false;

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        boolean stalled = hSpeed < 0.003
                || (result.slope == DirectionController.Slope.UPHILL
                    && hSpeed + result.deltaSpeedBpt < 0.002);
        if (!stalled) return false;

        // The rail rises toward its named side, so it descends toward the opposite one.
        double dx = 0, dz = 0;
        switch (shape) {
            case ASCENDING_EAST -> dx = -1;
            case ASCENDING_WEST -> dx = 1;
            case ASCENDING_NORTH -> dz = 1;
            case ASCENDING_SOUTH -> dz = -1;
            default -> { return false; }
        }
        cart.setDeltaMovement(dx * ROLLBACK_SPEED_BPT, motion.y, dz * ROLLBACK_SPEED_BPT);
        return true;
    }

    /** A cart's height-energy contribution, collected during its own entity tick. */
    private record HeightEnergy(long tick, double deltaHorizontal) {}

    private static final Map<AbstractMinecart, HeightEnergy> HEIGHT_ENERGY = new java.util.WeakHashMap<>();

    /** Defer linked-cart height energy so it cannot stretch a single link before the train solve. */
    public static void recordHeightEnergy(AbstractMinecart cart, double deltaHorizontal) {
        HEIGHT_ENERGY.put(cart, new HeightEnergy(cart.level().getGameTime(), deltaHorizontal));
    }

    /** Immutable gravity/height-energy input. It can be regrouped after a same-tick split. */
    public record TrainForce(double weightedPathDelta, double mass) {}

    /**
     * Snapshot one member without writing velocity. The original mass/grade law is retained;
     * mass weighting shares its grade load across the train rather than stretching one link.
     */
    public static TrainForce snapshotTrainForce(AbstractMinecart cart, List<AbstractMinecart> train) {
        TrainRoute.Segment segment = TrainRoute.at(cart);
        if (segment == null) return new TrainForce(0.0, 0.0);
        double mass = CartMass.getCartMass(cart);
        double delta = computeGravity(cart, train).deltaSpeedBpt;
        // Tension model: the grade law is the whole story for linked trains (deviation D4), so the
        // height-energy term is ignored there; the disabled path is untouched.
        if (!(train.size() > 1 && TrainPhysicsRegistry.tensionEnabled())) {
            HeightEnergy height = HEIGHT_ENERGY.get(cart);
            if (height != null && height.tick() == cart.level().getGameTime()) delta += height.deltaHorizontal();
        }
        return new TrainForce(mass * TrainRoute.pathSpeed(delta, segment.tangent()), mass);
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
        ResourceKey<Level> dimension = cart.level().dimension();
        SlopeMap entry = SLOPE_CACHE.get(dimension);
        if (entry == null) {
            entry = new SlopeMap();
            SLOPE_CACHE.put(dimension, entry);
        }
        Long2ByteOpenHashMap perDimension = entry.map;
        long key = cart.blockPosition().asLong();
        byte cached = perDimension.get(key);
        if (cached >= 0) return cached == 1;

        boolean result = isCartOnOrNearSlopeUncached(cart);
        perDimension.put(key, (byte) (result ? 1 : 0));
        return result;
    }

    private static boolean isCartOnOrNearSlopeUncached(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        net.minecraft.world.level.Level level = cart.level();
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        // One local scratch position for every probe below (no per-probe BlockPos allocation).
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

        // Current position
        if (hasAscendingRail(level, m.set(x, y, z))) return true;

        // One block below (cart may be at top of ascending rail)
        if (hasAscendingRail(level, m.set(x, y - 1, z))) return true;

        // Two blocks below (cart at Y+1 flat rail, ascending at Y-1)
        if (hasAscendingRail(level, m.set(x, y - 2, z))) return true;

        // Cardinal neighbours at same Y, Y+1, and Y-1
        // North (-Z), south (+Z), east (+X), west (-X)
        return neighbourHasRail(level, m, x, y, z - 1)
                || neighbourHasRail(level, m, x, y, z + 1)
                || neighbourHasRail(level, m, x + 1, y, z)
                || neighbourHasRail(level, m, x - 1, y, z);
    }

    /** Ascending rail at the neighbour, any rail one block above it, or an ascending rail below it. */
    private static boolean neighbourHasRail(net.minecraft.world.level.Level level,
                                            BlockPos.MutableBlockPos m, int x, int y, int z) {
        if (hasAscendingRail(level, m.set(x, y, z))) return true;
        if (level.getBlockState(m.set(x, y + 1, z)).getBlock() instanceof BaseRailBlock) return true;
        return hasAscendingRail(level, m.set(x, y - 1, z));
    }

    // ════════════════════════════════════════════════════════════════════
    //  Internals
    // ════════════════════════════════════════════════════════════════════

    private static boolean hasAscendingRail(net.minecraft.world.level.Level level,
                                            BlockPos pos) {
        return RailQueries.isAscending(level.getBlockState(pos));
    }
}
