package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.SpeedLimitService;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.*;

/**
 * Centralized "watcher" that runs once per server tick to enforce
 * global train invariants that per-cart processing cannot guarantee.
 * <p>
 * Called from {@link com.temog.notminelegacy.overdueoverhauls.minecart.events.MinecartTickHandler}
 * after all individual cart ticks have been processed.
 * <p>
 * Responsibilities:
 * <ol>
 *   <li><b>Idle freeze</b> — any train with no engine and no passengers
 *       has every cart's horizontal velocity zeroed.</li>
 *   <li><b>Spacing enforcement</b> — after individual following runs,
 *       re-check every adjacent pair and hard-nudge carts that have
 *       drifted beyond a tight tolerance.</li>
 *   <li><b>Velocity coherence</b> — all non-controller carts in an active
 *       train are clamped so their speed never exceeds the controller's
 *       speed by more than a small margin, preventing carts from
 *       "rocketing" past the leader on slopes.</li>
 *   <li><b>Unfueled engine freeze</b> — a {@link BlastFurnaceMinecartEntity}
 *       with no fuel that is part of a train and has no passengers
 *       is kept immobile (same as other idle carts).</li>
 *   <li><b>Live tension</b> — when carts are added to or removed from a
 *       moving train, the controller's cruise speed is adjusted to
 *       reflect the new effective max.  Lighter trains speed up;
 *       heavier trains are clamped down.</li>
 * </ol>
 */
public final class TrainWatcher {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Reusable visited set — cleared at each watchTrains() call. */
    private static final Set<UUID> VISITED = new HashSet<>();

    private TrainWatcher() {}

    /**
     * Run the watcher logic for every loaded minecart in a single level.
     * Must be called <b>after</b> all per-cart ticks (TrainManager, crash,
     * collision) have finished for this tick.
     *
     * @param allCarts all alive minecarts in the level
     */
    public static void watchTrains(Iterable<AbstractMinecart> allCarts) {
        // Gather carts into their train groups.
        // Use a set of already-visited UUIDs to avoid processing the same
        // train multiple times.
        VISITED.clear();

        for (AbstractMinecart cart : allCarts) {
            if (VISITED.contains(cart.getUUID())) continue;

            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            if (train.size() <= 1) {
                VISITED.add(cart.getUUID());
                continue; // solo cart — nothing to watch
            }

            // Mark every cart in this train as visited
            for (AbstractMinecart c : train) {
                VISITED.add(c.getUUID());
            }

            // Compute slope status once per train — used by multiple systems below.
            boolean onSlope = GravityCoordinator.isTrainOnSlope(train);

            // ── 0. Chain integrity ALWAYS runs (even idle / no controller) ──
            enforceChainIntegrity(train, onSlope);

            // ── 1. Find controller — null means idle, freeze and skip ──
            AbstractMinecart controller = TrainManager.findController(cart);
            if (controller == null) {
                freezeTrain(train);
                continue;
            }

            // ── 3. Velocity coherence: cap non-controller cart speeds ──
            enforceVelocityCoherence(train, controller, onSlope);

            // ── 4. Spacing enforcement pass ────────────────────────────
            enforceSpacing(train, controller, onSlope);

            // ── 5. Sequence violation: break chain if a back cart overtakes front ──
            enforceSequenceOrder(train, onSlope);

            // ── 6. Opposing pull: split train if locked engines pull apart ──
            if (enforceOpposingPull(train)) continue;

            // ── 7. Live tension: adjust cruise when train size changes ──
            enforceLiveTension(train, controller);
        }
    }

    /** Kill all horizontal velocity on every cart in the train. */
    private static void freezeTrain(List<AbstractMinecart> train) {
        for (AbstractMinecart c : train) {
            Vec3 m = c.getDeltaMovement();
            if (Math.abs(m.x) > 0.0001 || Math.abs(m.z) > 0.0001) {
                c.setDeltaMovement(0, m.y, 0);
            }
        }
    }

    /**
     * Ensure no non-controller cart moves faster than the controller.
     * This prevents follower carts from rocketing ahead on slopes or
     * from leftover velocity from a prior tick.
     */
    private static void enforceVelocityCoherence(List<AbstractMinecart> train,
                                                   AbstractMinecart controller,
                                                   boolean onSlope) {
        double ctrlSpeed = TrainManager.getHorizontalSpeed(controller);
        // Allow a margin so the spring correction in followSpecificCart
        // can close gaps without being immediately clamped.
        // On slopes, gravity causes per-cart speed variation — wider margin.
        double margin = onSlope ? 0.5 : 0.25;
        // When governor is enabled, use failsafe ceiling instead of real cap
        // to avoid fighting with the finalizer.
        double capBpt = SpeedLimitService.isGovernorEnabled()
                ? SpeedLimitService.getFailsafeCapBpt()
                : SpeedLimitService.getCapBpt(controller);
        double speedCap = Math.min(ctrlSpeed + margin, capBpt);

        for (AbstractMinecart c : train) {
            if (c.getUUID().equals(controller.getUUID())) continue;
            double cSpeed = TrainManager.getHorizontalSpeed(c);
            if (cSpeed > speedCap && cSpeed > 0.001) {
                double scale = speedCap / cSpeed;
                Vec3 m = c.getDeltaMovement();
                c.setDeltaMovement(m.x * scale, m.y, m.z * scale);
            }
        }
    }

    /**
     * Second-pass spacing enforcement.  After the per-cart following has
     * already run, check every adjacent pair.  If any pair has drifted
     * beyond {@code targetDist + 0.4} blocks horizontally, directly
     * teleport the follower to the correct position behind its leader.
     * <p>
     * This is the "safety net" — the per-cart following should handle
     * most cases, but at extreme speeds or during chunk lag an extra
     * correction is necessary.
     */
    private static void enforceSpacing(List<AbstractMinecart> train,
                                        AbstractMinecart controller,
                                        boolean onSlope) {
        double targetDist = MinecartOverhaulConfig.TRAIN_CART_SPACING.get();
        double maxDrift = targetDist + 1.5;

        // On slopes, carts stagger vertically and horizontal distances
        // briefly spike.  Relax the drift tolerance to prevent teleport
        // fighting with slope physics.
        if (onSlope) {
            maxDrift = targetDist + 3.0;
        }

        // Find controller index
        int ctrlIdx = -1;
        for (int i = 0; i < train.size(); i++) {
            if (train.get(i).getUUID().equals(controller.getUUID())) {
                ctrlIdx = i;
                break;
            }
        }
        if (ctrlIdx < 0) return;

        // Enforce spacing for carts behind the controller
        for (int i = ctrlIdx + 1; i < train.size(); i++) {
            enforceCartPairSpacing(train.get(i), train.get(i - 1), targetDist, maxDrift);
        }

        // Enforce spacing for carts in front of the controller
        for (int i = ctrlIdx - 1; i >= 0; i--) {
            enforceCartPairSpacing(train.get(i), train.get(i + 1), targetDist, maxDrift);
        }
    }

    /**
     * If {@code follower} is too far from or too close to {@code leader},
     * correct its position.  The "too close" case prevents carts from
     * overlapping during Y-axis transitions.
     */
    private static void enforceCartPairSpacing(AbstractMinecart follower,
                                                AbstractMinecart leader,
                                                double targetDist,
                                                double maxDrift) {
        double dx = leader.getX() - follower.getX();
        double dz = leader.getZ() - follower.getZ();
        double horizDist = Math.sqrt(dx * dx + dz * dz);

        // Too far apart — teleport toward leader.
        // Uses raw setPos (not safeSetPos) — the leader is on a valid
        // rail and snapping behind it should always be safe.  safeSetPos
        // was blocking legitimate slope teleports, causing trains to
        // drift apart and eventually break.
        if (horizDist > maxDrift && horizDist > 0.001) {
            double dirX = dx / horizDist;
            double dirZ = dz / horizDist;
            double snapX = leader.getX() - dirX * targetDist;
            double snapZ = leader.getZ() - dirZ * targetDist;
            follower.setPos(snapX, leader.getY(), snapZ);
            Vec3 lm = leader.getDeltaMovement();
            follower.setDeltaMovement(lm.x, follower.getDeltaMovement().y, lm.z);
        }

        // Too close — push follower away from leader to prevent overlap.
        // Minimum separation = 60% of target distance.
        double minDist = targetDist * 0.6;
        if (horizDist < minDist && horizDist > 0.001) {
            double dirX = dx / horizDist;
            double dirZ = dz / horizDist;
            double pushX = leader.getX() - dirX * targetDist;
            double pushZ = leader.getZ() - dirZ * targetDist;
            TrainCollisionResolver.safeSetPos(follower, pushX, follower.getY(), pushZ);
        }
    }

    /** NBT key for tracking how many consecutive ticks a pair has been in violation. */
    private static final String SEQ_VIOLATION_TICKS = "OO_SeqViolTicks";

    /** NBT key for previous train size (stored on the controller). */
    private static final String PREV_TRAIN_SIZE = "OO_PrevTrainSize";

    /** Overtake distance (blocks) along travel axis before it counts as a violation. */
    private static final double SEQ_OVERTAKE_THRESHOLD = 1.5;

    /** Number of consecutive violation ticks before the chain actually breaks. */
    private static final int SEQ_VIOLATION_GRACE_TICKS = 30;

    /** NBT key for post-slope cooldown tick counter (suppress seq check). */
    private static final String POST_SLOPE_COOLDOWN = "OO_PostSlopeCooldown";

    /** Ticks after leaving a slope before sequence checks resume. */
    private static final int POST_SLOPE_COOLDOWN_TICKS = 20;

    /**
     * Check every adjacent pair in the train for sequence violations.
     * If a cart overtakes its neighbour (their physical order flips relative
     * to travel direction) and stays that way for
     * {@link #SEQ_VIOLATION_GRACE_TICKS} consecutive ticks, the chain breaks.
     * <p>
     * The chain-order list from {@code getTrainCarts} may run with OR against
     * the physical travel direction depending on which end the engine is at,
     * so we first determine the orientation before comparing.
     */
    private static void enforceSequenceOrder(List<AbstractMinecart> train, boolean onSlope) {
        if (train.size() < 2) return;

        // Slope glue: when any cart in the train is on a slope, Y-axis
        // position changes cause harmless position anomalies that look
        // like overtakes.  Skip sequence enforcement entirely and start a
        // cooldown that persists after the slope is left.
        AbstractMinecart lead = train.get(0);
        if (onSlope) {
            lead.getPersistentData().putInt(POST_SLOPE_COOLDOWN, POST_SLOPE_COOLDOWN_TICKS);
            return;
        }

        // Post-slope cooldown: after leaving a slope, residual positional
        // disarray can look like overtakes.  Wait for it to settle.
        int cooldown = lead.getPersistentData().getInt(POST_SLOPE_COOLDOWN);
        if (cooldown > 0) {
            lead.getPersistentData().putInt(POST_SLOPE_COOLDOWN, cooldown - 1);
            return;
        }

        // Determine the train's travel direction from the lead cart
        Direction travelDir = DirectionController.getRegisteredDirection(train.get(0));
        double tdx = travelDir.getStepX();
        double tdz = travelDir.getStepZ();

        // Only check when the train is actually moving
        Vec3 leadMotion = train.get(0).getDeltaMovement();
        double leadSpeed = Math.sqrt(leadMotion.x * leadMotion.x + leadMotion.z * leadMotion.z);
        if (leadSpeed < 0.01) return;

        // Determine whether chain order matches physical travel direction.
        // If train[0] is physically at the front of travel, the vector from
        // train[0] to train[last] should point AGAINST the travel direction
        // (last cart is behind). If it points WITH travel, chain order is
        // reversed relative to physical direction and we need to flip our check.
        AbstractMinecart first = train.get(0);
        AbstractMinecart last = train.get(train.size() - 1);
        double orderDot = (last.getX() - first.getX()) * tdx + (last.getZ() - first.getZ()) * tdz;
        // orderDot < 0 → last is behind first in travel → chain order matches travel
        // orderDot > 0 → last is ahead of first in travel → chain order is reversed
        // If reversed, a positive per-pair dot is normal, and a NEGATIVE dot > threshold is overtake
        double sign = orderDot < 0 ? 1.0 : -1.0;

        for (int i = 0; i < train.size() - 1; i++) {
            AbstractMinecart front = train.get(i);
            AbstractMinecart back = train.get(i + 1);

            // Vector from lower-index cart to higher-index cart
            double dx = back.getX() - front.getX();
            double dz = back.getZ() - front.getZ();

            // Project onto travel direction, adjusted for chain orientation
            double dot = (dx * tdx + dz * tdz) * sign;

            int violTicks = front.getPersistentData().getInt(SEQ_VIOLATION_TICKS);

            if (dot > SEQ_OVERTAKE_THRESHOLD) {
                violTicks++;
                front.getPersistentData().putInt(SEQ_VIOLATION_TICKS, violTicks);

                if (violTicks >= SEQ_VIOLATION_GRACE_TICKS) {
                    // ── Governor-clamp suppression ──────────────────
                    if (!MinecartOverhaulConfig.ALLOW_COUPLER_BREAK_FROM_GOVERNOR.get()
                            && (MotionGovernorFinalizer.wasClampedThisTick(front)
                             || MotionGovernorFinalizer.wasClampedThisTick(back))) {
                        front.getPersistentData().remove(SEQ_VIOLATION_TICKS);
                        if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                            LOGGER.info("[OO Chain] Sequence violation suppressed (governor clamp): carts {} & {}",
                                    front.getId(), back.getId());
                        }
                        continue;
                    }

                    // Sustained overtake — break the chain
                    LOGGER.info("[OO Chain] Sequence violation: cart {} overtook cart {} for {}t — breaking chain",
                            back.getId(), front.getId(), violTicks);

                    front.getPersistentData().remove(SEQ_VIOLATION_TICKS);
                    TrainManager.unlinkBack(front);

                    // Drop chain between the two carts
                    if (MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get()) {
                        double midX = (front.getX() + back.getX()) / 2.0;
                        double midY = (front.getY() + back.getY()) / 2.0;
                        double midZ = (front.getZ() + back.getZ()) / 2.0;
                        net.minecraft.world.entity.item.ItemEntity drop = new net.minecraft.world.entity.item.ItemEntity(
                                front.level(), midX, midY, midZ, new ItemStack(Items.CHAIN));
                        front.level().addFreshEntity(drop);
                    }

                    front.level().playSound(null, front.blockPosition(),
                            SoundEvents.CHAIN_BREAK, SoundSource.BLOCKS, 1.0f, 1.0f);

                    MinecartNetwork.sendLinkSync(front);
                    MinecartNetwork.sendLinkSync(back);

                    // Train structure changed — stop checking further pairs this tick
                    break;
                }
            } else {
                // Not in violation — reset counter
                if (violTicks > 0) {
                    front.getPersistentData().remove(SEQ_VIOLATION_TICKS);
                }
            }
        }
    }

    // ── Chain integrity ─────────────────────────────────────────────────

    /** NBT key for per-pair chain integrity violation tick counter. */
    private static final String CHAIN_INTEGRITY_TICKS = "OO_ChainIntegrityTicks";

    /** Base per-axis distance (blocks) beyond which the chain is considered
     *  compromised.  Scaled up by {@link #chainBreakLimit} for longer trains. */
    private static final double CHAIN_BREAK_AXIS_LIMIT = 3.0;

    /** Additional per-axis tolerance per cart beyond 2 in the train.
     *  A 7-cart train gets +2.5 blocks (3.0 + 2.5 = 5.5 limit). */
    private static final double CHAIN_BREAK_PER_EXTRA_CART = 0.5;

    /** Relaxed horizontal limit on slopes where stagger is expected. */
    private static final double CHAIN_BREAK_AXIS_LIMIT_SLOPE = 5.0;

    /** Consecutive violation ticks before the chain actually snaps. */
    private static final int CHAIN_INTEGRITY_GRACE_TICKS = 15;

    /**
     * Per-tick check of every adjacent pair in the train.  If any single
     * axis distance (|dx|, |dy|, or |dz|) exceeds the chain-break limit
     * for {@link #CHAIN_INTEGRITY_GRACE_TICKS} consecutive ticks, the
     * chain between the pair is broken (item drop + sound + sync).
     * <p>
     * On slopes, the Y-axis check is skipped entirely (carts stagger
     * vertically by design) and the horizontal limit is relaxed.
     */
    private static void enforceChainIntegrity(List<AbstractMinecart> train, boolean onSlope) {
        if (train.size() < 2) return;

        // Scale limit with train size — longer trains have more natural flex
        int extraCarts = Math.max(0, train.size() - 2);
        double baseLimit = CHAIN_BREAK_AXIS_LIMIT + extraCarts * CHAIN_BREAK_PER_EXTRA_CART;
        double axisLimit = onSlope ? Math.max(CHAIN_BREAK_AXIS_LIMIT_SLOPE, baseLimit) : baseLimit;

        for (int i = 0; i < train.size() - 1; i++) {
            AbstractMinecart front = train.get(i);
            AbstractMinecart back  = train.get(i + 1);

            double dx = Math.abs(front.getX() - back.getX());
            double dy = Math.abs(front.getY() - back.getY());
            double dz = Math.abs(front.getZ() - back.getZ());

            // On slopes, ignore Y-axis — carts stagger vertically by design
            boolean violated = dx > axisLimit
                            || (!onSlope && dy > axisLimit)
                            || dz > axisLimit;

            int ticks = front.getPersistentData().getInt(CHAIN_INTEGRITY_TICKS);

            if (violated) {
                ticks++;
                front.getPersistentData().putInt(CHAIN_INTEGRITY_TICKS, ticks);

                if (ticks >= CHAIN_INTEGRITY_GRACE_TICKS) {
                    // ── Governor-clamp suppression ──────────────────
                    // If the config disallows coupler breaks from governor
                    // clamping, and either cart was clamped recently, suppress
                    // the break and just reset the counter.
                    if (!MinecartOverhaulConfig.ALLOW_COUPLER_BREAK_FROM_GOVERNOR.get()
                            && (MotionGovernorFinalizer.wasClampedThisTick(front)
                             || MotionGovernorFinalizer.wasClampedThisTick(back))) {
                        // Suppress break — reset grace counter
                        front.getPersistentData().remove(CHAIN_INTEGRITY_TICKS);
                        if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                            LOGGER.info("[OO Chain] Integrity violation suppressed (governor clamp): carts {} & {}",
                                    front.getId(), back.getId());
                        }
                        continue;
                    }

                    LOGGER.info("[OO Chain] Integrity violation: carts {} & {} separated"
                                    + " (dx={}, dy={}, dz={}) for {}t — breaking chain",
                            front.getId(), back.getId(),
                            String.format("%.2f", dx),
                            String.format("%.2f", dy),
                            String.format("%.2f", dz),
                            ticks);

                    front.getPersistentData().remove(CHAIN_INTEGRITY_TICKS);
                    TrainManager.unlinkBack(front);

                    if (MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get()) {
                        double midX = (front.getX() + back.getX()) / 2.0;
                        double midY = (front.getY() + back.getY()) / 2.0;
                        double midZ = (front.getZ() + back.getZ()) / 2.0;
                        net.minecraft.world.entity.item.ItemEntity drop =
                                new net.minecraft.world.entity.item.ItemEntity(
                                        front.level(), midX, midY, midZ,
                                        new ItemStack(Items.CHAIN));
                        front.level().addFreshEntity(drop);
                    }

                    front.level().playSound(null, front.blockPosition(),
                            SoundEvents.CHAIN_BREAK, SoundSource.BLOCKS, 1.0f, 1.0f);

                    MinecartNetwork.sendLinkSync(front);
                    MinecartNetwork.sendLinkSync(back);

                    // Train structure changed — stop checking further pairs this tick
                    break;
                }
            } else {
                if (ticks > 0) {
                    front.getPersistentData().remove(CHAIN_INTEGRITY_TICKS);
                }
            }
        }
    }

    // ── Opposing pull detection ───────────────────────────────────────

    /**
     * Detects when two direction-locked engine carts at opposite ends of a
     * train are pulling <em>away</em> from each other, and splits the train
     * at the center chain.
     * <p>
     * Requirements for a split:
     * <ol>
     *   <li>Train has ≥ 4 carts (each resulting sub-train must have &gt; 1 cart).</li>
     *   <li>Both end carts are fueled engines ({@link BlastFurnaceMinecartEntity}
     *       or {@link OOFurnaceMinecart}) with a
     *       {@linkplain DirectionLockable locked direction}.</li>
     *   <li>The two locked directions point <em>away</em> from the train
     *       center — i.e. the front engine's registered direction points
     *       towards the front, and the back engine's points towards the
     *       back (the engines are pulling apart).</li>
     * </ol>
     *
     * @return {@code true} if a split occurred (caller should skip
     *         further processing for this train this tick)
     */
    private static boolean enforceOpposingPull(List<AbstractMinecart> train) {
        // Need at least 4 carts so both sub-trains have >1 cart after split.
        if (train.size() < 4) return false;

        AbstractMinecart first = train.get(0);
        AbstractMinecart last  = train.get(train.size() - 1);

        // Both ends must be direction-locked fueled engines
        if (!isLockedFueledEngine(first) || !isLockedFueledEngine(last)) return false;

        Direction firstDir = DirectionController.getRegisteredDirection(first);
        Direction lastDir  = DirectionController.getRegisteredDirection(last);

        // The directions must be opposite (pointing away from each other)
        if (firstDir != lastDir.getOpposite()) return false;

        // Now verify they are actually pulling APART (outward from the
        // train).  Compute the vector from first to last.  If first's
        // direction points AWAY from last (opposite to the first→last
        // vector) then first is pulling outward.  Same check for last.
        double dx = last.getX() - first.getX();
        double dz = last.getZ() - first.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < 0.01) return false;

        // Dot of first's direction with the first→last vector.
        // If negative, first is pulling away from last (outward).
        double firstDot = firstDir.getStepX() * dx + firstDir.getStepZ() * dz;
        if (firstDot >= 0) return false; // first is pulling toward last, not away

        // Break at the center (or closest-to-center) chain link.
        // Chain pairs are between train[i] and train[i+1] for i in [0..size-2].
        // Center pair index = (size - 1) / 2 (integer division, rounds down for
        // even-length trains, giving the link just before the midpoint).
        int splitIdx = (train.size() - 1) / 2;
        AbstractMinecart splitFront = train.get(splitIdx);
        AbstractMinecart splitBack  = train.get(splitIdx + 1);

        LOGGER.info("[OO Chain] Opposing pull: engines {} (dir={}) & {} (dir={}) pulling apart"
                        + " — breaking chain between carts {} & {}",
                first.getId(), firstDir, last.getId(), lastDir,
                splitFront.getId(), splitBack.getId());

        TrainManager.unlinkBack(splitFront);

        // Redistribute cruise speed to both engines so the new sub-trains
        // carry forward at the current travel speed rather than stalling.
        double currentBpt = TrainManager.getHorizontalSpeed(first);
        for (AbstractMinecart engine : new AbstractMinecart[]{first, last}) {
            CompoundTag eData = engine.getPersistentData();
            eData.putFloat(TrainManager.CRUISE_SPEED, (float) currentBpt);
            eData.putBoolean(TrainManager.CRUISE_ACTIVE, currentBpt > 0.001);
        }

        // Drop chain item at the split point
        if (MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get()) {
            double midX = (splitFront.getX() + splitBack.getX()) / 2.0;
            double midY = (splitFront.getY() + splitBack.getY()) / 2.0;
            double midZ = (splitFront.getZ() + splitBack.getZ()) / 2.0;
            net.minecraft.world.entity.item.ItemEntity drop =
                    new net.minecraft.world.entity.item.ItemEntity(
                            splitFront.level(), midX, midY, midZ,
                            new ItemStack(Items.CHAIN));
            splitFront.level().addFreshEntity(drop);
        }

        splitFront.level().playSound(null, splitFront.blockPosition(),
                SoundEvents.CHAIN_BREAK, SoundSource.BLOCKS, 1.0f, 1.0f);

        MinecartNetwork.sendLinkSync(splitFront);
        MinecartNetwork.sendLinkSync(splitBack);

        return true;
    }

    /**
     * Returns {@code true} if the cart is a fueled engine (BF or Furnace)
     * with a wrench-locked direction.
     */
    private static boolean isLockedFueledEngine(AbstractMinecart cart) {
        if (cart instanceof BlastFurnaceMinecartEntity bf) {
            return bf.isFueled() && bf.isDirectionLocked();
        }
        if (cart instanceof OOFurnaceMinecart fm) {
            return fm.isPushFueled() && fm.isDirectionLocked();
        }
        return false;
    }

    // ── Live tension ───────────────────────────────────────────────────

    /**
     * When the train size changes mid-travel (carts linked or unlinked),
     * adjust the controller's cruise speed to match the new weight.
     * <ul>
     *   <li><b>Train got lighter</b> (carts removed): scale cruise speed
     *       up by the ratio of the old weight penalty to the new one,
     *       capped at the new effective max.</li>
     *   <li><b>Train got heavier</b> (carts added): clamp cruise speed
     *       down to the new effective max so the engine doesn't
     *       exceed what it can pull.</li>
     * </ul>
     */
    private static void enforceLiveTension(List<AbstractMinecart> train,
                                            AbstractMinecart controller) {
        CompoundTag data = controller.getPersistentData();
        int currentSize = train.size();
        int prevSize = data.getInt(PREV_TRAIN_SIZE);

        if (prevSize == 0) {
            // First tick tracking this controller — just store and return
            data.putInt(PREV_TRAIN_SIZE, currentSize);
            return;
        }

        if (currentSize == prevSize) return; // no change

        float cruiseSpeed = data.getFloat(TrainManager.CRUISE_SPEED);
        boolean cruiseActive = data.getBoolean(TrainManager.CRUISE_ACTIVE);
        if (!cruiseActive || cruiseSpeed < 0.001f) {
            // Not cruising — just update the stored size
            data.putInt(PREV_TRAIN_SIZE, currentSize);
            return;
        }

        double penaltyPct = MinecartOverhaulConfig.WEIGHT_SPEED_PENALTY.get() / 100.0;

        // Compute old and new weight multipliers (same formula as getEffectiveMaxSpeed)
        double oldMul = prevSize > 1
                ? Math.max(1.0 - penaltyPct * (prevSize - 1), 0.2) : 1.0;
        double newMul = currentSize > 1
                ? Math.max(1.0 - penaltyPct * (currentSize - 1), 0.2) : 1.0;

        // New effective max in b/tick
        double newEffMaxBpt = (MinecartOverhaulConfig.MAX_SPEED.get() / 20.0) * newMul;

        if (currentSize < prevSize) {
            // Train got lighter — scale cruise up proportionally
            double ratio = newMul / oldMul;
            float adjusted = (float) Math.min(cruiseSpeed * ratio, newEffMaxBpt);
            data.putFloat(TrainManager.CRUISE_SPEED, adjusted);
            LOGGER.debug("[OO Tension] Train lightened {}->{} carts, cruise {}->{} b/t",
                    prevSize, currentSize, cruiseSpeed, adjusted);
        } else {
            // Train got heavier — clamp cruise down to new effective max
            if (cruiseSpeed > newEffMaxBpt) {
                data.putFloat(TrainManager.CRUISE_SPEED, (float) newEffMaxBpt);
                LOGGER.debug("[OO Tension] Train heavier {}->{} carts, cruise clamped {}->{} b/t",
                        prevSize, currentSize, cruiseSpeed, (float) newEffMaxBpt);
            }
        }

        data.putInt(PREV_TRAIN_SIZE, currentSize);
    }
}
