package com.temog.notminelegacy.overdueoverhauls.minecart;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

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

        // 3. From rail shape
        BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        if (state.getBlock() instanceof BaseRailBlock rail) {
            RailShape shape = state.getValue(rail.getShapeProperty());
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
        // Wrench-locked carts keep their direction until destroyed.
        if (cart instanceof DirectionLockable lockable && lockable.isDirectionLocked()) return;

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
            cart.getPersistentData().putInt(TRAVEL_DIR, dir.get2DDataValue());
        }
    }

    /**
     * Returns {@code true} if the cart is currently on an ascending rail shape.
     */
    public static boolean isOnAscendingRail(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        BaseRailBlock rail;
        if (state.getBlock() instanceof BaseRailBlock r) {
            rail = r;
        } else {
            // Check one block below (cart may be at the top of the slope)
            state = cart.level().getBlockState(pos.below());
            if (state.getBlock() instanceof BaseRailBlock r2) {
                rail = r2;
            } else {
                return false;
            }
        }
        RailShape shape = state.getValue(rail.getShapeProperty());
        return shape == RailShape.ASCENDING_NORTH
            || shape == RailShape.ASCENDING_SOUTH
            || shape == RailShape.ASCENDING_EAST
            || shape == RailShape.ASCENDING_WEST;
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
        // 1. Must be on a rail
        if (!isOnRail(cart)) return false;

        // 2. Player must face parallel to the rail axis
        if (!isPlayerFacingParallelToRail(cart)) return false;

        // 3. For trains: no conflicting controller
        boolean inTrain = TrainManager.getFrontLink(cart) != null
                || TrainManager.getBackLink(cart) != null;
        if (inTrain && hasConflictingController(cart)) return false;

        // 4. Check the forward direction for obstructions
        Direction targetDir = getTargetDirection(cart);
        if (targetDir == null) return true; // can't determine, allow

        // 5. No uncoupled cart in direct path
        if (hasUncoupledCartInPath(cart, targetDir)) return false;

        // 6. No solid block obstructing the next block in trajectory
        if (isPathBlocked(cart, targetDir)) return false;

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
        if (!isOnRail(cart)) return false;
        if (!isPlayerFacingParallelToRail(cart)) return false;

        // Must be fully stopped
        if (!canChangeDirection(cart)) return false;

        // Check the REVERSE direction for obstruction
        Direction targetDir = getTargetDirection(cart);
        if (targetDir == null) return true;
        Direction reverseDir = targetDir.getOpposite();

        if (hasUncoupledCartInPath(cart, reverseDir)) return false;
        if (isPathBlocked(cart, reverseDir)) return false;

        return true;
    }

    // ── Sub-checks ─────────────────────────────────────────────────────

    /** Check whether the cart's block position has a rail underneath. */
    public static boolean isOnRail(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        return state.getBlock() instanceof BaseRailBlock;
    }

    /**
     * Get the rail axis at the cart's current position.
     * Returns {@code null} if the cart is not on a rail.
     */
    @Nullable
    public static Direction.Axis getRailAxis(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        if (!(state.getBlock() instanceof BaseRailBlock rail)) return null;

        RailShape shape = state.getValue(rail.getShapeProperty());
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
        Entity passenger = cart.getFirstPassenger();
        if (passenger == null) return false;

        Direction.Axis railAxis = getRailAxis(cart);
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
        Entity passenger = cart.getFirstPassenger();
        if (passenger == null) return getRegisteredDirection(cart);

        Direction lookDir = Direction.fromYRot(passenger.getYRot());
        Direction.Axis railAxis = getRailAxis(cart);
        if (railAxis != null && lookDir.getAxis() != railAxis) {
            // Player not facing along rail — use registered direction
            return getRegisteredDirection(cart);
        }
        return lookDir;
    }

    /**
     * For trains: check whether another rider on the opposite end of
     * the train is providing acceleration input simultaneously.
     */
    public static boolean hasConflictingController(AbstractMinecart cart) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        if (train.size() <= 1) return false;

        CompoundTag myData = cart.getPersistentData();
        boolean myInput = myData.getBoolean(TrainManager.IS_ACCEL)
                || myData.getBoolean(TrainManager.IS_BACKWARD);

        if (!myInput) return false; // I'm not even trying to drive

        for (AbstractMinecart other : train) {
            if (other.getUUID().equals(cart.getUUID())) continue;
            CompoundTag otherData = other.getPersistentData();
            boolean otherInput = otherData.getBoolean(TrainManager.IS_ACCEL)
                    || otherData.getBoolean(TrainManager.IS_BACKWARD);
            if (otherInput && other.isVehicle()) {
                return true; // another rider is also trying to drive
            }
        }
        return false;
    }

    /**
     * Check for any uncoupled minecart sitting in the direct path
     * (the adjacent block in the given direction).
     * An "uncoupled" cart is one that is not a member of the same train.
     */
    public static boolean hasUncoupledCartInPath(AbstractMinecart cart, Direction dir) {
        BlockPos ahead = cart.blockPosition().relative(dir);
        AABB scanBox = new AABB(ahead).inflate(0.1);
        List<AbstractMinecart> nearby = cart.level().getEntitiesOfClass(
                AbstractMinecart.class, scanBox,
                other -> other != cart && other.isAlive());

        if (nearby.isEmpty()) return false;

        // Use the per-tick cached train list so indirect train members (e.g. cart C in
        // A→B→C when both B and C are at the adjacent block) are correctly recognised
        // as linked rather than being falsely flagged as uncoupled blockers.
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        for (AbstractMinecart other : nearby) {
            if (!train.contains(other)) return true;
        }
        return false;
    }

    /**
     * Check whether there is a solid non-rail block at the next block
     * position in the given direction that would obstruct the cart.
     * Only the forward direction is checked; the opposite is fine.
     */
    public static boolean isPathBlocked(AbstractMinecart cart, Direction dir) {
        BlockPos ahead = cart.blockPosition().relative(dir);
        BlockState stateAhead = cart.level().getBlockState(ahead);

        // If it's a rail, the path is clear
        if (stateAhead.getBlock() instanceof BaseRailBlock) return false;

        // If it's air or non-solid, path is clear
        if (stateAhead.isAir()) return false;
        if (!stateAhead.isSolidRender(cart.level(), ahead)) return false;

        // Also check one block up (ascending rails put the cart higher)
        BlockPos aheadUp = ahead.above();
        BlockState stateAbove = cart.level().getBlockState(aheadUp);
        if (stateAbove.getBlock() instanceof BaseRailBlock) return false;

        return true; // solid block with no rail — blocked
    }

    // ════════════════════════════════════════════════════════════════════
    //  Train position penalties and front-cart detection
    // ════════════════════════════════════════════════════════════════════

    // Per-tick cache: maps each cart UUID → whether it is the front cart of its train.
    // isAtFront() is called 4-5× per active train per tick from TrainManager, so this
    // eliminates the repeated O(n) travel-direction scan and Vec3 allocation.
    private static final Map<UUID, Boolean> FRONT_CACHE = new HashMap<>();
    private static long frontCacheTick = Long.MIN_VALUE;

    /** Generic speed multiplier when the controller is NOT at the front
     *  of the train (pushing from behind via chain tension).  Applied to
     *  player-driven carts and other types in any non-leading position. */
    public static final double CABOOSE_PENALTY = 0.70;

    /** BF carts are built to PULL — when not at the front they are
     *  pushing, which causes extra strain and a harsher penalty. */
    public static final double BF_PUSH_PENALTY = 0.50;

    /** Furnace carts are built to PUSH — when at the front (pulling)
     *  they lose efficiency.  Applied when the furnace cart controller
     *  is the leading cart. */
    public static final double FURNACE_PULL_PENALTY = 0.60;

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
        if (train.size() <= 1) return false;

        long gameTick = cart.level().getGameTime();
        if (gameTick != frontCacheTick) {
            FRONT_CACHE.clear();
            frontCacheTick = gameTick;
        }

        UUID cartId = cart.getUUID();
        Boolean cached = FRONT_CACHE.get(cartId);
        if (cached != null) return cached;

        // Find a moving cart to establish the travel direction (as plain doubles
        // to avoid Vec3 allocation).
        double travelDirX = 0, travelDirZ = 0;
        boolean moving = false;
        for (AbstractMinecart c : train) {
            Vec3 m = c.getDeltaMovement();
            double s = Math.sqrt(m.x * m.x + m.z * m.z);
            if (s > 0.005) {
                travelDirX = m.x / s;
                travelDirZ = m.z / s;
                moving = true;
                break;
            }
        }
        if (!moving) {
            // Stationary train — populate cache and return false for all carts
            for (AbstractMinecart c : train) FRONT_CACHE.put(c.getUUID(), false);
            return false;
        }

        // The cart with the largest projection on the travel axis is the front.
        AbstractMinecart front = train.get(0);
        double maxProj = front.getX() * travelDirX + front.getZ() * travelDirZ;
        for (int i = 1; i < train.size(); i++) {
            AbstractMinecart c = train.get(i);
            double proj = c.getX() * travelDirX + c.getZ() * travelDirZ;
            if (proj > maxProj) {
                maxProj = proj;
                front = c;
            }
        }

        // Populate the cache for every cart in the train in one pass
        UUID frontId = front.getUUID();
        for (AbstractMinecart c : train) {
            FRONT_CACHE.put(c.getUUID(), c.getUUID().equals(frontId));
        }
        return cartId.equals(frontId);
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
        BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        if (!(state.getBlock() instanceof BaseRailBlock rail)) return Slope.FLAT;

        RailShape shape = state.getValue(rail.getShapeProperty());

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
        BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        if (!(state.getBlock() instanceof BaseRailBlock rail)) return 1.0;

        RailShape shape = state.getValue(rail.getShapeProperty());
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

        // Use vanilla Direction.fromYRot to get the cardinal the player faces
        Direction lookDir = Direction.fromYRot(passenger.getYRot());

        // Snap to rail axis if on a rail
        BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        if (state.getBlock() instanceof BaseRailBlock rail) {
            RailShape shape = state.getValue(rail.getShapeProperty());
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
     *   <li><b>Furnace cart pulling</b> (front) — penalty; furnace carts
     *       excel at pushing, pulling is their weakness.</li>
     *   <li><b>Other carts pushing</b> — generic caboose penalty.</li>
     * </ul>
     *
     * @param controller the driving cart
     * @param train      ordered train list
     * @return multiplier in range (0, 1]
     */
    public static double getCruiseMultiplier(AbstractMinecart controller,
                                             List<AbstractMinecart> train) {
        boolean atFront = isAtFront(controller, train);

        if (controller instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity) {
            // BF carts: excel at pulling (front), penalized when pushing (not front)
            return atFront ? 1.0 : BF_PUSH_PENALTY;
        }

        if (controller instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart) {
            // Furnace carts: excel at pushing (not front), penalized when pulling (front)
            return atFront ? FURNACE_PULL_PENALTY : 1.0;
        }

        // Generic carts (player-driven): full power at front, penalty elsewhere
        return atFront ? 1.0 : CABOOSE_PENALTY;
    }

}
