package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.PushContacts;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.Tag;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.*;

/**
 * Resolves physical collisions between adjacent carts in a train.
 * <p>
 * Vanilla minecart-to-minecart push is weak and mass-unaware.  This
 * resolver enforces a hard minimum separation between linked carts and
 * applies physics-based collision responses weighted by each cart's
 * mass, speed, and health.
 * <p>
 * Called once per tick from {@code MinecartTickHandler} after all
 * per-cart updates but before {@code TrainWatcher} invariant checks.
 *
 * <h3>Collision model</h3>
 * Each cart has a "collision strength" derived from:
 * <ul>
 *   <li><b>Mass</b> (dominant factor) — heavier carts resist displacement</li>
 *   <li><b>Speed</b> — faster carts carry more momentum</li>
 *   <li><b>Health fraction</b> — damaged carts are weaker in collisions</li>
 * </ul>
 * The weaker cart absorbs more of the rebound.  Carts with similar
 * strength "shunt" gently with minimal displacement.
 */
public final class TrainCollisionResolver {

    private TrainCollisionResolver() {}

    /** Reusable visited set — cleared at each resolveAllTrains() call. */
    private static final Set<UUID> VISITED = new HashSet<>();

    // ─── Tuning constants ──────────────────────────────────────────────

    /**
     * Minimum horizontal center-to-center distance (blocks) before two
     * carts are considered overlapping.  Vanilla minecart AABB width is
     * 0.98; two carts touching side-by-side = 0.98.  Using a slightly
     * larger value ensures carts are pushed apart before they visually
     * clip into each other.
     */
    private static final double MIN_SEPARATION = 1.1;

    /** Linked pairs with at least this vertical offset are on a slope and are skipped by the horizontal overlap resolver. */
    private static final double LINKED_SLOPE_DY = 0.75;

    /**
     * Maximum repulsion velocity that can be added in a single tick
     * (blocks/tick).  Prevents explosion-like separation.
     */
    private static final double MAX_REPULSION_BPT = 0.4;

    /**
     * Coefficient of restitution for similar-strength carts (shunt).
     * Low value = very little bounce.
     */
    private static final double RESTITUTION_MIN = 0.15;

    /**
     * Additional restitution for mismatched carts.  Scales linearly
     * with the strength disparity.
     */
    private static final double RESTITUTION_RANGE = 0.35;

    /** Ticks during which the same cart pair cannot initiate a second crash. */
    private static final long PAIR_CRASH_COOLDOWN_TICKS = 10L;

    // ─── Transient state (server thread only; reset via clearAll) ─────

    /** Pair key (min id, max id) -> game time of the last crash. */
    private static final Map<Long, Long> PAIR_CRASH_TICK = new HashMap<>();

    /** Ticks during which the same unlinked pair cannot bump (clang + shake) twice. */
    private static final long BUMP_COOLDOWN_TICKS = 6L;

    /** Smallest closing speed (b/s) of a sub-crash bump. */
    private static final double BUMP_MIN_SPEED_BPS = 6.0;

    /** Pair key (min id, max id) -> game time of the last bump. */
    private static final Map<Long, Long> PAIR_BUMP_TICK = new HashMap<>();

    /** Unlinked pairs already resolved on {@link #resolvedPairsTick}. */
    private static final Set<Long> RESOLVED_PAIRS = new HashSet<>();
    private static long resolvedPairsTick = Long.MIN_VALUE;

    /** Drop all transient state (server stop). */
    public static void clearAll() {
        VISITED.clear();
        PAIR_CRASH_TICK.clear();
        PAIR_BUMP_TICK.clear();
        RESOLVED_PAIRS.clear();
        resolvedPairsTick = Long.MIN_VALUE;
        PushContacts.clearAll();
    }

    private static long pairKey(AbstractMinecart a, AbstractMinecart b) {
        int lo = Math.min(a.getId(), b.getId());
        int hi = Math.max(a.getId(), b.getId());
        return ((long) lo << 32) | (hi & 0xFFFFFFFFL);
    }

    // ─── Public API ────────────────────────────────────────────────────

    /**
     * Process every train in the level, resolving cart-to-cart overlaps.
     *
     * @param allCarts all alive minecarts in the server level
     */
    public static void resolveAllTrains(Iterable<AbstractMinecart> allCarts) {
        VISITED.clear();

        for (AbstractMinecart cart : allCarts) {
            if (VISITED.contains(cart.getUUID())) continue;

            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            for (AbstractMinecart c : train) {
                VISITED.add(c.getUUID());
            }

            if (train.size() >= 2) {
                resolveTrainCollisions(train);
            }
        }
    }

    /**
     * Check whether two carts are linked neighbours in the same train.
     */
    public static boolean areLinked(AbstractMinecart a, AbstractMinecart b) {
        CompoundTag data = a.getPersistentData();
        UUID bId = b.getUUID();
        long msb = bId.getMostSignificantBits();
        long lsb = bId.getLeastSignificantBits();
        return tagIsUuid(data.get(TrainManager.BACK_LINK), msb, lsb)
                || tagIsUuid(data.get(TrainManager.FRONT_LINK), msb, lsb);
    }

    /**
     * Allocation-free {@code tag == putUUID(uuid)} test: an {@link IntArrayTag} of length 4
     * holding the UUID halves.  A missing or malformed tag never matches (as
     * {@code hasUUID} gates {@code getUUID} to null in {@link TrainManager}).
     */
    private static boolean tagIsUuid(Tag tag, long msb, long lsb) {
        if (!(tag instanceof IntArrayTag ia)) return false;
        int[] v = ia.getAsIntArray();
        return v.length == 4
                && v[0] == (int) (msb >> 32) && v[1] == (int) msb
                && v[2] == (int) (lsb >> 32) && v[3] == (int) lsb;
    }

    /**
     * Apply mass-based collision between two unlinked carts that overlap.
     * Used by the mixin push override for non-train cart-to-cart contacts.
     */
    public static void resolveUnlinkedPair(AbstractMinecart self,
                                            AbstractMinecart other) {
        if (!self.isAlive() || !other.isAlive()) return;
        if (self.noPhysics || other.noPhysics) return;
        if (self.isPassengerOfSameVehicle(other)) return;
        if (Math.abs(self.getY() - other.getY()) >= 1.0) return;

        // Both carts' push() call this for the same contact: resolve each pair once per tick.
        long now = self.level().getGameTime();
        if (now != resolvedPairsTick) {
            RESOLVED_PAIRS.clear();
            resolvedPairsTick = now;
        }
        if (!RESOLVED_PAIRS.add(pairKey(self, other))) return;

        double dx = other.getX() - self.getX();
        double dz = other.getZ() - self.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist >= MIN_SEPARATION) return;
        // Unchained pushing: a slow touch joins a push group (no snap, no bounce); a pair already in contact is
        // left to the group. Fast touches (bump / crash) fall through unchanged.
        if (PushContacts.handlePair(self, other)) return;
        resolveOverlap(self, other, dx, dz, dist, null,
                MinecartOverhaulConfig.CART_MAX_HEALTH.get(),
                MinecartOverhaulConfig.BLOCK_CRASH_SPEED_THRESHOLD.get(),
                MinecartOverhaulConfig.CRASH_DELTA_V_THRESHOLD.get());
    }

    // ─── Internals ─────────────────────────────────────────────────────

    private static void resolveTrainCollisions(List<AbstractMinecart> train) {
        // Two passes: the first may cascade compression down the train
        // (pushing B away from A can push B into C).  The second pass
        // cleans up overlap introduced by the first.
        // Config reads are hoisted out of the per-pair loop.
        final double maxHp = MinecartOverhaulConfig.CART_MAX_HEALTH.get();
        final double crashThreshold = MinecartOverhaulConfig.BLOCK_CRASH_SPEED_THRESHOLD.get();
        final double bumpDeltaV = MinecartOverhaulConfig.CRASH_DELTA_V_THRESHOLD.get();
        passes:
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < train.size() - 1; i++) {
                AbstractMinecart a = train.get(i);
                AbstractMinecart b = train.get(i + 1);

                // Linked pair on a slope: the spring measures the 3D gap, and the
                // horizontal gap legitimately shrinks below MIN_SEPARATION when
                // spacing is small (S < ~1.56 on a 45-degree incline).  Leave it
                // to the spring instead of fighting it.
                if (Math.abs(b.getY() - a.getY()) >= LINKED_SLOPE_DY) continue;

                double dx = b.getX() - a.getX();
                double dz = b.getZ() - a.getZ();
                double dist = Math.sqrt(dx * dx + dz * dz);

                double dy = b.getY() - a.getY();
                if (dist * dist + dy * dy < 1.0 && a.getBoundingBox().intersects(b.getBoundingBox())
                        && TrainManager.canSnapPair(a, b)) {
                    if (resolveOverlap(a, b, dx, dz, dist, train, maxHp, crashThreshold, bumpDeltaV)) {
                        break passes; // a crash executed — the train is broken up
                    }
                }
            }
        }
    }

    /**
     * Core collision resolution for an overlapping pair.
     *
     * @param a    first cart (lower index / front in train)
     * @param b    second cart (higher index / back in train)
     * @param dx   b.x - a.x
     * @param dz   b.z - a.z
     * @param dist horizontal distance between centers
     * @param train the shared train when {@code a}/{@code b} are linked neighbours
     *              ({@code a} = lower index), or {@code null} for an unlinked pair
     * @param maxHp          CART_MAX_HEALTH, read once by the caller
     * @param crashThreshold BLOCK_CRASH_SPEED_THRESHOLD, read once by the caller
     * @param bumpDeltaV     CRASH_DELTA_V_THRESHOLD, read once by the caller
     * @return {@code true} if a crash was executed
     */
    private static boolean resolveOverlap(AbstractMinecart a, AbstractMinecart b,
                                        double dx, double dz, double dist,
                                        List<AbstractMinecart> train,
                                        double maxHp, double crashThreshold, double bumpDeltaV) {
        if (!a.isAlive() || !b.isAlive()) return false;
        // A doomed cart (queued for its staggered break) is frozen: no push, no impulse, no crash.
        if (CrashHandler.isDoomed(a) || CrashHandler.isDoomed(b)) return false;

        // Degenerate case: carts stacked on same spot
        if (dist < 0.01) {
            // Push based on entity ID to get a consistent direction
            dx = (a.getId() < b.getId()) ? 0.1 : -0.1;
            dz = 0;
            dist = 0.1;
        }

        // Unit normal from A toward B
        double nx = dx / dist;
        double nz = dz / dist;

        double overlap = (train == null ? MIN_SEPARATION : 1.0) - dist;

        // ── Collision strength per cart ────────────────────────────────
        double massA = CartMass.getCartMass(a);
        double massB = CartMass.getCartMass(b);

        double healthFracA = Mth.clamp(TrainManager.getHealth(a) / maxHp, 0.1, 1.0);
        double healthFracB = Mth.clamp(TrainManager.getHealth(b) / maxHp, 0.1, 1.0);

        double speedA = TrainManager.getHorizontalSpeed(a) * 20.0; // b/s
        double speedB = TrainManager.getHorizontalSpeed(b) * 20.0;

        // Mass dominates; speed and health are secondary modifiers
        double strengthA = massA + speedA * 0.05 + healthFracA * 0.5;
        double strengthB = massB + speedB * 0.05 + healthFracB * 0.5;

        double totalStrength = strengthA + strengthB;
        if (totalStrength < 0.01) totalStrength = 1.0;

        // Ratio: weaker cart moves more (inverse of strength)
        double ratioA = strengthB / totalStrength;
        double ratioB = strengthA / totalStrength;

        // ── Position correction ────────────────────────────────────────
        // Full correction every tick — partial scaling allowed persistent overlap.
        double corrA = overlap * ratioA;
        double corrB = overlap * ratioB;

        boolean movedA = safeSetPos(a, a.getX() - nx * corrA, a.getY(), a.getZ() - nz * corrA);
        boolean movedB = safeSetPos(b, b.getX() + nx * corrB, b.getY(), b.getZ() + nz * corrB);

        if (train != null) {
            if (movedA) { TrainManager.noteSpacingSnap(a.getId()); a.hasImpulse = true; }
            if (movedB) { TrainManager.noteSpacingSnap(b.getId()); b.hasImpulse = true; }
        }

        // If one cart was blocked by a solid wall, transfer its share of
        // the correction to the other cart so the full overlap is resolved.
        if (!movedA && movedB) {
            safeSetPos(b, b.getX() + nx * corrA, b.getY(), b.getZ() + nz * corrA);
        } else if (movedA && !movedB) {
            safeSetPos(a, a.getX() - nx * corrB, a.getY(), a.getZ() - nz * corrB);
        }

        // ── Velocity impulse (only when carts are approaching) ─────────
        Vec3 velA = a.getDeltaMovement();
        Vec3 velB = b.getDeltaMovement();

        // Relative velocity along collision normal (negative = approaching)
        double relVelN = (velB.x - velA.x) * nx + (velB.z - velA.z) * nz;

        if (relVelN < 0) {
            double closingSpeedBps = Math.abs(relVelN) * 20.0;

            // ── High-speed collision crash ─────────────────────────────
            // If the closing speed exceeds the block-crash threshold,
            // trigger the full crash treatment (eject, fling, break).
            if (closingSpeedBps >= crashThreshold && mayInitiateCrash(a, b, train)) {
                if (CrashHandler.onCartCollisionCrash(a, b, closingSpeedBps,
                        strengthA, strengthB)) {
                    PAIR_CRASH_TICK.put(pairKey(a, b), a.level().getGameTime());
                    return true; // carts are being destroyed — skip the impulse
                }
                // Crash suppressed (slope): fall through to the normal clamped impulse.
            } else if (closingSpeedBps < crashThreshold) {
                bump(a, b, closingSpeedBps, bumpDeltaV);
            }

            // Carts closing in — apply impulse
            double strengthDiff = Math.abs(strengthA - strengthB) / totalStrength;
            double restitution = RESTITUTION_MIN + strengthDiff * RESTITUTION_RANGE;

            // Impulse magnitude from Newton's collision law with masses
            double invMassSum = 1.0 / massA + 1.0 / massB;
            double impulse = -(1.0 + restitution) * relVelN / invMassSum;

            double iaX = -(impulse / massA) * nx;
            double iaZ = -(impulse / massA) * nz;
            double ibX =  (impulse / massB) * nx;
            double ibZ =  (impulse / massB) * nz;

            // Clamp to prevent excessive repulsion
            iaX = clampMagnitude(iaX, MAX_REPULSION_BPT);
            iaZ = clampMagnitude(iaZ, MAX_REPULSION_BPT);
            ibX = clampMagnitude(ibX, MAX_REPULSION_BPT);
            ibZ = clampMagnitude(ibZ, MAX_REPULSION_BPT);

            applyImpulse(a, velA, velA.x + iaX, velA.z + iaZ);
            applyImpulse(b, velB, velB.x + ibX, velB.z + ibZ);
        }
        return false;
    }

    /**
     * Sub-crash bump between two carts that are not linked to anything: a short clang
     * and a shake on both, at most once per {@link #BUMP_COOLDOWN_TICKS} per pair.
     */
    private static void bump(AbstractMinecart a, AbstractMinecart b, double closingSpeedBps, double deltaVThreshold) {
        if (closingSpeedBps < Math.max(BUMP_MIN_SPEED_BPS, deltaVThreshold)) return;
        if (TrainManager.hasFrontLink(a) || TrainManager.hasBackLink(a)
                || TrainManager.hasFrontLink(b) || TrainManager.hasBackLink(b)) return;

        long now = a.level().getGameTime();
        Long key = pairKey(a, b);
        Long last = PAIR_BUMP_TICK.get(key);
        if (last != null && now - last < BUMP_COOLDOWN_TICKS) return;
        if (PAIR_BUMP_TICK.size() > 256) {
            PAIR_BUMP_TICK.values().removeIf(t -> now - t >= BUMP_COOLDOWN_TICKS);
        }
        PAIR_BUMP_TICK.put(key, now);

        float volume = (float) Math.min(0.2 + closingSpeedBps / 60.0, 0.6);
        a.level().playSound(null, (a.getX() + b.getX()) * 0.5, (a.getY() + b.getY()) * 0.5,
                (a.getZ() + b.getZ()) * 0.5, SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, volume, 1.4f);
        float shake = (float) Math.min(closingSpeedBps / 40.0, 0.5);
        MinecartNetwork.sendShake(a, shake);
        MinecartNetwork.sendShake(b, shake);
    }

    /** Set the new horizontal velocity; flag a hard decel for the governor if the cart slowed. */
    private static void applyImpulse(AbstractMinecart cart, Vec3 old, double newX, double newZ) {
        cart.setDeltaMovement(newX, old.y, newZ);
        if (newX * newX + newZ * newZ < old.x * old.x + old.z * old.z) {
            MotionGovernorFinalizer.markHardDecel(cart);
        }
    }

    /**
     * A pair may start a crash only once per {@link #PAIR_CRASH_COOLDOWN_TICKS}, and a
     * linked pair may not start one while any cart of its train has a wall crash
     * counting down (the wall crash will break the train itself).
     */
    private static boolean mayInitiateCrash(AbstractMinecart a, AbstractMinecart b,
                                            List<AbstractMinecart> train) {
        long now = a.level().getGameTime();
        Long last = PAIR_CRASH_TICK.get(pairKey(a, b));
        if (last != null && now - last < PAIR_CRASH_COOLDOWN_TICKS) return false;

        if (train != null) {
            for (AbstractMinecart c : train) {
                if (CrashHandler.hasPendingBlockCrash(c)) return false;
            }
        }
        if (PAIR_CRASH_TICK.size() > 256) {
            PAIR_CRASH_TICK.values().removeIf(t -> now - t >= PAIR_CRASH_COOLDOWN_TICKS);
        }
        return true;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Block-safe position helpers (used by this class, TrainManager,
    //  and TrainWatcher to prevent teleporting carts through blocks)
    // ════════════════════════════════════════════════════════════════════

    /**
     * Move a cart to (targetX, targetY, targetZ) only if the target
     * position is not inside a full solid block.  If the target IS inside
     * a solid block, the cart keeps its current position (correction is
     * simply skipped — the block acts as a wall).
     * <p>
     * <b>Ascending-rail exception</b>: if the target block or any of its
     * immediate neighbours has an ascending rail that leads toward the
     * target block from the cart's travel direction, the move is allowed.
     * This ensures carts can still enter elevation transitions normally.
     *
     * @return {@code true} if the cart was moved, {@code false} if blocked
     */
    public static boolean safeSetPos(AbstractMinecart cart,
                                      double targetX, double targetY, double targetZ) {
        Level level = cart.level();

        // A doomed cart stays where it is until its staggered break.
        if (CrashHandler.isDoomed(cart)) return false;

        // Check all blocks the cart's 0.98-wide footprint covers
        if (!isFootprintBlocked(level, targetX, targetY, targetZ)) {
            cart.setPos(targetX, targetY, targetZ);
            return true;
        }

        // Ascending-rail exception: if there's an ascending rail near the
        // target, this is a legitimate elevation transition — allow the move.
        BlockPos targetPos = BlockPos.containing(targetX, targetY, targetZ);
        if (hasAscendingRailTransition(level, targetX, targetY, targetZ, targetPos, cart)) {
            cart.setPos(targetX, targetY, targetZ);
            return true;
        }

        // Target is inside a solid block with no rail exception.
        // Don't move — the block acts as a hard wall.
        return false;
    }

    /**
     * Returns {@code true} if the cart's 0.98-wide footprint at the given
     * target coordinates overlaps any solid block.  Checks every block
     * position the footprint covers (up to 4 blocks at corners).
     */
    private static boolean isFootprintBlocked(Level level,
                                              double targetX, double targetY,
                                              double targetZ) {
        double halfWidth = 0.49;
        int minBX = (int) Math.floor(targetX - halfWidth);
        int maxBX = (int) Math.floor(targetX + halfWidth);
        int minBZ = (int) Math.floor(targetZ - halfWidth);
        int maxBZ = (int) Math.floor(targetZ + halfWidth);
        int bY    = (int) Math.floor(targetY);

        BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos();
        for (int bx = minBX; bx <= maxBX; bx++) {
            for (int bz = minBZ; bz <= maxBZ; bz++) {
                if (isSolidForCart(level, cell.set(bx, bY, bz),
                                   targetX, targetZ)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if the block at {@code pos} has a collision
     * shape that overlaps a cart centred at (targetX, ?, targetZ).
     */
    private static boolean isSolidForCart(Level level, BlockPos pos,
                                          double targetX, double targetZ) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return false;
        if (state.getBlock() instanceof BaseRailBlock) return false;

        VoxelShape shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) return false;
        if (shape.max(Direction.Axis.Y) < 0.5) return false; // short block like carpet

        double localX = targetX - pos.getX();
        double localZ = targetZ - pos.getZ();
        double halfWidth = 0.49;

        double shapeMinX = shape.min(Direction.Axis.X);
        double shapeMaxX = shape.max(Direction.Axis.X);
        double shapeMinZ = shape.min(Direction.Axis.Z);
        double shapeMaxZ = shape.max(Direction.Axis.Z);

        return (localX + halfWidth > shapeMinX && localX - halfWidth < shapeMaxX)
            && (localZ + halfWidth > shapeMinZ && localZ - halfWidth < shapeMaxZ);
    }

    /**
     * Returns {@code true} if the blocked move is a legitimate elevation
     * transition for the cart's direction of travel.  The move is allowed only if
     * <ul>
     *   <li>the target cell or the cell below it holds an ascending rail whose
     *       ascending axis equals the travel axis (either sense, so descents work), or</li>
     *   <li>every blocking solid is exactly the support block under such a rail.</li>
     * </ul>
     */
    private static boolean hasAscendingRailTransition(Level level,
                                                       double targetX, double targetY, double targetZ,
                                                       BlockPos targetPos, AbstractMinecart cart) {
        Direction travelDir = DirectionController.getRegisteredDirection(cart);
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

        if (isAscendingForDirection(level.getBlockState(targetPos), travelDir)) return true;
        if (isAscendingForDirection(level.getBlockState(m.set(targetPos).move(Direction.DOWN)), travelDir)) return true;

        // Blocking solids that are exactly the support under a matching ascending rail.
        double halfWidth = 0.49;
        int minBX = (int) Math.floor(targetX - halfWidth);
        int maxBX = (int) Math.floor(targetX + halfWidth);
        int minBZ = (int) Math.floor(targetZ - halfWidth);
        int maxBZ = (int) Math.floor(targetZ + halfWidth);
        int bY    = (int) Math.floor(targetY);

        boolean anyBlocked = false;
        for (int bx = minBX; bx <= maxBX; bx++) {
            for (int bz = minBZ; bz <= maxBZ; bz++) {
                if (!isSolidForCart(level, m.set(bx, bY, bz), targetX, targetZ)) continue;
                anyBlocked = true;
                if (!isAscendingForDirection(level.getBlockState(m.set(bx, bY + 1, bz)), travelDir)) {
                    return false;
                }
            }
        }
        return anyBlocked;
    }

    /**
     * Returns {@code true} if {@code state} is an ascending rail whose ascending
     * axis equals the axis of {@code dir}.  ASCENDING_NORTH/SOUTH run along Z,
     * ASCENDING_EAST/WEST along X; a cart travelling either way along that axis
     * climbs or descends it legitimately.
     */
    private static boolean isAscendingForDirection(BlockState state, Direction dir) {
        if (!(state.getBlock() instanceof BaseRailBlock rb)) return false;
        RailShape shape = state.getValue(rb.getShapeProperty());
        return switch (shape) {
            case ASCENDING_NORTH, ASCENDING_SOUTH -> dir.getAxis() == Direction.Axis.Z;
            case ASCENDING_EAST, ASCENDING_WEST -> dir.getAxis() == Direction.Axis.X;
            default -> false;
        };
    }

    /** Clamp a value's magnitude without changing its sign. */
    private static double clampMagnitude(double val, double max) {
        if (val > max) return max;
        if (val < -max) return -max;
        return val;
    }
}
