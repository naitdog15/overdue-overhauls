package com.temog.notminelegacy.overdueoverhauls.minecart;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Lightweight per-tick nanosecond profiler for the Phase-B minecart systems. Sections B1-B10
 * time, in order: the train manager cart tick, mob collision, block crash, crash detection,
 * train collision resolution, the train watcher, the motion governor, boost rails, rail braking
 * and link sync. Averages and per-tick peaks are logged every {@code perfSampleEveryTicks} ticks
 * while {@code perfDebug} is on, and {@code /ooperf} reports the same window on demand.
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
    public static final int B8_BOOST                = 7;
    public static final int B9_RAIL_BRAKE           = 8;
    public static final int B10_LINK_SYNC           = 9;
    private static final int SECTION_COUNT          = 10;

    private static final String[] NAMES = {
        "B1:TrainMgr", "B2:MobCol", "B3:BlkCrash", "B4:CrashDet",
        "B5:ColRes", "B6:Watcher", "B7:Governor",
        "B8:Boost", "B9:RailBrake", "B10:LinkSync"
    };

    // Rolling accumulators over the sample window
    private static final long[] sumNs  = new long[SECTION_COUNT];
    /** Accumulated nanoseconds over active ticks only (ticks with carts &gt; 0). */
    private static final long[] activeSumNs = new long[SECTION_COUNT];
    private static final long[] peakNs = new long[SECTION_COUNT];

    // Per-tick scratch (accumulated across all carts/levels within one tick)
    private static final long[] tickNs = new long[SECTION_COUNT];

    private static int samples;
    /** Ticks in the current window that had at least one tracked cart. */
    private static int activeSamples;
    /** Latest cart and train counts; deliberately not cleared by {@link #reset()}. */
    private static int lastCartCount;
    private static int lastTrainCount;
    /** Highest cart and train counts seen in the current window. */
    private static int maxCartCount;
    private static int maxTrainCount;
    /** Number of periodic summaries logged so far (test seam). */
    private static int summariesEmitted;
    /** True once an idle line was logged and no active window has occurred since. */
    private static boolean idleLogged;

    private static final String PREFIX = "[OO Perf] ";
    private static final int MAX_LINE = 120;
    private static final int MAX_SECTION_LINES = 5;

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
        if (cartCount > maxCartCount) maxCartCount = cartCount;
        if (trainCount > maxTrainCount) maxTrainCount = trainCount;
        boolean active = cartCount > 0;
        for (int i = 0; i < SECTION_COUNT; i++) {
            sumNs[i] += tickNs[i];
            if (active) activeSumNs[i] += tickNs[i];
            if (tickNs[i] > peakNs[i]) peakNs[i] = tickNs[i];
        }
        samples++;
        if (active) activeSamples++;

        int interval = MinecartOverhaulConfig.PERF_SAMPLE_EVERY_TICKS.get();
        if (samples >= interval) {
            if (activeSamples == 0) {
                if (!idleLogged) {
                    idleLogged = true;
                    LOGGER.info("{}idle, no carts tracked ({} ticks)", PREFIX, samples);
                }
            } else {
                idleLogged = false;
                LOGGER.info("{}{}", PREFIX, buildSummary());
                summariesEmitted++;
            }
            reset();
        }
    }

    /** Clears every accumulator and the sample window; the latest cart/train counts are kept. */
    public static void reset() {
        for (int i = 0; i < SECTION_COUNT; i++) {
            sumNs[i] = 0;
            activeSumNs[i] = 0;
            peakNs[i] = 0;
            tickNs[i] = 0;
        }
        samples = 0;
        activeSamples = 0;
        maxCartCount = 0;
        maxTrainCount = 0;
    }

    /** Number of periodic summaries logged since startup (test seam). */
    public static int summariesEmitted() {
        return summariesEmitted;
    }

    /**
     * Take an immediate snapshot of the current profiler state and log it.
     * Does NOT reset the accumulators — can be called at any time without
     * disrupting the normal sample window.
     *
     * @return the summary string, or {@code null} when no samples were collected yet
     */
    public static String snapshot() {
        if (samples == 0) return null;
        String summary = "SNAPSHOT: " + buildSummary();
        LOGGER.info("{}{}", PREFIX, summary);
        return summary;
    }

    /**
     * Compact, chat-sized report of the current window: a header, up to five non-zero
     * sections sorted by per-active-tick average, then a total. Every line carries the
     * {@code [OO Perf] } prefix and is at most 120 characters. Does not log or reset.
     *
     * @return the lines, or an empty list when no samples were collected yet
     */
    public static List<String> snapshotLines() {
        List<String> lines = new ArrayList<>();
        if (samples == 0) return lines;

        lines.add(clamp(PREFIX + "ticks=" + samples + " (window " + window() + ") active=" + activeSamples
                + " carts=last " + lastCartCount + ", max " + maxCartCount
                + " trains=last " + lastTrainCount + ", max " + maxTrainCount));

        if (activeSamples == 0) {
            lines.add(PREFIX + "no carts tracked in this window");
            return lines;
        }

        long[] avg = new long[SECTION_COUNT];
        long total = 0;
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < SECTION_COUNT; i++) {
            avg[i] = activeSumNs[i] / activeSamples;
            total += avg[i];
            if (avg[i] > 0) order.add(i);
        }
        order.sort((x, y) -> Long.compare(avg[y], avg[x]));

        for (int n = 0; n < order.size() && n < MAX_SECTION_LINES; n++) {
            int i = order.get(n);
            StringBuilder sb = new StringBuilder(PREFIX).append(NAMES[i]).append(' ');
            appendMs(sb, avg[i]);
            sb.append(" ms avg, ");
            appendPeakMs(sb, peakNs[i]);
            sb.append(" ms peak");
            lines.add(clamp(sb.toString()));
        }

        StringBuilder sb = new StringBuilder(PREFIX).append("total ");
        appendMs(sb, total);
        sb.append(" ms per active tick");
        lines.add(clamp(sb.toString()));
        return lines;
    }

    private static int window() {
        return MinecartOverhaulConfig.PERF_SAMPLE_EVERY_TICKS.get();
    }

    private static String clamp(String line) {
        return line.length() <= MAX_LINE ? line : line.substring(0, MAX_LINE);
    }

    private static String buildSummary() {
        if (samples == 0) return null;

        long worstPeak = 0;
        int worstIdx = 0;
        long totalAvgNs = 0;

        StringBuilder sb = new StringBuilder(480);
        sb.append("ticks=").append(samples)
          .append(" (window ").append(window()).append(')')
          .append(" active=").append(activeSamples)
          .append(" carts=last ").append(lastCartCount).append(", max ").append(maxCartCount)
          .append(" trains=last ").append(lastTrainCount).append(", max ").append(maxTrainCount)
          .append(" | avg/peak(ms):");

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

        if (activeSamples > 0) {
            long activeTotal = 0;
            sb.append(" | per-active-tick avg(ms):");
            for (int i = 0; i < SECTION_COUNT; i++) {
                long avgNs = activeSumNs[i] / activeSamples;
                activeTotal += avgNs;
                sb.append(' ').append(NAMES[i]).append('=');
                appendMs(sb, avgNs);
            }
            sb.append(" total=");
            appendMs(sb, activeTotal);
        }

        return sb.toString();
    }

    /** Peaks of a millisecond or more get one decimal place, smaller ones three. */
    private static void appendPeakMs(StringBuilder sb, long ns) {
        if (ns < 1_000_000L) {
            appendMs(sb, ns);
            return;
        }
        long tenths = (ns + 50_000L) / 100_000L;
        sb.append(tenths / 10).append('.').append(tenths % 10);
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
