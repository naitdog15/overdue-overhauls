package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.block.PoweredRailBlock;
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
 * train enters "boosted mode" and the speed cap rises from base (36 bps)
 * to powered (48 bps).
 * <p>
 * The streak resets on:
 * <ul>
 *   <li>Cart sits on a non-powered rail (normal rail, unpowered powered rail, etc.)</li>
 *   <li>Speed drops to effectively zero (&lt; 0.5 bps)</li>
 *   <li>Travel direction reverses</li>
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

    static final class BoostEntry {
        /** Number of consecutive distinct powered rails the lead cart has crossed. */
        int streakCount;
        /** Whether the train is currently in boosted mode (streak >= threshold). */
        boolean boosted;
        /** Block position (as long) of the last powered rail counted towards the streak. */
        long lastRailPosKey;
        /** 2D direction ordinal of the last detected travel direction (-1 = unknown). */
        int lastDirOrdinal = -1;
        /** Tick when this entry was last touched (for GC). */
        long lastTickId;
        /** Whether any cart in the train is on an unpowered powered rail (brake hold). */
        boolean brakeHold;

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

    // ── Per-tick update (called from MinecartTickHandler) ──────────────

    /**
     * Update the boost state for every train.  Should be called once per
     * server tick after per-cart processing (Phase B1) but before the
     * governor (Phase B7), using the same ALL_CARTS iterable.
     */
    public static void updateAll(Iterable<AbstractMinecart> allCarts, long currentTick) {
        // GC stale entries every 200 ticks
        if (currentTick - lastGcTick >= 200) {
            lastGcTick = currentTick;
            STATE.entrySet().removeIf(e -> currentTick - e.getValue().lastTickId > 100);
        }

        // Gather trains (same pattern as TrainWatcher)
        VISITED_UPDATE.clear();
        for (AbstractMinecart cart : allCarts) {
            UUID leadId = getLeadId(cart);
            if (!VISITED_UPDATE.add(leadId)) continue;

            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            AbstractMinecart lead = train.get(0);

            BoostEntry entry = STATE.computeIfAbsent(leadId, k -> new BoostEntry());
            entry.lastTickId = currentTick;

            updateStreak(lead, train, entry);
            updateBrakeHold(train, entry);
        }
    }

    // ── Streak logic ───────────────────────────────────────────────────

    private static void updateStreak(AbstractMinecart lead,
                                     List<AbstractMinecart> train,
                                     BoostEntry entry) {
        int threshold = MinecartOverhaulConfig.BOOST_STREAK_THRESHOLD.get();

        // ── Reset conditions ───────────────────────────────────────
        // 1. Off-rail
        if (!TrainManager.isOnRail(lead)) {
            resetStreak(entry, "off-rail");
            return;
        }

        // 2. Speed ≈ 0
        double speedBps = TrainManager.getSpeedBps(lead);
        if (speedBps < 0.5) {
            resetStreak(entry, "stopped");
            return;
        }

        // 3. Direction reversal
        net.minecraft.core.Direction dir = com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController
                .getRegisteredDirection(lead);
        int dirOrd = dir.get2DDataValue();
        if (entry.lastDirOrdinal >= 0 && dirOrd != entry.lastDirOrdinal) {
            resetStreak(entry, "direction-change");
            return;
        }
        entry.lastDirOrdinal = dirOrd;

        // 4. Not on an active powered rail
        BlockState rail = lead.level().getBlockState(lead.blockPosition());
        boolean onActivePowered = rail.getBlock() instanceof PoweredRailBlock
                && rail.hasProperty(PoweredRailBlock.POWERED)
                && rail.getValue(PoweredRailBlock.POWERED);
        if (!onActivePowered) {
            resetStreak(entry, "non-powered-rail");
            return;
        }

        // ── Streak increment ───────────────────────────────────────
        long posKey = lead.blockPosition().asLong();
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
        entry.lastDirOrdinal = -1;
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
                return;
            }
        }
    }

    /**
     * Returns {@code true} if the cart is on a powered rail block that is
     * currently unpowered (no redstone signal).
     */
    public static boolean isOnUnpoweredPoweredRail(AbstractMinecart cart) {
        BlockState rail = cart.level().getBlockState(cart.blockPosition());
        return rail.getBlock() instanceof PoweredRailBlock
                && rail.hasProperty(PoweredRailBlock.POWERED)
                && !rail.getValue(PoweredRailBlock.POWERED);
    }

    // ── Helpers ────────────────────────────────────────────────────────

    private static UUID getLeadId(AbstractMinecart cart) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        return train.get(0).getUUID();
    }

    /** Remove state for a cart that was removed or unloaded. */
    public static void remove(UUID cartId) {
        STATE.remove(cartId);
    }

    /** Clear all boost state (server shutdown / dimension unload). */
    public static void clearAll() {
        STATE.clear();
    }
}
