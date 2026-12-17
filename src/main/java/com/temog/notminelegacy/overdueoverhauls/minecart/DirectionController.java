package com.temog.notminelegacy.overdueoverhauls.minecart;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Coordinates direction-related logic for individual carts and trains.
 * <p>
 * Responsibilities:
 * <ul>
 *   <li><b>Caboose detection</b> &mdash; the caboose is always the
 *       physically rearmost cart in the direction of travel, regardless
 *       of type.  When the controller IS the caboose (rear-drive) a
 *       0.70&times; speed penalty applies because all chain links are
 *       in tension rather than pushing.</li>
 *   <li><b>Slope detection</b> &mdash; determines whether the cart is on
 *       an ascending or descending rail relative to its direction of travel.
 *       Downhill gives a burst; uphill causes a struggle.</li>
 *   <li><b>Powered rail alignment</b> &mdash; checks whether a powered
 *       rail's direction matches the cart's travel direction.</li>
 *   <li><b>Start direction</b> &mdash; resolves the initial direction from
 *       the player's look angle when the cart starts from a standstill,
 *       snapped to the rail axis.</li>
 * </ul>
 * <p>
 * TrainManager calls into this class during its per-tick updates.
 * The registered travel {@link Direction} is persisted in NBT so other
 * systems can query which cardinal direction a cart is going.
 */
public final class DirectionController {

    private DirectionController() {}

    // ════════════════════════════════════════════════════════════════════
    //  Travel direction tracking (uses vanilla Direction enum)
    // ════════════════════════════════════════════════════════════════════

    /**
     * NBT key storing the cart's registered travel direction as a
     * {@link Direction#get2DDataValue()} int (0=S, 1=W, 2=N, 3=E).
     * Updated every tick while the cart is moving, or set from the
     * player's look direction on kick-start.
     */
    public static final String TRAVEL_DIR = "OO_TravelDir";

    /**
     * Compute the cart's current travel direction as a horizontal
     * {@link Direction} (NORTH / SOUTH / EAST / WEST).
     * <p>
     * Priority:
     * <ol>
     *   <li>Motion vector (if the cart is moving)</li>
     *   <li>Player look direction (if a passenger is present)</li>
     *   <li>Rail shape axis (if on a rail)</li>
     *   <li>Entity yaw fallback</li>
     * </ol>
     *
     * @return a horizontal Direction, never null, never UP/DOWN
     */
    public static Direction getTravelDirection(AbstractMinecart cart) {
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        // 1. From motion if moving
        if (hSpeed > 0.01) {
            return Direction.getNearest(motion.x, 0, motion.z);
        }

        // 2. From passenger look
        Entity passenger = cart.getFirstPassenger();
        if (passenger != null) {
            return Direction.fromYRot(passenger.getYRot());
        }

        // 3. From rail shape (rail below first, then the cart's own block)
        RailShape shape = railShape(railStateOrNull(cart));
        if (shape != null) {
            return switch (shape) {
                case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> Direction.SOUTH;
                case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> Direction.EAST;
                default -> Direction.fromYRot(cart.getYRot());
            };
        }

        // 4. Entity yaw
        return Direction.fromYRot(cart.getYRot());
    }

    /**
     * Return the <em>persisted</em> (registered) travel direction for this
     * cart. If none has been stored yet the live direction is computed and
     * saved.
     *
     * @return a horizontal Direction (NORTH / SOUTH / EAST / WEST)
     */
    public static Direction getRegisteredDirection(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        if (data.contains(TRAVEL_DIR)) {
            return Direction.from2DDataValue(data.getInt(TRAVEL_DIR));
        }
        // First access — compute, store, and return
        Direction dir = getTravelDirection(cart);
        data.putInt(TRAVEL_DIR, dir.get2DDataValue());
        return dir;
    }

    /**
     * Explicitly set the registered travel direction (e.g. on kick-start
     * from a standstill using the player's look direction).
     */
    public static void setRegisteredDirection(AbstractMinecart cart, Direction dir) {
        cart.getPersistentData().putInt(TRAVEL_DIR, dir.get2DDataValue());
    }

    /**
     * Update the persisted travel direction from the cart's current motion.
     * Called every tick from {@link TrainManager#onMinecartTick} while the
     * cart is in motion so that the registered direction stays current.
     * <p>
     * Skips the update when the cart is on an ascending rail with active
     * cruise — backward slide from gravity should not flip the direction.
     */
    public static void updateRegisteredDirection(AbstractMinecart cart) {
        boolean locked = cart instanceof DirectionLockable lockable && lockable.isDirectionLocked();

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed > 0.01) {
            // Don't flip direction when gravity is sliding the cart backward
            // on a slope.  The cart should keep facing its intended direction
            // and simply roll backward.
            if (isOnAscendingRail(cart)) {
                float cruise = cart.getPersistentData().getFloat(TrainManager.CRUISE_SPEED);
                if (cruise > 0.001f) {
                    Direction motionDir = Direction.getNearest(motion.x, 0, motion.z);
                    Direction registered = getRegisteredDirection(cart);
                    // Only suppress if the motion is opposite to the registered
                    // direction (i.e. backward slide, not forward travel).
                    if (motionDir == registered.getOpposite()) return;
                }
            }
            Direction dir = Direction.getNearest(motion.x, 0, motion.z);
            // Wrench-locked carts follow curves but never reverse: a change to
            // exactly the opposite of the registered direction is refused.
            if (locked && dir == getRegisteredDirection(cart).getOpposite()) return;
            cart.getPersistentData().putInt(TRAVEL_DIR, dir.get2DDataValue());
        }
    }

    /**
     * Returns {@code true} if the cart is currently on an ascending rail shape.
     */
    public static boolean isOnAscendingRail(AbstractMinecart cart) {
        RailShape shape = railShape(railStateOrNull(cart));
        return shape != null && shape.isAscending();
    }

    // ════════════════════════════════════════════════════════════════════
    //  Pre-move validation (driver eligibility checks)
    // ════════════════════════════════════════════════════════════════════

    /** Maximum speed for backward (S-key) soft reverse, in blocks/sec (solo cart). */
    public static final double REVERSE_MAX_BPS = 0.75;

    /**
     * First extra cart penalty for reverse speed, in blocks/sec.
     * A 2-cart train reverses at 0.75 - 0.5 = 0.25 bps.
     */
    private static final double REVERSE_FIRST_CART_PENALTY = 0.5;

    /**
     * Each additional cart beyond the 2nd reduces reverse speed by this
     * amount. 3-cart = 0.225 bps, 4-cart = 0.2 bps, etc.
     */
    private static final double REVERSE_EXTRA_CART_PENALTY = 0.025;

    /**
     * Returns the effective maximum reverse speed (b/s) for a cart,
     * accounting for train weight:
     * <ul>
     *   <li>Solo: 0.75 bps</li>
     *   <li>2-cart: 0.75 - 0.5 = 0.25 bps</li>
     *   <li>3-cart: 0.25 - 0.025 = 0.225 bps</li>
     *   <li>4-cart: 0.225 - 0.025 = 0.2 bps</li>
     *   <li>8-cart: 0.1 bps</li>
     * </ul>
     */
    public static double getReverseMaxBps(AbstractMinecart cart) {
        double trainMass = CartMass.getTrainMass(cart);
        if (trainMass <= 1.0) return REVERSE_MAX_BPS;
        // Scale penalty from mass: first unit of extra mass costs 0.5 bps,
        // each subsequent unit costs 0.025 bps
        double extraMass = trainMass - 1.0;
        double penalty = Math.min(extraMass, 1.0) * REVERSE_FIRST_CART_PENALTY
                + Math.max(extraMass - 1.0, 0) * REVERSE_EXTRA_CART_PENALTY;
        return Math.max(REVERSE_MAX_BPS - penalty, 0.0);
    }

    /**
     * Whether the driver in this cart is allowed to accelerate (forward).
     * <p>
     * Checks:
     * <ol>
     *   <li>The cart is on a rail</li>
     *   <li>The player is facing parallel to the track axis (along the
     *       short edges of the cart)</li>
     *   <li>For trains: no conflicting controller on the opposite end</li>
     *   <li>No uncoupled cart in the forward path</li>
     *   <li>No solid block obstructing the neighbouring block in the
     *       target trajectory</li>
     * </ol>
     *
     * @return {@code true} if all conditions are met and acceleration
     *         is permitted
     */
    public static boolean canDrive(AbstractMinecart cart) {
        return canDrive(cart, false);
    }

    /**
     * @param knownElectedController true when the caller already proved {@code cart} is the elected
     *        controller of its train this tick (or is solo), so the conflicting-controller
     *        re-election (which returns false for the elected cart) is skipped
     */
    public static boolean canDrive(AbstractMinecart cart, boolean knownElectedController) {
        // Fetch the rail once and hand it to the helpers.
        BlockState rail = railStateOrNull(cart);

        // 1. Must be on a rail
        if (rail == null) return false;
        Direction.Axis railAxis = axisOf(rail);

        // 2. Player must face parallel to the rail axis
        if (!isPlayerFacingParallelToRail(cart, railAxis)) {
            notifyDriver(cart, MSG_FACE_TRACK);
            return false;
        }

        // 3. For trains: no conflicting controller
        boolean inTrain = TrainManager.hasFrontLink(cart)
                || TrainManager.hasBackLink(cart);
        if (inTrain && !knownElectedController && hasConflictingController(cart)) {
            notifyDriver(cart, MSG_OTHER_DRIVER);
            return false;
        }

        // 4. Check the forward direction for obstructions
        Direction targetDir = getTargetDirection(cart, railAxis);
        if (targetDir == null) return true; // can't determine, allow

        // 5. No uncoupled cart in direct path
        if (hasUncoupledCartInPath(cart, targetDir)) {
            notifyDriver(cart, MSG_CART_AHEAD);
            return false;
        }

        // 6. No solid block obstructing the next block in trajectory
        if (isPathBlocked(cart, targetDir)) {
            notifyDriver(cart, MSG_TRACK_BLOCKED);
            return false;
        }

        return true;
    }

    /**
     * Whether the cart is allowed to change its travel direction.
     * Only permitted when motion, velocity and cruise speed are all zero.
     */
    public static boolean canChangeDirection(AbstractMinecart cart) {
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed > 0.001) return false;

        float cruiseSpeed = cart.getPersistentData().getFloat(TrainManager.CRUISE_SPEED);
        return cruiseSpeed < 0.001f;
    }

    /**
     * Whether the backward (S-key) soft reverse is allowed.
     * Same requirements as {@link #canDrive} but checks the
     * <em>opposite</em> direction and only works when fully stationary.
     */
    public static boolean canReverse(AbstractMinecart cart) {
        BlockState rail = railStateOrNull(cart);
        if (rail == null) return false;
        Direction.Axis railAxis = axisOf(rail);

        if (getReverseMaxBps(cart) <= 0.001) {
            notifyDriver(cart, MSG_TOO_HEAVY_REVERSE);
            return false;
        }
        if (!isPlayerFacingParallelToRail(cart, railAxis)) {
            notifyDriver(cart, MSG_FACE_TRACK);
            return false;
        }

        // Must be fully stopped
        if (!canChangeDirection(cart)) return false;

        // Check the REVERSE direction for obstruction
        Direction targetDir = getTargetDirection(cart, railAxis);
        if (targetDir == null) return true;
        Direction reverseDir = targetDir.getOpposite();

        if (hasUncoupledCartInPath(cart, reverseDir)) {
            notifyDriver(cart, MSG_CART_AHEAD);
            return false;
        }
        if (isPathBlocked(cart, reverseDir)) {
            notifyDriver(cart, MSG_TRACK_BLOCKED);
            return false;
        }

        return true;
    }

    // ── Sub-checks ─────────────────────────────────────────────────────

    /**
     * Whether a rail exists at the cart's resolved rail position (rail
     * below the cart first, then the cart's own block). Strict: this is
     * deliberately not merged with {@code TrainManager.isOnRail}.
     */
    public static boolean isOnRail(AbstractMinecart cart) {
        return railStateOrNull(cart) != null;
    }

    /**
     * Get the rail axis at the cart's current position.
     * Returns {@code null} if the cart is not on a rail.
     */
    @Nullable
    public static Direction.Axis getRailAxis(AbstractMinecart cart) {
        return axisOf(railStateOrNull(cart));
    }

    /** Rail block state at the cart's resolved rail position, or null when not on a rail. */
    @Nullable
    private static BlockState railStateOrNull(AbstractMinecart cart) {
        BlockState state = RailQueries.railState(cart);
        return state != null && state.getBlock() instanceof BaseRailBlock ? state : null;
    }

    /** Shape of the given rail state, or null for a null / non-rail state. */
    @Nullable
    private static RailShape railShape(@Nullable BlockState state) {
        if (state == null || !(state.getBlock() instanceof BaseRailBlock rail)) return null;
        return state.getValue(rail.getShapeProperty());
    }

    /** Axis of the given rail state; null when not a rail or a curve (both axes valid). */
    @Nullable
    private static Direction.Axis axisOf(@Nullable BlockState state) {
        RailShape shape = railShape(state);
        if (shape == null) return null;
        return switch (shape) {
            case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> Direction.Axis.Z;
            case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> Direction.Axis.X;
            default -> null; // curves — both axes valid
        };
    }

    /**
     * Whether the player passenger is facing roughly parallel to the rail
     * axis (i.e. along the short edges of the cart).
     * On curves, any horizontal direction is accepted.
     */
    public static boolean isPlayerFacingParallelToRail(AbstractMinecart cart) {
        return isPlayerFacingParallelToRail(cart, getRailAxis(cart));
    }

    private static boolean isPlayerFacingParallelToRail(AbstractMinecart cart,
                                                        @Nullable Direction.Axis railAxis) {
        Entity passenger = cart.getFirstPassenger();
        if (passenger == null) return false;

        if (railAxis == null) return true; // on a curve — accept any

        Direction lookDir = Direction.fromYRot(passenger.getYRot());
        return lookDir.getAxis() == railAxis;
    }

    /**
     * Resolve the target direction the cart intends to travel
     * (player look direction snapped to rail axis).
     */
    @Nullable
    public static Direction getTargetDirection(AbstractMinecart cart) {
        return getTargetDirection(cart, getRailAxis(cart));
    }

    @Nullable
    private static Direction getTargetDirection(AbstractMinecart cart,
                                                @Nullable Direction.Axis railAxis) {
        Entity passenger = cart.getFirstPassenger();
        if (passenger == null) return getRegisteredDirection(cart);

        Direction lookDir = Direction.fromYRot(passenger.getYRot());
        if (railAxis != null && lookDir.getAxis() != railAxis) {
            // Player not facing along rail — use registered direction
            return getRegisteredDirection(cart);
        }
        return lookDir;
    }

    /**
     * For trains: check whether another rider on the opposite end of
     * the train is providing acceleration input simultaneously.
     * Returns {@code false} when this cart is the elected controller.
     */
    public static boolean hasConflictingController(AbstractMinecart cart) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        if (train.size() <= 1) return false;

        CompoundTag myData = cart.getPersistentData();
        boolean myInput = myData.getBoolean(TrainManager.IS_ACCEL)
                || myData.getBoolean(TrainManager.IS_BACKWARD);

        if (!myInput) return false; // I'm not even trying to drive

        // The elected controller never conflicts with itself, so two riders
        // can no longer deadlock each other.
        if (TrainManager.findController(cart) == cart) return false;

        for (AbstractMinecart other : train) {
            if (other == cart) continue;
            CompoundTag otherData = other.getPersistentData();
            boolean otherInput = otherData.getBoolean(TrainManager.IS_ACCEL)
                    || otherData.getBoolean(TrainManager.IS_BACKWARD);
            if (otherInput && other.isVehicle()) {
                return true; // another rider is also trying to drive
            }
        }
        return false;
    }

    /** Non-capturing predicate for the uncoupled-cart scan. */
    private static boolean isAliveCart(AbstractMinecart other) {
        return other.isAlive();
    }

    /**
     * Check for any uncoupled minecart in the cart's path: the box from the
     * cart's leading face extending 1.0 block in {@code dir}, including the
     * cart's own block. The cart itself and every cart in its own train are
     * ignored; any other minecart in the box counts as an uncoupled blocker.
     */
    public static boolean hasUncoupledCartInPath(AbstractMinecart cart, Direction dir) {
        AABB scanBox = cart.getBoundingBox().expandTowards(dir.getStepX(), 0.0, dir.getStepZ());
        List<AbstractMinecart> nearby = cart.level().getEntitiesOfClass(
                AbstractMinecart.class, scanBox, DirectionController::isAliveCart);

        if (nearby.isEmpty()) return false;

        // Use the per-tick cached train list so indirect train members (e.g. cart C in
        // A→B→C when both B and C are in the scan box) are correctly recognised
        // as linked rather than being falsely flagged as uncoupled blockers.
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        for (AbstractMinecart other : nearby) {
            if (other == cart) continue;
            if (!containsRef(train, other)) return true;
        }
        return false;
    }

    private static boolean containsRef(List<AbstractMinecart> list, AbstractMinecart cart) {
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i) == cart) return true;
        }
        return false;
    }

    /**
     * Check whether there is a solid non-rail block at the next block
     * position in the given direction that would obstruct the cart.
     * A block is blocking when it is not a rail and its collision shape is
     * non-empty with a max Y of at least 0.5 (same rule as the train
     * collision resolver). The check is made for whichever direction is
     * passed in, so it works for both forward and reverse trajectories.
     */
    public static boolean isPathBlocked(AbstractMinecart cart, Direction dir) {
        BlockPos base = RailQueries.railPos(cart);
        if (base == null) base = cart.blockPosition();
        BlockPos ahead = base.relative(dir);
        BlockState stateAhead = cart.level().getBlockState(ahead);

        // If it's a rail, the path is clear
        if (stateAhead.getBlock() instanceof BaseRailBlock) return false;

        // Air, carpets and other short / empty collision shapes do not block
        if (stateAhead.isAir()) return false;
        VoxelShape shape = stateAhead.getCollisionShape(cart.level(), ahead);
        if (shape.isEmpty() || shape.max(Direction.Axis.Y) < 0.5) return false;

        // Also check one block up (ascending rails put the cart higher)
        BlockPos aheadUp = ahead.above();
        BlockState stateAbove = cart.level().getBlockState(aheadUp);
        if (stateAbove.getBlock() instanceof BaseRailBlock) return false;

        return true; // solid block with no rail — blocked
    }

    // ── Driver feedback (throttled actionbar) ──────────────────────────

    private static final String MSG_FACE_TRACK = "message.overdueoverhauls.minecart.face_track";
    private static final String MSG_TRACK_BLOCKED = "message.overdueoverhauls.minecart.track_blocked";
    private static final String MSG_CART_AHEAD = "message.overdueoverhauls.minecart.cart_ahead";
    private static final String MSG_OTHER_DRIVER = "message.overdueoverhauls.minecart.other_driver";
    private static final String MSG_TOO_HEAVY_REVERSE = "message.overdueoverhauls.minecart.too_heavy_reverse";

    /** Minimum ticks between two driver messages to the same player. */
    private static final long NOTIFY_INTERVAL_TICKS = 20L;

    /** Player UUID → game tick of the last driver message. Cleared by {@link #resetAll()}. */
    private static final Map<UUID, Long> LAST_NOTIFY = new HashMap<>();

    /**
     * Send an actionbar hint to the rider explaining why the drive input was
     * refused, at most once per {@link #NOTIFY_INTERVAL_TICKS} per player.
     * Only fires while the rider is actually pressing forward / backward.
     */
    private static void notifyDriver(AbstractMinecart cart, String key) {
        if (cart.level().isClientSide()) return;
        if (!(cart.getFirstPassenger() instanceof Player player)) return;

        CompoundTag data = cart.getPersistentData();
        if (!data.getBoolean(TrainManager.IS_ACCEL) && !data.getBoolean(TrainManager.IS_BACKWARD)) return;

        long now = cart.level().getGameTime();
        Long last = LAST_NOTIFY.get(player.getUUID());
        if (last != null && now >= last && now - last < NOTIFY_INTERVAL_TICKS) return;
        LAST_NOTIFY.put(player.getUUID(), now);
        player.displayClientMessage(Component.translatable(key), true);
    }

    /** Forget a player's driver-message throttle (logout). */
    public static void forgetPlayer(UUID playerId) {
        LAST_NOTIFY.remove(playerId);
    }

    /** Clear all static caches (front cache, notifier throttle). Call on server stop. */
    public static void resetAll() {
        FRONT_CACHE.clear();
        frontCacheTick = Long.MIN_VALUE;
        LAST_NOTIFY.clear();
    }

    // ════════════════════════════════════════════════════════════════════
    //  Train position penalties and front-cart detection
    // ════════════════════════════════════════════════════════════════════

    // Per-tick cache: maps each cart UUID → the train entry it was computed for.
    // isAtFront() is called 4-5× per active train per tick from TrainManager, so this
    // eliminates the repeated O(n) travel-direction scan and Vec3 allocation.
    // An entry is only valid for the same List instance getTrainCarts returned
    // when it was computed (a different instance means a structural change).
    private static final Map<UUID, FrontEntry> FRONT_CACHE = new HashMap<>();
    private static long frontCacheTick = Long.MIN_VALUE;

    /** One train's front-cart result; {@code front} is null when no cart is moving. */
    private static final class FrontEntry {
        final List<AbstractMinecart> train;
        @Nullable final AbstractMinecart front;

        FrontEntry(List<AbstractMinecart> train, @Nullable AbstractMinecart front) {
            this.train = train;
            this.front = front;
        }
    }

    /** Generic speed multiplier when the controller is NOT at the front
     *  of the train (pushing from behind via chain tension).  Applied to
     *  player-driven carts and other types in any non-leading position. */
    public static final double CABOOSE_PENALTY = 0.70;

    /** BF carts are built to PULL — when not at the front they are
     *  pushing, which causes extra strain and a harsher penalty. */
    public static final double BF_PUSH_PENALTY = 0.50;

    /**
     * Returns {@code true} if the given cart is the <em>front</em> —
     * the physically foremost cart in the train's current direction of
     * travel.
     * <p>
     * Results are cached per game-tick: the first call for a given train
     * performs the O(n) scan and populates the cache for every cart in that
     * train; subsequent calls within the same tick are O(1) map lookups.
     *
     * @param cart  the cart to test
     * @param train ordered list of carts from {@link TrainManager#getTrainCarts}
     * @return true if the cart is the physically foremost cart
     */
    public static boolean isAtFront(AbstractMinecart cart,
                                    List<AbstractMinecart> train) {
        int n = train.size();
        if (n <= 1) return false;

        long gameTick = cart.level().getGameTime();
        if (gameTick != frontCacheTick) {
            FRONT_CACHE.clear();
            frontCacheTick = gameTick;
        }

        FrontEntry cached = FRONT_CACHE.get(cart.getUUID());
        if (cached != null && cached.train == train) return cached.front == cart;

        // Find a moving cart to establish the travel direction (as plain doubles
        // to avoid Vec3 allocation).
        double travelDirX = 0, travelDirZ = 0;
        boolean moving = false;
        for (int i = 0; i < n; i++) {
            Vec3 m = train.get(i).getDeltaMovement();
            double s = Math.sqrt(m.x * m.x + m.z * m.z);
            if (s > 0.005) {
                travelDirX = m.x / s;
                travelDirZ = m.z / s;
                moving = true;
                break;
            }
        }

        // Deliberate: with no moving cart nobody is "the front".
        AbstractMinecart front = null;
        if (moving) {
            // Only the two endpoints can be the front; the larger projection wins.
            AbstractMinecart first = train.get(0);
            AbstractMinecart last = train.get(n - 1);
            double firstProj = first.getX() * travelDirX + first.getZ() * travelDirZ;
            double lastProj = last.getX() * travelDirX + last.getZ() * travelDirZ;
            front = lastProj > firstProj ? last : first;
        }

        // Populate the cache for every cart in the train in one pass
        FrontEntry entry = new FrontEntry(train, front);
        for (int i = 0; i < n; i++) FRONT_CACHE.put(train.get(i).getUUID(), entry);
        return front == cart;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Slope detection (uphill / downhill)
    // ════════════════════════════════════════════════════════════════════

    /**
     * Slope state relative to the cart's direction of travel.
     */
    public enum Slope {
        FLAT,
        UPHILL,
        DOWNHILL
    }

    /**
     * Determine whether the cart is travelling uphill, downhill, or on
     * flat ground based on the rail shape under it and its motion direction.
     *
     * @return the current slope state
     */
    public static Slope getSlope(AbstractMinecart cart) {
        RailShape shape = railShape(railStateOrNull(cart));
        if (shape == null || !shape.isAscending()) return Slope.FLAT;

        // Only ascending shapes have a slope
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.003) return Slope.FLAT; // not moving enough to care

        // For each ascending shape, determine which direction is "up":
        //   ASCENDING_NORTH = rail rises toward -Z  (north)
        //   ASCENDING_SOUTH = rail rises toward +Z  (south)
        //   ASCENDING_EAST  = rail rises toward +X  (east)
        //   ASCENDING_WEST  = rail rises toward -X  (west)
        switch (shape) {
            case ASCENDING_NORTH:
                // Moving toward -Z = uphill; toward +Z = downhill
                return motion.z < -0.001 ? Slope.UPHILL
                     : motion.z >  0.001 ? Slope.DOWNHILL
                     : Slope.FLAT;
            case ASCENDING_SOUTH:
                return motion.z > 0.001 ? Slope.UPHILL
                     : motion.z < -0.001 ? Slope.DOWNHILL
                     : Slope.FLAT;
            case ASCENDING_EAST:
                return motion.x > 0.001 ? Slope.UPHILL
                     : motion.x < -0.001 ? Slope.DOWNHILL
                     : Slope.FLAT;
            case ASCENDING_WEST:
                return motion.x < -0.001 ? Slope.UPHILL
                     : motion.x >  0.001 ? Slope.DOWNHILL
                     : Slope.FLAT;
            default:
                return Slope.FLAT;
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  Powered rail direction alignment
    // ════════════════════════════════════════════════════════════════════

    /**
     * Check if a powered rail's orientation is aligned with the cart's
     * travel direction. An aligned powered rail provides a full boost.
     * A perpendicular powered rail provides no boost (the energy is on
     * the wrong axis).
     * <p>
     * Returns a multiplier from 0.0 (perpendicular) to 1.0 (aligned).
     */
    public static double getPoweredRailAlignment(AbstractMinecart cart) {
        RailShape shape = railShape(railStateOrNull(cart));
        if (shape == null) return 1.0;

        Vec3 motion = cart.getDeltaMovement();

        // Rail axis unit vector
        double railX = 0, railZ = 0;
        switch (shape) {
            case NORTH_SOUTH:
            case ASCENDING_NORTH:
            case ASCENDING_SOUTH:
                railZ = 1.0;
                break;
            case EAST_WEST:
            case ASCENDING_EAST:
            case ASCENDING_WEST:
                railX = 1.0;
                break;
            default:
                // Curves / intersections — assume aligned
                return 1.0;
        }

        // Cart motion unit direction
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.001) return 1.0; // stationary — assume aligned

        double motX = motion.x / hSpeed;
        double motZ = motion.z / hSpeed;

        // Absolute dot product gives alignment (0=perp, 1=parallel)
        return Math.abs(motX * railX + motZ * railZ);
    }

    // ════════════════════════════════════════════════════════════════════
    //  Start direction (from player look, snapped to rail)
    // ════════════════════════════════════════════════════════════════════

    /**
     * Resolve the initial direction for a cart starting from a standstill.
     * Uses the passenger's look direction, snapped to the rail axis if one
     * is present underneath.
     *
     * @return a horizontal unit vector, or {@code null} if no direction
     *         can be determined (no passenger, no rail)
     */
    @Nullable
    public static Vec3 getStartDirection(AbstractMinecart cart) {
        Entity passenger = cart.getFirstPassenger();
        if (passenger == null) return null;

        // A wrench-locked engine always starts in its registered direction;
        // the look direction must not overwrite the lock.
        if (cart instanceof DirectionLockable lockable && lockable.isDirectionLocked()) {
            Direction locked = getRegisteredDirection(cart);
            return new Vec3(locked.getStepX(), 0, locked.getStepZ());
        }

        // Use vanilla Direction.fromYRot to get the cardinal the player faces
        Direction lookDir = Direction.fromYRot(passenger.getYRot());

        // Snap to rail axis if on a rail (rail below first, then own block)
        RailShape shape = railShape(railStateOrNull(cart));
        if (shape != null) {
            switch (shape) {
                case NORTH_SOUTH:
                case ASCENDING_NORTH:
                case ASCENDING_SOUTH:
                    // Rail runs along Z axis — snap to the Z-aligned component
                    lookDir = (lookDir == Direction.NORTH || lookDir == Direction.SOUTH)
                            ? lookDir
                            : Direction.SOUTH; // default if player faces E/W on N/S rail
                    break;
                case EAST_WEST:
                case ASCENDING_EAST:
                case ASCENDING_WEST:
                    // Rail runs along X axis — snap to the X-aligned component
                    lookDir = (lookDir == Direction.EAST || lookDir == Direction.WEST)
                            ? lookDir
                            : Direction.EAST;
                    break;
                default:
                    // Curves: keep the player's look direction as-is
                    break;
            }
        }

        // Persist as the registered direction
        setRegisteredDirection(cart, lookDir);

        // Convert Direction to a unit Vec3 for the kick-start impulse
        return new Vec3(lookDir.getStepX(), 0, lookDir.getStepZ());
    }

    // ════════════════════════════════════════════════════════════════════
    //  Combined speed modifier (for use in TrainManager)
    // ════════════════════════════════════════════════════════════════════

    /**
     * Compute the combined direction-based speed modifier for a cart.
     * This multiplier is applied to the effective cruise speed.
     * <p>
     * Type-aware penalties:
     * <ul>
     *   <li><b>BF cart pushing</b> (caboose) — heavier penalty; BF carts
     *       are built to pull, not push.</li>
     *   <li><b>Other carts pushing</b> — generic caboose penalty.</li>
     * </ul>
     *
     * @param controller the driving cart
     * @param train      ordered train list
     * @return multiplier in range (0, 1]
     */
    public static double getCruiseMultiplier(AbstractMinecart controller,
                                             List<AbstractMinecart> train) {
        // Tension model: the solve replaces the push/caboose penalties for linked trains (R4).
        if (train.size() > 1 && com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsRegistry.tensionEnabled()) {
            return 1.0;
        }
        boolean atFront = isAtFront(controller, train);

        if (controller instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity) {
            // BF carts: excel at pulling (front), penalized when pushing (not front)
            return atFront ? 1.0 : BF_PUSH_PENALTY;
        }

        // Generic carts (player-driven): full power at front, penalty elsewhere
        return atFront ? 1.0 : CABOOSE_PENALTY;
    }

}
