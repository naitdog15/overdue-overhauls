package com.temog.notminelegacy.overdueoverhauls.client;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

/**
 * Produces a continuously pulsating 0..1 value driven by an entity's tick
 * count, matching the Warden's heartbeat cadence.
 * <p>
 * Rather than distinct peaks separated by silence, the output is always
 * oscillating — a raised-cosine wave with the Warden's characteristic
 * "ba-bump … ba-bump" double-thump shaping. The value never drops to zero;
 * it gently dips between beats and swells up with each thump.
 *
 * @see #echoPulse(LivingEntity, float)
 */
public final class EchoPulse {

    private EchoPulse() {}

    // ── Tuning constants ───────────────────────────────────────────────

    /** Ticks per full heartbeat cycle (~1.8 s — matches Warden pace). */
    public static final float CYCLE_TICKS = 36.0f;

    /**
     * Floor value — the pulse never drops below this. Keeps the trim
     * constantly visible even between beats.
     */
    public static final float FLOOR = 0.35f;

    /** Ceiling value — peak brightness on a thump. */
    public static final float CEILING = 0.95f;

    /**
     * Phase centre of the first thump (0..1 within one cycle).
     * Both thumps sit in the first half so the second half is the
     * gentler "dip" between heartbeats.
     */
    private static final float BEAT1 = 0.15f;

    /** Phase centre of the second thump. */
    private static final float BEAT2 = 0.38f;

    /**
     * Gaussian sigma for each thump — controls how wide/sharp
     * each beat is. Slightly wider = smoother, more organic.
     */
    private static final float SIGMA = 0.070f;

    // ── API ────────────────────────────────────────────────────────────

    /**
     * Returns a smoothly animated pulse value in [{@link #FLOOR}, {@link #CEILING}]
     * for the given entity, normalised to [0, 1].
     *
     * @param living       the entity whose {@code tickCount} drives the clock
     * @param partialTicks fractional tick for smooth interpolation
     * @return pulse value clamped to [0, 1]
     */
    public static float echoPulse(LivingEntity living, float partialTicks) {
        float time = (living.tickCount + partialTicks) / CYCLE_TICKS;
        float phase = time - Mth.floor(time); // 0..1 within cycle

        // Two Gaussian bumps create the "ba-bump" shape
        float b1 = gaussian(phase, BEAT1, SIGMA);
        float b2 = gaussian(phase, BEAT2, SIGMA);
        float bump = Math.max(b1, b2); // 0..1

        // Map bump (0..1) into the FLOOR..CEILING range
        return Mth.clamp(FLOOR + (CEILING - FLOOR) * bump, 0.0f, 1.0f);
    }

    // ── Internal ───────────────────────────────────────────────────────

    private static float gaussian(float x, float center, float sigma) {
        float d = (x - center) / sigma;
        return (float) Math.exp(-0.5 * d * d);
    }
}
