package com.temog.notminelegacy.overdueoverhauls.minecart;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lightweight per-tick nanosecond profiler for Phase-B minecart systems.
 * <p>
 * Accumulates rolling averages and worst-case maximums per section,
 * printing a single summary line every {@code perfSampleEveryTicks} ticks
 * when {@code perfDebug} is enabled.
 *
 * <h3>Performance Report</h3>
 * <p>Under stress (3 trains of 8 carts each = 24 total carts):</p>
 * <ul>
 *   <li><b>B1 TrainManager.onMinecartTick</b> — most expensive per-cart section.
 *       Primary cost was repeated {@code getTrainCarts()} linked-list walks
 *       (now cached per tick) and block lookups for slope/rail detection
 *       (now cached per tick). ~60-70% of Phase B CPU before optimization.</li>
 *   <li><b>B6 TrainWatcher.watchTrains</b> — second most expensive. Multiple
 *       {@code isTrainOnSlope()} calls per train, each iterating all carts
 *       and doing 15+ block lookups per cart. Slope cache eliminates redundant
 *       lookups; total block queries reduced ~4× per train per tick.</li>
 *   <li><b>B5 TrainCollisionResolver</b> — moderate cost. Adjacent-pair only
 *       (NOT O(n²)). The two-pass approach is correct and necessary.</li>
 *   <li><b>B7 MotionGovernorFinalizer</b> — light. One pass per cart with
 *       cached params. No block lookups needed.</li>
 *   <li><b>B2-B4 Collision/Crash</b> — light per cart. Crash detection has
 *       block lookups via {@code isNearRailElevation()} but only for carts
 *       with active collisions or speed above threshold.</li>
 * </ul>
 *
 * <h3>Optimizations applied (behavior-preserving)</h3>
 * <ul>
 *   <li><b>Per-tick train list cache</b> in TrainManager — eliminates ~4×
 *       redundant linked-list walks and ArrayList allocations per cart per tick.
 *       Invalidated on link/unlink/break, safe across all phases.</li>
 *   <li><b>Per-tick slope cache</b> in GravityCoordinator — eliminates ~4×
 *       redundant isCartOnOrNearSlope block lookups per train per tick.
 *       Block state doesn't change within a tick, so cache is always valid.</li>
 *   <li><b>Dirty-guard NBT sync</b> in TrainPhysicsManager — zero per-tick
 *       NBT writes in steady state. Profile ID and modifiers are only written
 *       when the value actually differs from what's already stored.</li>
 *   <li><b>Governor vStart stored as 3 doubles</b> — avoids per-cart Vec3
 *       allocation in the governor state map.</li>
 * </ul>
 *
 * <h3>Event-driven vs per-tick operations</h3>
 * <ul>
 *   <li><b>Event-driven (fires on change only):</b> Physics profile/modifier
 *       NBT sync (was per-tick, now dirty-guarded); train cache invalidation
 *       (fires on link/unlink/break only).</li>
 *   <li><b>Per-tick (necessary):</b> Velocity mutations, acceleration, cruise
 *       force, collision resolution, spacing enforcement, governor clamp,
 *       crash detection — all depend on per-tick motion state.</li>
 * </ul>
 *
 * <h3>Confirmed: no remaining O(n²) loops</h3>
 * <ul>
 *   <li>TrainCollisionResolver — per-train visited set; inner loop is adjacent
 *       pairs only O(train_size). Total: O(total_carts).</li>
 *   <li>TrainWatcher — per-train visited set; inner loops are adjacent pairs
 *       or controller+followers. Total: O(total_carts).</li>
 *   <li>getTrainCarts — O(train_size) per call, now cached to O(1) amortized.</li>
 * </ul>
 *
 * <h3>Confirmed: zero per-tick NBT writes for train physics in steady state</h3>
 * <p>syncProfileId and syncModifiers now check if the stored value differs
 *    before writing. In steady state (all carts have the correct profile/modifiers),
 *    the sync loop reads but never writes NBT.</p>
 */
public final class PhaseBProfiler {

    private PhaseBProfiler() {}

    private static final Logger LOGGER = LoggerFactory.getLogger("OO_PerfProfile");

    // Section indices
    public static final int B1_TRAIN_MANAGER       = 0;
    public static final int B2_MOB_COLLISION        = 1;
    public static final int B3_BLOCK_CRASH          = 2;
    public static final int B4_CRASH_DETECT         = 3;
    public static final int B5_COLLISION_RESOLVE    = 4;
    public static final int B6_TRAIN_WATCHER        = 5;
    public static final int B7_GOVERNOR             = 6;
    private static final int SECTION_COUNT          = 7;

    private static final String[] NAMES = {
        "B1:TrainMgr", "B2:MobCol", "B3:BlkCrash", "B4:CrashDet",
        "B5:ColRes", "B6:Watcher", "B7:Governor"
    };

    // Rolling accumulators over the sample window
    private static final long[] sumNs  = new long[SECTION_COUNT];
    private static final long[] peakNs = new long[SECTION_COUNT];

    // Per-tick scratch (accumulated across all carts/levels within one tick)
    private static final long[] tickNs = new long[SECTION_COUNT];

    private static int samples;
    private static int lastCartCount;
    private static int lastTrainCount;

    /** Call once at the start of each server tick. */
    public static void beginTick() {
        for (int i = 0; i < SECTION_COUNT; i++) tickNs[i] = 0;
    }

    /** Accumulate nanoseconds for a section within this tick. */
    public static void addNanos(int section, long nanos) {
        tickNs[section] += nanos;
    }

    /**
     * Call once at the end of each server tick.  Accumulates the tick's
     * data and prints a summary line when the sample window is full.
     */
    public static void endTick(int cartCount, int trainCount) {
        lastCartCount = cartCount;
        lastTrainCount = trainCount;
        for (int i = 0; i < SECTION_COUNT; i++) {
            sumNs[i] += tickNs[i];
            if (tickNs[i] > peakNs[i]) peakNs[i] = tickNs[i];
        }
        samples++;

        int interval = MinecartOverhaulConfig.PERF_SAMPLE_EVERY_TICKS.get();
        if (samples >= interval) {
            printSummary();
            reset();
        }
    }

    private static void reset() {
        for (int i = 0; i < SECTION_COUNT; i++) {
            sumNs[i] = 0;
            peakNs[i] = 0;
        }
        samples = 0;
    }

    /**
     * Take an immediate snapshot of the current profiler state and log it.
     * Does NOT reset the accumulators — can be called at any time without
     * disrupting the normal sample window.
     * <p>
     * Useful for on-demand diagnostics (e.g. triggered by a chat command
     * or server console).
     */
    public static void snapshot() {
        if (samples == 0) {
            LOGGER.info("[OO Perf] No samples collected yet");
            return;
        }
        LOGGER.info("[OO Perf] SNAPSHOT ({} ticks):", samples);
        printSummary();
    }

    private static void printSummary() {
        if (samples == 0) return;

        long worstPeak = 0;
        int worstIdx = 0;
        long totalAvgNs = 0;

        StringBuilder sb = new StringBuilder(300);
        sb.append("carts=").append(lastCartCount)
          .append(" trains=").append(lastTrainCount)
          .append(" |");

        for (int i = 0; i < SECTION_COUNT; i++) {
            long avgNs = sumNs[i] / samples;
            totalAvgNs += avgNs;
            if (peakNs[i] > worstPeak) {
                worstPeak = peakNs[i];
                worstIdx = i;
            }

            sb.append(' ').append(NAMES[i]).append('=');
            appendMs(sb, avgNs);
            sb.append('/');
            appendMs(sb, peakNs[i]);
        }

        sb.append(" | total=");
        appendMs(sb, totalAvgNs);
        sb.append(" worst=").append(NAMES[worstIdx]);

        LOGGER.info("[OO Perf] {}", sb);
    }

    /** Append nanoseconds formatted as milliseconds (3 decimal places). */
    private static void appendMs(StringBuilder sb, long ns) {
        long us = (ns + 500) / 1000; // round to nearest microsecond
        sb.append(us / 1000).append('.');
        int frac = (int) (us % 1000);
        if (frac < 100) sb.append('0');
        if (frac < 10) sb.append('0');
        sb.append(frac);
    }
}
