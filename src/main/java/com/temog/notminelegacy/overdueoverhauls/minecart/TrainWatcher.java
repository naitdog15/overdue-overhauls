package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.SpeedLimitService;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TensionSettings;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsRegistry;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainTension;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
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
 *   <li><b>Emergency spacing</b> — relieve severe compression on a connected rail route.
 *       The final train solve owns ordinary spacing and velocity coherence.</li>
 *   <li><b>Unfueled engine freeze</b> — a {@link BlastFurnaceMinecartEntity}
 *       with no fuel that is part of a train and has no passengers
 *       is kept immobile (same as other idle carts).</li>
 * </ol>
 */
public final class TrainWatcher {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Reusable visited set (identity semantics) — cleared at each watchTrains() call. */
    private static final Set<AbstractMinecart> VISITED =
            Collections.newSetFromMap(new IdentityHashMap<>());

    /** Transient per-cart counters (formerly persistent NBT), keyed by cart UUID. */
    private static final class Counters {
        int seqViol;
        int chainIntegrity;
        int postSlopeCooldown;
    }

    private static final Map<UUID, Counters> COUNTERS = new HashMap<>();

    /** Tension-tear fatigue (ticks over the overload line) per link-front cart UUID; absent = 0. */
    private static final Map<UUID, Integer> FATIGUE = new HashMap<>();
    /** Last measured tension / (coupler limit) per link-front cart UUID (draft side only, 0 when slack). */
    private static final Map<UUID, Double> STRAIN = new HashMap<>();

    /** Tension-tear fatigue of the chain behind {@code frontId} (0 when none). For tests / HUD. */
    public static int getFatigue(UUID frontId) {
        return FATIGUE.getOrDefault(frontId, 0);
    }

    /** Last measured tension ratio (tension / draft limit) of the chain behind {@code frontId}. For tests / HUD. */
    public static double getStrain(UUID frontId) {
        return STRAIN.getOrDefault(frontId, 0.0);
    }

    private static Counters counters(AbstractMinecart cart) {
        return COUNTERS.computeIfAbsent(cart.getUUID(), k -> new Counters());
    }

    private TrainWatcher() {}

    /** Clear all static / transient watcher state (ServerStoppedEvent). */
    public static void resetAll() {
        VISITED.clear();
        COUNTERS.clear();
        FATIGUE.clear();
        STRAIN.clear();
        TensionFeedback.clear();
    }

    /** Forget the transient counters of a cart that left the level. */
    public static void forgetCart(UUID id) {
        COUNTERS.remove(id);
        FATIGUE.remove(id);
        STRAIN.remove(id);
    }

    /** Reset the pair violation counters of a front cart whose back link was just broken. */
    public static void resetPairCounters(UUID frontId) {
        FATIGUE.remove(frontId);
        STRAIN.remove(frontId);
        Counters c = COUNTERS.get(frontId);
        if (c != null) {
            c.seqViol = 0;
            c.chainIntegrity = 0;
        }
    }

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
            if (VISITED.contains(cart)) continue;

            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            if (train.size() <= 1) {
                VISITED.add(cart);
                continue; // solo cart — nothing to watch
            }

            // Mark every cart in this train as visited
            VISITED.addAll(train);

            // Compute slope status once per train — used by multiple systems below.
            boolean onSlope = GravityCoordinator.isTrainOnSlope(train);

            // ── 0. Chain integrity ALWAYS runs (even idle / no controller) ──
            // A break invalidates the list: skip every later stage this tick.
            if (enforceChainIntegrity(train, onSlope)) continue;

            // ── 1. Find controller — null means idle, freeze and skip ──
            AbstractMinecart controller = TrainManager.findController(cart);
            if (controller == null) {
                // Tension model: grade still loads the chains of a train nobody drives.
                if (!TrainPhysicsRegistry.tensionEnabled()) drainFatigue(train);
                else if (enforceDriverlessTear(train)) {
                    freezeTrain(train); // same carts, now two trains: both still stand
                    continue;
                }
                freezeTrain(train);
                continue;
            }

            // ── 3. Velocity coherence: cap non-controller cart speeds ──
            // Final route solve owns velocity coherence and routine spacing.

            // ── 4. Spacing enforcement pass ────────────────────────────
            enforceSpacing(train, controller);

            // ── 5. Sequence violation: break chain if a back cart overtakes front ──
            if (enforceSequenceOrder(train, onSlope)) continue;

            // ── 6. Opposing pull: split train if locked engines pull apart ──
            if (enforceOpposingPull(train)) continue;

            // ── 7. Tension tear: a coupler held over its overload line long enough snaps ──
            if (!TrainPhysicsRegistry.tensionEnabled()) drainFatigue(train);
            else if (enforceTensionTear(train)) continue;
        }
    }

    /**
     * Tension model: fatigue per chain from the solve cached during this tick's drive step (never the
     * post-governor result). Breaks only the chain with the highest overload ratio, one per train per tick.
     *
     * @return true when a link was broken (the train list is stale)
     */
    private static boolean enforceTensionTear(List<AbstractMinecart> train) {
        if (isDerailOrCrashTick(train)) {
            drainFatigue(train); // derail/crash paths own this tick: fatigue still decays, it never freezes
            return false;
        }
        TrainTension.Solution sol = TrainTension.peekDriveResult(train);
        if (sol == null) {
            drainFatigue(train);
            return false;
        }
        TensionSettings ts = TrainPhysicsRegistry.tension();
        double limit = sol.draftLimit();
        double[] tension = sol.result.tension;
        AbstractMinecart[] carts = sol.carts;
        if (limit <= 0.0 || tension.length != carts.length - 1) return false;
        boolean forward = carts[0] == train.get(0);

        int worst = accrueFatigue(carts, forward, tension, limit, ts);
        if (worst < 0) {
            TensionFeedback.tick(train, sol);
            return false;
        }
        return tearChain(carts, forward, worst, tension[worst] / limit);
    }

    /**
     * Tension tear for a train with no controller. There is no drive solve, so the load is the grade alone
     * ({@link TrainTension#restingTension}): a train straddling a crest strains its chains, one on flat or even
     * track does not and its fatigue decays as on any calm tick.
     *
     * @return true when a link was broken (the train list is stale)
     */
    private static boolean enforceDriverlessTear(List<AbstractMinecart> train) {
        if (isDerailOrCrashTick(train) || TrainTension.isLevel(train)) {
            drainFatigue(train);
            return false;
        }
        TensionSettings ts = TrainPhysicsRegistry.tension();
        AbstractMinecart[] carts = train.toArray(new AbstractMinecart[0]);
        double[] tension = TrainTension.restingTension(train);
        double limit = TrainTension.draftLimit(train);
        if (limit <= 0.0) {
            drainFatigue(train);
            return false;
        }
        drainFatigue(carts[carts.length - 1].getUUID()); // keys no link, e.g. left over from a re-link
        int worst = accrueFatigue(carts, true, tension, limit, ts);
        if (worst < 0) {
            TensionFeedback.tick(train, null);
            return false;
        }
        return tearChain(carts, true, worst, tension[worst] / limit);
    }

    private static boolean isDerailOrCrashTick(List<AbstractMinecart> train) {
        for (AbstractMinecart c : train) {
            if (CrashHandler.isDoomed(c) || TrainManager.isRailDetached(c)) return true;
        }
        return false;
    }

    /**
     * One tick of strain and fatigue for every chain. {@code tension[k]} joins {@code carts[k]} and
     * {@code carts[k + 1]}; {@code forward} is true when that array is in link order.
     *
     * @return index of the most overloaded chain that must tear now, or -1
     */
    private static int accrueFatigue(AbstractMinecart[] carts, boolean forward, double[] tension, double limit,
                                     TensionSettings ts) {
        int worst = -1;
        double worstRatio = 0.0;
        for (int k = 0; k < tension.length; k++) {
            UUID key = (forward ? carts[k] : carts[k + 1]).getUUID();
            double ratio = Math.max(0.0, tension[k]) / limit;
            STRAIN.put(key, ratio);
            int fatigue = FATIGUE.getOrDefault(key, 0);
            fatigue = ratio > ts.tearOverload() ? fatigue + 1 : Math.max(0, fatigue - 2);
            if (fatigue > 0) FATIGUE.put(key, fatigue); else FATIGUE.remove(key);
            boolean tears = fatigue >= ts.tearTicks()
                    || (ts.tearInstantRatio() > 0.0 && ratio > ts.tearInstantRatio());
            if (tears && ratio > worstRatio) {
                worst = k;
                worstRatio = ratio;
            }
        }
        return worst;
    }

    /** Break chain {@code worst} of {@link #accrueFatigue}. */
    private static boolean tearChain(AbstractMinecart[] carts, boolean forward, int worst, double worstRatio) {
        AbstractMinecart linkFront = forward ? carts[worst] : carts[worst + 1];
        AbstractMinecart linkBack = forward ? carts[worst + 1] : carts[worst];
        if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
            LOGGER.info("[OO Chain] Tension tear in {} at {}: chain {} (carts {} & {}) ratio {} fatigue {}",
                    linkFront.level().dimension().location(), linkFront.blockPosition(), worst,
                    linkFront.getId(), linkBack.getId(), worstRatio, getFatigue(linkFront.getUUID()));
        }
        return TrainManager.breakLink(linkFront, linkBack, TrainManager.BreakReason.TENSION,
                MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get());
    }

    /**
     * A tick that does not count toward a tear (tension off, derail/crash tick, no drive solve) still lets the
     * fatigue of every chain of the train decay at the same -2/tick as a calm tick, so near-tear fatigue
     * cannot survive a dismount or a derail and snap the first ordinary overload later.
     * Link keys are cart UUIDs of the train's carts (the front cart of each link, in either orientation).
     */
    private static void drainFatigue(List<AbstractMinecart> train) {
        if (FATIGUE.isEmpty() && STRAIN.isEmpty()) return;
        for (AbstractMinecart c : train) drainFatigue(c.getUUID());
    }

    private static void drainFatigue(UUID key) {
        STRAIN.remove(key); // strain is this tick's load ratio: a tick without a load reading has none
        Integer f = FATIGUE.get(key);
        if (f == null) return;
        int next = f - 2;
        if (next > 0) FATIGUE.put(key, next);
        else FATIGUE.remove(key);
    }

    /** Kill all horizontal velocity on every cart in the train. */
    private static void freezeTrain(List<AbstractMinecart> train) {
        // With IDLE_TRAIN_COAST the train coasts (DRIVERLESS_FRICTION) instead of being zeroed;
        // carts being pushed by an active powered rail keep their additive boost.
        boolean additiveRail = MinecartOverhaulConfig.IDLE_TRAIN_COAST.get()
                && MinecartOverhaulConfig.POWERED_RAIL_ADDITIVE_BOOST.get() > 0.0;
        for (AbstractMinecart c : train) {
            if (CrashHandler.isDoomed(c)) continue; // frozen by TrainManager until its break
            TrainManager.applyIdleVelocity(c, additiveRail && SpeedLimitService.isOnActivePoweredRail(c));
        }
    }

    /** Emergency compression relief; ordinary spacing belongs to the final train solve. */
    private static void enforceSpacing(List<AbstractMinecart> train,
                                        AbstractMinecart controller) {
        double targetDist = MinecartOverhaulConfig.TRAIN_CART_SPACING.get();

        // Find controller index
        int ctrlIdx = TrainManager.indexOf(train, controller);
        if (ctrlIdx < 0) return;

        // Enforce spacing for carts behind the controller
        for (int i = ctrlIdx + 1; i < train.size(); i++) {
            enforceCartPairSpacing(train.get(i), train.get(i - 1), targetDist);
        }

        // Enforce spacing for carts in front of the controller
        for (int i = ctrlIdx - 1; i >= 0; i--) {
            enforceCartPairSpacing(train.get(i), train.get(i + 1), targetDist);
        }
    }

    /** Relieve only emergency compression, retaining the slope and derail guards. */
    private static void enforceCartPairSpacing(AbstractMinecart follower,
                                                AbstractMinecart leader,
                                                double targetDist) {
        if (CrashHandler.isDoomed(follower) || !TrainManager.canSnapPair(follower, leader)) return;
        double gap = follower.position().distanceTo(leader.position());
        // This pass is emergency-only. S1 owns all ordinary compression and stretch.
        if (gap < 0.6 * targetDist && gap > 0.001
                && Math.abs(follower.getY() - leader.getY()) < 0.75) {
            TrainManager.recoverSpacing(follower, leader, targetDist);
        }
    }

    /** Overtake distance (blocks) along travel axis before it counts as a violation. */
    private static final double SEQ_OVERTAKE_THRESHOLD = 1.5;

    /** Number of consecutive violation ticks before the chain actually breaks. */
    private static final int SEQ_VIOLATION_GRACE_TICKS = 30;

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
    private static boolean enforceSequenceOrder(List<AbstractMinecart> train, boolean onSlope) {
        if (train.size() < 2) return false;

        // Slope glue: when any cart in the train is on a slope, Y-axis
        // position changes cause harmless position anomalies that look
        // like overtakes.  Skip sequence enforcement entirely and start a
        // cooldown that persists after the slope is left.
        AbstractMinecart lead = train.get(0);
        if (onSlope) {
            counters(lead).postSlopeCooldown = POST_SLOPE_COOLDOWN_TICKS;
            return false;
        }

        // Post-slope cooldown: after leaving a slope, residual positional
        // disarray can look like overtakes.  Wait for it to settle.
        Counters leadCounters = COUNTERS.get(lead.getUUID());
        if (leadCounters != null && leadCounters.postSlopeCooldown > 0) {
            leadCounters.postSlopeCooldown--;
            return false;
        }

        // Determine the train's travel direction from the lead cart
        Direction travelDir = DirectionController.getRegisteredDirection(train.get(0));
        double tdx = travelDir.getStepX();
        double tdz = travelDir.getStepZ();

        // Only check when the train is actually moving
        Vec3 leadMotion = train.get(0).getDeltaMovement();
        double leadSpeed = Math.sqrt(leadMotion.x * leadMotion.x + leadMotion.z * leadMotion.z);
        if (leadSpeed < 0.01) return false;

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

            Counters pairCounters = COUNTERS.isEmpty() ? null : COUNTERS.get(front.getUUID());
            int violTicks = pairCounters != null ? pairCounters.seqViol : 0;

            if (dot > SEQ_OVERTAKE_THRESHOLD) {
                violTicks++;
                counters(front).seqViol = violTicks;

                if (violTicks >= SEQ_VIOLATION_GRACE_TICKS) {
                    // ── Governor-clamp suppression ──────────────────
                    if (!MinecartOverhaulConfig.ALLOW_COUPLER_BREAK_FROM_GOVERNOR.get()
                            && (MotionGovernorFinalizer.wasClampedThisTick(front)
                             || MotionGovernorFinalizer.wasClampedThisTick(back))) {
                        counters(front).seqViol = 0;
                        if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                            LOGGER.info("[OO Chain] Sequence violation suppressed (governor clamp): carts {} & {}",
                                    front.getId(), back.getId());
                        }
                        continue;
                    }

                    // Sustained overtake — break the chain
                    if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                        LOGGER.info("[OO Chain] Sequence violation in {} at {}: cart {} overtook cart {} for {}t — breaking chain",
                                front.level().dimension().location(), front.blockPosition(),
                                back.getId(), front.getId(), violTicks);
                    }

                    counters(front).seqViol = 0;
                    TrainManager.breakLink(front, back, TrainManager.BreakReason.SEQUENCE,
                            MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get());

                    // Train structure changed — the list is stale for the rest of this tick
                    return true;
                }
            } else {
                // Not in violation — reset counter
                if (violTicks > 0 && pairCounters != null) {
                    pairCounters.seqViol = 0;
                }
            }
        }
        return false;
    }

    // ── Chain integrity ─────────────────────────────────────────────────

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
    private static boolean enforceChainIntegrity(List<AbstractMinecart> train, boolean onSlope) {
        if (train.size() < 2) return false;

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

            Counters pairCounters = COUNTERS.isEmpty() ? null : COUNTERS.get(front.getUUID());
            int ticks = pairCounters != null ? pairCounters.chainIntegrity : 0;

            if (violated) {
                ticks++;
                counters(front).chainIntegrity = ticks;

                if (ticks >= CHAIN_INTEGRITY_GRACE_TICKS) {
                    // ── Governor-clamp suppression ──────────────────
                    // If the config disallows coupler breaks from governor
                    // clamping, and either cart was clamped recently, suppress
                    // the break and just reset the counter.
                    if (!MinecartOverhaulConfig.ALLOW_COUPLER_BREAK_FROM_GOVERNOR.get()
                            && (MotionGovernorFinalizer.wasClampedThisTick(front)
                             || MotionGovernorFinalizer.wasClampedThisTick(back))) {
                        // Suppress break — reset grace counter
                        counters(front).chainIntegrity = 0;
                        if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                            LOGGER.info("[OO Chain] Integrity violation suppressed (governor clamp): carts {} & {}",
                                    front.getId(), back.getId());
                        }
                        continue;
                    }

                    if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
                        LOGGER.info("[OO Chain] Integrity violation in {} at {}: carts {} & {} separated"
                                        + " (dx={}, dy={}, dz={}) for {}t — breaking chain",
                                front.level().dimension().location(), front.blockPosition(),
                                front.getId(), back.getId(),
                                String.format("%.2f", dx),
                                String.format("%.2f", dy),
                                String.format("%.2f", dz),
                                ticks);
                    }

                    counters(front).chainIntegrity = 0;
                    TrainManager.breakLink(front, back, TrainManager.BreakReason.INTEGRITY,
                            MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get());

                    // Train structure changed — the list is stale for the rest of this tick
                    return true;
                }
            } else {
                if (ticks > 0 && pairCounters != null) {
                    pairCounters.chainIntegrity = 0;
                }
            }
        }
        return false;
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
     *   <li>Both end carts are fueled Blast Furnace engines
     *       ({@link BlastFurnaceMinecartEntity}) with a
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

        if (MinecartOverhaulConfig.DEBUG_COUPLER_BREAK.get()) {
            LOGGER.info("[OO Chain] Opposing pull in {} at {}: engines {} (dir={}) & {} (dir={}) pulling apart"
                            + " — breaking chain between carts {} & {}",
                    splitFront.level().dimension().location(), splitFront.blockPosition(),
                    first.getId(), firstDir, last.getId(), lastDir,
                    splitFront.getId(), splitBack.getId());
        }

        TrainManager.breakLink(splitFront, splitBack, TrainManager.BreakReason.OPPOSING_PULL,
                MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get());

        // Redistribute cruise speed to both engines so the new sub-trains
        // carry forward at the current travel speed rather than stalling.
        double currentBpt = TrainManager.getHorizontalSpeed(first);
        for (AbstractMinecart engine : new AbstractMinecart[]{first, last}) {
            CompoundTag eData = engine.getPersistentData();
            eData.putFloat(TrainManager.CRUISE_SPEED, (float) currentBpt);
            eData.putBoolean(TrainManager.CRUISE_ACTIVE, currentBpt > 0.001);
        }

        return true;
    }

    /**
     * Returns {@code true} if the cart is a fueled Blast Furnace engine
     * with a wrench-locked direction.
     */
    private static boolean isLockedFueledEngine(AbstractMinecart cart) {
        if (cart instanceof BlastFurnaceMinecartEntity bf) {
            return bf.isFueled() && bf.isDirectionLocked();
        }
        return false;
    }
}
