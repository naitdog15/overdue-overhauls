package com.temog.notminelegacy.overdueoverhauls.minecart;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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

    /**
     * Hard overlap threshold — if carts are closer than this, positional
     * snap is applied immediately regardless of physics.  Prevents the
     * "sitting inside" glitch.
     */
    private static final double HARD_OVERLAP = 0.6;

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
        UUID aBack = TrainManager.getBackLink(a);
        UUID aFront = TrainManager.getFrontLink(a);
        UUID bId = b.getUUID();
        return bId.equals(aBack) || bId.equals(aFront);
    }

    /**
     * Apply mass-based collision between two unlinked carts that overlap.
     * Used by the mixin push override for non-train cart-to-cart contacts.
     */
    public static void resolveUnlinkedPair(AbstractMinecart self,
                                            AbstractMinecart other) {
        double dx = other.getX() - self.getX();
        double dz = other.getZ() - self.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);

        if (dist >= MIN_SEPARATION) return;
        resolveOverlap(self, other, dx, dz, dist);
    }

    // ─── Internals ─────────────────────────────────────────────────────

    private static void resolveTrainCollisions(List<AbstractMinecart> train) {
        // Two passes: the first may cascade compression down the train
        // (pushing B away from A can push B into C).  The second pass
        // cleans up overlap introduced by the first.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < train.size() - 1; i++) {
                AbstractMinecart a = train.get(i);
                AbstractMinecart b = train.get(i + 1);

                double dx = b.getX() - a.getX();
                double dz = b.getZ() - a.getZ();
                double dist = Math.sqrt(dx * dx + dz * dz);

                if (dist < MIN_SEPARATION) {
                    resolveOverlap(a, b, dx, dz, dist);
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
     */
    private static void resolveOverlap(AbstractMinecart a, AbstractMinecart b,
                                        double dx, double dz, double dist) {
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

        double overlap = MIN_SEPARATION - dist;

        // ── Collision strength per cart ────────────────────────────────
        double massA = CartMass.getCartMass(a);
        double massB = CartMass.getCartMass(b);

        double maxHp = MinecartOverhaulConfig.CART_MAX_HEALTH.get();
        double healthFracA = Math.max(TrainManager.getHealth(a) / maxHp, 0.1);
        double healthFracB = Math.max(TrainManager.getHealth(b) / maxHp, 0.1);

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
            double crashThreshold = MinecartOverhaulConfig.BLOCK_CRASH_SPEED_THRESHOLD.get();
            if (closingSpeedBps >= crashThreshold) {
                CrashHandler.onCartCollisionCrash(a, b, closingSpeedBps,
                        strengthA, strengthB);
                return; // skip normal impulse — carts are being destroyed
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

            a.setDeltaMovement(velA.x + iaX, velA.y, velA.z + iaZ);
            b.setDeltaMovement(velB.x + ibX, velB.y, velB.z + ibZ);
        }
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

        // Check all blocks the cart's 0.98-wide footprint covers
        if (!isFootprintBlocked(level, targetX, targetY, targetZ)) {
            cart.setPos(targetX, targetY, targetZ);
            return true;
        }

        // Ascending-rail exception: if there's an ascending rail near the
        // target, this is a legitimate elevation transition — allow the move.
        BlockPos targetPos = BlockPos.containing(targetX, targetY, targetZ);
        if (hasAscendingRailTransition(level, targetPos, cart)) {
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

        for (int bx = minBX; bx <= maxBX; bx++) {
            for (int bz = minBZ; bz <= maxBZ; bz++) {
                if (isSolidForCart(level, new BlockPos(bx, bY, bz),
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
     * Returns {@code true} if there is an ascending rail at or adjacent to
     * {@code targetPos} that represents a valid elevation transition from
     * the cart's direction of travel.
     * <p>
     * For example, if the cart is travelling NORTH and the target block has
     * an ASCENDING_NORTH rail on top or beside it, the cart is entering a
     * slope — not hitting a wall.
     */
    private static boolean hasAscendingRailTransition(Level level, BlockPos targetPos,
                                                       AbstractMinecart cart) {
        Direction travelDir = DirectionController.getRegisteredDirection(cart);

        // Check positions where ascending rails would be during a transition:
        // - the target pos itself (cart entering base of slope)
        // - one block above target (ascending rail sits on the support block)
        // - the block the cart is coming from (ascending rail behind cart)
        BlockPos[] candidates = {
            targetPos,
            targetPos.above(),
            targetPos.relative(travelDir.getOpposite()),
            targetPos.relative(travelDir.getOpposite()).above(),
            targetPos.below(),
        };

        for (BlockPos checkPos : candidates) {
            BlockState state = level.getBlockState(checkPos);
            if (state.getBlock() instanceof BaseRailBlock rb) {
                RailShape shape = state.getValue(rb.getShapeProperty());
                if (isAscendingForDirection(shape, travelDir)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns {@code true} if the given rail shape is an ascending rail
     * that a cart travelling in {@code dir} would legitimately climb.
     * <p>
     * ASCENDING_NORTH means the rail rises toward north — a cart going
     * north climbs it.  A cart going south descends it (also valid).
     */
    private static boolean isAscendingForDirection(RailShape shape, Direction dir) {
        // Any ascending rail on or near the transition is a valid elevator.
        // Don't restrict to only the travel direction — a cart may be
        // approaching a slope from the side during a turn, and descending
        // carts also need to pass through.
        return shape == RailShape.ASCENDING_NORTH
            || shape == RailShape.ASCENDING_SOUTH
            || shape == RailShape.ASCENDING_EAST
            || shape == RailShape.ASCENDING_WEST;
    }

    /** Clamp a value's magnitude without changing its sign. */
    private static double clampMagnitude(double val, double max) {
        if (val > max) return max;
        if (val < -max) return -max;
        return val;
    }
}
