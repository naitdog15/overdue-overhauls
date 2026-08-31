package com.temog.notminelegacy.overdueoverhauls;

/**
 * Configuration constants for the Echo Shard armor trim upgrade system.
 * <p>
 * These are simple static fields for now. If a proper config system is
 * needed later, migrate them to a Forge config spec.
 */
public final class EchoTrimConfig {

    private EchoTrimConfig() {}

    // ── Detection downside ─────────────────────────────────────────────

    /**
     * Maximum combined light level (block + sky) at the player's position
     * at or below which the echo detection bonus applies.
     * <p>
     * Vanilla torch light at the block = 14, so &le; 7 represents truly
     * dark areas (deep caves, unlit rooms at night).
     */
    public static final int ECHOING_LIGHT_THRESHOLD = 7;

    /**
     * Visibility multiplier bonus for a player wearing
     * {@link EchoTrimData.EchoTier#ECHOING ECHOING} armor only (no glow).
     * <p>
     * <b>Note:</b> plain Echoing currently grants NO detection downside
     * (cosmetic only). This is kept at 0 for tier consistency.
     */
    public static final double ECHOING_RANGE_BONUS = 0.0;

    /**
     * Visibility multiplier bonus for a player wearing
     * {@link EchoTrimData.EchoTier#ECHOING_GLOWING ECHOING_GLOWING} armor.
     * <p>
     * Effective visibility = {@code 1.0 + bonus} when the player is in
     * darkness. A bonus of 0.70 means hostile mobs can target from 70%
     * further away than usual.
     */
    public static final double ECHOING_GLOWING_RANGE_BONUS = 0.70;

    /**
     * Hard cap on the visibility multiplier to prevent absurd detection
     * ranges (e.g. from stacking multiple bonuses).
     */
    public static final double ECHOING_MAX_MULTIPLIER = 2.0;
}
