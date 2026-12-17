package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import net.minecraft.util.Mth;

/**
 * The one playback clock of the train motion stream (design C2): a server-tick timeline advanced once per client tick,
 * never per cart, so every cart of every stream is drawn from the same instant.
 * <p>
 * {@code serverRate} is a robust estimate of server ticks per client tick: a least-squares line through the last
 * {@value #FIT} sample arrivals (server tick against the client tick count at which it was handled), clamped to [0, 3]
 * (10 TPS gives 0.5, a paused server 0). {@code playTick} advances by
 * {@code serverRate * (1 + clamp(0.05 * (depth - D), -0.25, +0.25))} per client tick, where {@code depth} is the
 * exponentially smoothed distance to the newest sample (so one-tick arrival jitter does not modulate the pace) and
 * {@code D = minecartRenderDelayTicks} (default 2).
 * <p>
 * Arrival jitter that still empties the buffer is bridged by extrapolating the pose for up to {@value #EXTRAPOLATE}
 * ticks past the newest sample ({@link TrainPlayback}); only a longer gap makes the clock rebuffer: it holds there, and
 * resumes as soon as a sample is ahead of it again (the depth controller then slows the pace until the buffer is back at
 * {@code D}, with no step). The clock is re-seeded only when it goes idle or the smoothed error exceeds
 * {@value #RESEED_ERROR} ticks; joining streams and carts never re-seed it.
 * <p>
 * Client thread only (packet handlers run on the main thread).
 */
final class PlaybackClock {

    private static final int FIT = 40;
    private static final double RESEED_ERROR = 10.0;
    /** Proportional steering of the clock towards its target, ticks of rate per tick of error, and its clamp. */
    private static final double STEER = 0.05;
    private static final double MAX_STEER = 0.25;
    /** Smoothing of the measured depth. */
    private static final double DEPTH_EMA = 0.1;
    /** Ticks the playback may run past the newest sample (the pose is extrapolated there). */
    static final double EXTRAPOLATE = 1.5;
    /** Client ticks without any new sample after which the clock goes idle. */
    private static final int IDLE_CLIENT_TICKS = 60;

    boolean running;
    boolean rebuffering;
    double playTick;
    long newest = Long.MIN_VALUE;
    double serverRate = 1.0;

    /** Ticks the clock keeps behind the newest sample (minecartRenderDelayTicks). */
    private double delay = 2.0;
    private double depthEma = Double.NaN;
    private long lastArrivalClientTick;

    private final long[] fitTick = new long[FIT];
    /** Client tick count at which each fitted sample was handled (nominal client time: immune to frame-time jitter). */
    private final long[] fitClient = new long[FIT];
    private int fitCount;
    private int fitHead;

    // dev statistics (stream health, M8)
    long statRunningTicks;
    long statRebufferTicks;
    double statDepthSum;
    long statReseeds;
    /** Client ticks with no new sample / with more than one, and the longest silence in client ticks (arrival jitter). */
    long statNoArrival, statMultiArrival, statMaxGap;
    private long arrivalsThisTick;

    void reset() {
        running = false;
        rebuffering = false;
        playTick = 0.0;
        newest = Long.MIN_VALUE;
        serverRate = 1.0;
        fitCount = 0;
        fitHead = 0;
        depthEma = Double.NaN;
    }

    void resetStats() {
        statRunningTicks = 0L;
        statRebufferTicks = 0L;
        statDepthSum = 0.0;
        statReseeds = 0L;
        statNoArrival = statMultiArrival = statMaxGap = 0L;
    }

    /** Widens a 31-bit wire tick against the newest tick seen so far. */
    long unwrap(int tick31) {
        if (newest == Long.MIN_VALUE) return tick31;
        int diff = ((tick31 - (int) newest) << 1) >> 1;
        return newest + diff;
    }

    double depth() {
        return newest - playTick;
    }

    /** A sample stamped {@code tick} arrived while {@code clientTick} client ticks had completed. */
    void onSample(long tick, long clientTick) {
        if (tick <= newest) return;
        newest = tick;
        statMaxGap = Math.max(statMaxGap, clientTick - lastArrivalClientTick);
        arrivalsThisTick++;
        lastArrivalClientTick = clientTick;
        fitTick[fitHead] = tick;
        fitClient[fitHead] = clientTick;
        fitHead = (fitHead + 1) % FIT;
        if (fitCount < FIT) fitCount++;
        refit();
        if (!running) {
            running = true;
            rebuffering = false;
            playTick = newest - delay;
            depthEma = delay;
        }
    }

    private void refit() {
        if (fitCount < 8) {
            serverRate = 1.0;
            return;
        }
        int first = (fitHead - fitCount + FIT) % FIT;
        long c0 = fitClient[first];
        long t0 = fitTick[first];
        double sx = 0, sy = 0, sxx = 0, sxy = 0;
        for (int i = 0; i < fitCount; i++) {
            int k = (first + i) % FIT;
            double x = fitClient[k] - c0;
            double y = fitTick[k] - t0;
            sx += x;
            sy += y;
            sxx += x * x;
            sxy += x * y;
        }
        double span = fitClient[(first + fitCount - 1) % FIT] - c0;
        double den = fitCount * sxx - sx * sx;
        if (span < 8.0 || den < 1e-9) {
            serverRate = 1.0;
            return;
        }
        double slope = (fitCount * sxy - sx * sy) / den;
        serverRate = Mth.clamp(slope, 0.0, 3.0);
    }

    /** Advance once per client tick (END phase). */
    void advance(long clientTick, int delayTicks) {
        delay = delayTicks;
        if (!running) return;
        if (clientTick - lastArrivalClientTick > IDLE_CLIENT_TICKS) {
            // idle: forget the arrival history too, a later stream must not be fitted against a stale one
            running = false;
            fitCount = 0;
            fitHead = 0;
            serverRate = 1.0;
            depthEma = Double.NaN;
            return;
        }
        statRunningTicks++;
        if (arrivalsThisTick == 0) statNoArrival++;
        else if (arrivalsThisTick > 1) statMultiArrival++;
        arrivalsThisTick = 0;
        double depth = newest - playTick;
        depthEma = Double.isNaN(depthEma) ? depth : depthEma + DEPTH_EMA * (depth - depthEma);
        if (Math.abs(depthEma - delay) > RESEED_ERROR) {
            playTick = newest - delay;
            depthEma = delay;
            depth = delay;
            rebuffering = false;
            statReseeds++;
        }
        if (rebuffering) {
            if (depth >= 0.0) {
                rebuffering = false;
            } else {
                statRebufferTicks++;
                statDepthSum += depth;
                return;
            }
        }
        double rate = serverRate * (1.0 + Mth.clamp(STEER * (depthEma - delay), -MAX_STEER, MAX_STEER));
        if (playTick + rate > newest + EXTRAPOLATE) {
            playTick = newest + EXTRAPOLATE;
            rebuffering = true;
            statRebufferTicks++;
        } else {
            playTick += rate;
        }
        statDepthSum += newest - playTick;
    }
}
