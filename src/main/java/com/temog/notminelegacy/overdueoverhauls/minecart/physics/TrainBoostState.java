package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.RailQueries;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-train powered-rail streak tracking and boosted-mode state.
 * <p>
 * Updated once per tick per train (keyed by lead cart UUID).
 * When a train's lead cart advances onto consecutive distinct powered rails,
 * the streak count increments.  Once the streak reaches the configurable
 * threshold ({@link MinecartOverhaulConfig#BOOST_STREAK_THRESHOLD}), the
 * train enters "boosted mode" and the speed cap rises from the profile base
 * cap to the profile powered cap.
 * <p>
 * Only genuine powered rails count: activator rails never advance the streak.
 * <p>
 * The streak resets on:
 * <ul>
 *   <li>More than {@link MinecartOverhaulConfig#BOOST_STREAK_GRACE_RAILS}
 *       consecutive distinct non-powered rail positions (normal rail, unpowered
 *       powered rail, activator rail, etc.) are crossed; only powered rails
 *       increment the streak</li>
 *   <li>Speed drops to effectively zero (&lt; 0.5 bps)</li>
 *   <li>Travel direction flips to the exact opposite of the previous one
 *       (curves, which only turn the direction by 90 degrees, do not reset it)</li>
 *   <li>Cart is off-rail (derail / teleport snap)</li>
 * </ul>
 */
public final class TrainBoostState {

    private TrainBoostState() {}

    private static final Logger LOGGER = LoggerFactory.getLogger("OO_BoostState");

    // ── Per-train state ────────────────────────────────────────────────

    private static final Map<UUID, BoostEntry> STATE = new HashMap<>();
    private static long lastGcTick = -1;
    private static final Set<UUID> VISITED_UPDATE = new HashSet<>();

    /** Per-tick cache of {@link #isOnUnpoweredPoweredRail} results, keyed by cart UUID. */
    private static final Map<UUID, Boolean> UNPOWERED_CACHE = new HashMap<>();
    private static long unpoweredCacheTick = Long.MIN_VALUE;

    /** Set during {@link #updateAll} when any train of the processed dimension is in brake-hold. */
    private static boolean anyBrakeHold = false;

    static final class BoostEntry {
        /** Number of consecutive distinct powered rails the lead cart has crossed. */
        int streakCount;
        /** Whether the train is currently in boosted mode (streak >= threshold). */
        boolean boosted;
        /** Block position (as long) of the last powered rail counted towards the streak. */
        long lastRailPosKey;
        /** Consecutive distinct non-powered rail positions crossed since the last powered rail. */
        int plainRailCount;
        /** Block position (as long) of the last non-powered rail position counted. */
        long lastPlainRailKey;
        /** 2D direction ordinal of the last detected travel direction (-1 = unknown). */
        int lastDirOrdinal = -1;
        /** Tick when this entry was last touched (for GC). */
        long lastTickId;
        /** Whether any cart in the train is on an unpowered powered rail (brake hold). */
        boolean brakeHold;
        /** Rail position sampled on the previous tick (0 = none); used to count skipped rails. */
        long lastSampledKey;

        BoostEntry() {}
    }

    // ── Public API ─────────────────────────────────────────────────────

    /**
     * Returns {@code true} if the given cart's train is currently in
     * boosted mode (powered-rail streak has reached the threshold).
     */
    public static boolean isBoosted(AbstractMinecart cart) {
        UUID leadId = getLeadId(cart);
        BoostEntry e = STATE.get(leadId);
        return e != null && e.boosted;
    }

    /**
     * Returns the current powered-rail streak count for the train.
     */
    public static int getStreakCount(AbstractMinecart cart) {
        UUID leadId = getLeadId(cart);
        BoostEntry e = STATE.get(leadId);
        return e != null ? e.streakCount : 0;
    }

    /**
     * Returns {@code true} if any cart in the train is on an unpowered
     * powered rail, meaning the train should be held/braked.
     */
    public static boolean isBrakeHold(AbstractMinecart cart) {
        UUID leadId = getLeadId(cart);
        BoostEntry e = STATE.get(leadId);
        return e != null && e.brakeHold;
    }

    /**
     * {@code true} if the most recent {@link #updateAll} call found at least one
     * train in brake-hold (reset at the start of every call).
     */
    public static boolean anyBrakeHold() {
        return anyBrakeHold;
    }

    // ── Per-tick update (called from MinecartTickHandler) ──────────────

    /**
     * Update the boost state for every train.  Should be called once per
     * server tick after per-cart processing (Phase B1) but before the
     * governor (Phase B7), using the same ALL_CARTS iterable.
     */
    public static void updateAll(Iterable<AbstractMinecart> allCarts, long currentTick) {
        anyBrakeHold = false;
        // GC stale entries every 200 ticks
        // (also after a clock reset, e.g. a world switch to a lower game time)
        if (currentTick < lastGcTick || currentTick - lastGcTick >= 200) {
            lastGcTick = currentTick;
            STATE.entrySet().removeIf(e -> e.getValue().lastTickId > currentTick
                    || currentTick - e.getValue().lastTickId > 100);
        }

        // Gather trains (same pattern as TrainWatcher)
        VISITED_UPDATE.clear();
        for (AbstractMinecart cart : allCarts) {
            UUID leadId = getLeadId(cart);
            if (!VISITED_UPDATE.add(leadId)) continue;

            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);

            BoostEntry entry = STATE.computeIfAbsent(leadId, k -> new BoostEntry());
            entry.lastTickId = currentTick;

            updateStreak(travelFront(train), train, entry);
            updateBrakeHold(train, entry);
        }
    }

    // ── Streak logic ───────────────────────────────────────────────────

    private static void updateStreak(AbstractMinecart lead,
                                     List<AbstractMinecart> train,
                                     BoostEntry entry) {
        int threshold = MinecartOverhaulConfig.BOOST_STREAK_THRESHOLD.get();

        // ── Reset conditions ───────────────────────────────────────
        // 1. Speed ≈ 0 (cheap test first: a stopped train skips the rail lookups)
        double speedBps = TrainManager.getSpeedBps(lead);
        if (speedBps < 0.5) {
            resetStreak(entry, "stopped");
            return;
        }

        // 2. Off-rail
        if (!TrainManager.isOnRail(lead)) {
            resetStreak(entry, "off-rail");
            return;
        }

        // 3. Direction reversal (exact opposite only; curves keep the streak)
        net.minecraft.core.Direction dir = com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController
                .getRegisteredDirection(lead);
        int dirOrd = dir.get2DDataValue();
        if (entry.lastDirOrdinal >= 0) {
            int oppositeOrd = net.minecraft.core.Direction.from2DDataValue(entry.lastDirOrdinal)
                    .getOpposite().get2DDataValue();
            if (dirOrd == oppositeOrd) {
                resetStreak(entry, "direction-reversal");
                return;
            }
        }
        entry.lastDirOrdinal = dirOrd;

        // 4. Count every rail crossed since the last sample, not only the one under the cart:
        //    at boost speed (~2 b/t) one sample per tick can alias onto plain rails on an
        //    alternating line and wrongly exhaust the grace.  Straight-line gaps of up to 4
        //    blocks on the same Y are walked; anything else is treated as a single sample.
        BlockPos railPos = RailQueries.railPos(lead);
        if (railPos == null) return; // momentary slope transition: no information
        long prevKey = entry.lastSampledKey;
        entry.lastSampledKey = railPos.asLong();
        if (prevKey != 0 && prevKey != entry.lastSampledKey) {
            BlockPos prev = BlockPos.of(prevKey);
            int dx = railPos.getX() - prev.getX();
            int dz = railPos.getZ() - prev.getZ();
            int steps = Math.abs(dx) + Math.abs(dz);
            if (prev.getY() == railPos.getY() && (dx == 0 || dz == 0) && steps > 1 && steps <= 4) {
                int sx = Integer.signum(dx), sz = Integer.signum(dz);
                for (int i = 1; i < steps; i++) {
                    BlockPos mid = prev.offset(sx * i, 0, sz * i);
                    net.minecraft.world.level.block.state.BlockState ms = lead.level().getBlockState(mid);
                    if (!(ms.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock)) continue;
                    countRail(entry, mid, RailQueries.poweredRailState(ms) == RailQueries.Powered.POWERED, threshold, lead);
                }
            }
        }
        countRail(entry, railPos,
                RailQueries.poweredRailState(lead.level().getBlockState(railPos)) == RailQueries.Powered.POWERED,
                threshold, lead);
        // A grace reset inside countRail clears the anchor; the cart is still on this rail.
        entry.lastSampledKey = railPos.asLong();
    }

    /** Apply one crossed rail to the streak (activator and plain rails use the grace counter). */
    private static void countRail(BoostEntry entry, BlockPos railPos, boolean onActivePowered,
                                  int threshold, AbstractMinecart lead) {
        long posKey = railPos.asLong();
        if (!onActivePowered) {
            if (entry.streakCount == 0 && !entry.boosted) return; // nothing to forgive
            if (posKey != entry.lastPlainRailKey) {
                entry.lastPlainRailKey = posKey;
                entry.plainRailCount++;
            }
            if (entry.plainRailCount > MinecartOverhaulConfig.BOOST_STREAK_GRACE_RAILS.get()) {
                resetStreak(entry, "non-powered-rail");
            }
            return; // within grace: streak and boosted flag are kept as they are
        }

        // ── Streak increment (powered rails only) ──────────────────
        entry.plainRailCount = 0;
        entry.lastPlainRailKey = 0;
        if (posKey != entry.lastRailPosKey) {
            // New distinct powered rail
            entry.streakCount++;
            entry.lastRailPosKey = posKey;
        }

        // ── Boosted threshold ──────────────────────────────────────
        boolean wasBoosted = entry.boosted;
        entry.boosted = entry.streakCount >= threshold;

        if (entry.boosted && !wasBoosted) {
            boolean debug = MinecartOverhaulConfig.DEBUG_BOOST_STATE.get();
            if (debug) {
                LOGGER.info("[BoostState] Train {} entered boosted mode (streak={})",
                        lead.getStringUUID().substring(0, 8), entry.streakCount);
            }
        }
    }

    private static void resetStreak(BoostEntry entry, String reason) {
        if (entry.streakCount > 0 || entry.boosted) {
            boolean debug = MinecartOverhaulConfig.DEBUG_BOOST_STATE.get();
            if (debug) {
                LOGGER.info("[BoostState] Streak reset (was={}, boosted={}, reason={})",
                        entry.streakCount, entry.boosted, reason);
            }
        }
        entry.streakCount = 0;
        entry.boosted = false;
        entry.lastRailPosKey = 0;
        entry.plainRailCount = 0;
        entry.lastPlainRailKey = 0;
        entry.lastDirOrdinal = -1;
        entry.lastSampledKey = 0;
    }

    // ── Brake hold logic ───────────────────────────────────────────────

    /**
     * Scans every cart in the train.  If ANY cart is on an unpowered
     * powered rail, the train-wide brakeHold flag is set.
     */
    private static void updateBrakeHold(List<AbstractMinecart> train, BoostEntry entry) {
        entry.brakeHold = false;
        for (AbstractMinecart cart : train) {
            if (isOnUnpoweredPoweredRail(cart)) {
                entry.brakeHold = true;
                anyBrakeHold = true;
                return;
            }
        }
    }

    /**
     * Returns {@code true} if the cart is on a powered rail block that is
     * currently unpowered (no redstone signal).
     */
    public static boolean isOnUnpoweredPoweredRail(AbstractMinecart cart) {
        if (cart.level().isClientSide()) {
            return computeOnUnpoweredPoweredRail(cart);
        }
        long now = cart.level().getGameTime();
        if (now != unpoweredCacheTick) {
            UNPOWERED_CACHE.clear();
            unpoweredCacheTick = now;
        }
        UUID id = cart.getUUID();
        Boolean cached = UNPOWERED_CACHE.get(id);
        if (cached != null) return cached;
        boolean result = computeOnUnpoweredPoweredRail(cart);
        UNPOWERED_CACHE.put(id, result);
        return result;
    }

    private static boolean computeOnUnpoweredPoweredRail(AbstractMinecart cart) {
        BlockState rail = RailQueries.railState(cart);
        return rail != null
                && RailQueries.poweredRailState(rail) == RailQueries.Powered.UNPOWERED;
    }

    // ── Helpers ────────────────────────────────────────────────────────

    /**
     * The cart at the front in the direction of travel (the streak is sampled
     * there, since the lead cart in link order may be the caboose).  Falls back
     * to the first cart when the train is stationary.
     */
    private static AbstractMinecart travelFront(List<AbstractMinecart> train) {
        int n = train.size();
        AbstractMinecart first = train.get(0);
        if (n <= 1) return first;
        if (com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController.isAtFront(first, train)) {
            return first;
        }
        AbstractMinecart last = train.get(n - 1);
        if (com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController.isAtFront(last, train)) {
            return last;
        }
        return first;
    }

    private static UUID getLeadId(AbstractMinecart cart) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        return train.get(0).getUUID();
    }

    /** Remove state for a cart that was removed or unloaded. */
    public static void remove(UUID cartId) {
        STATE.remove(cartId);
        UNPOWERED_CACHE.remove(cartId);
    }

    /** Clear all boost state (server shutdown / dimension unload). */
    public static void clearAll() {
        STATE.clear();
        VISITED_UPDATE.clear();
        UNPOWERED_CACHE.clear();
        unpoweredCacheTick = Long.MIN_VALUE;
        lastGcTick = -1;
        anyBrakeHold = false;
    }
}
