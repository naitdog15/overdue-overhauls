package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;

/**
 * Immutable snapshot of the {@code [minecartOverhaul.tension]} config plus the few other config values the
 * tension solver needs (underwater engine multiplier, boosted grade penalty, lava rating). Built once per
 * config load by {@link TrainPhysicsRegistry#rebuildDefaultFromConfig()} so the solver never calls
 * {@code ConfigValue.get()} per tick. Raw values only: profile multipliers are applied in
 * {@link TrainPhysicsParams}.
 */
public record TensionSettings(
        boolean enabled,
        double enginePull,
        boolean fuelDurationOnly,
        double riderPull,
        double riderRatedSpeed,
        double rollingResistance,
        double airDrag,
        double gradeAccel,
        double couplerTearLimit,
        double bufferLimit,
        double poweredRailAssist,
        double tearOverload,
        int tearTicks,
        double tearInstantRatio,
        double strainWarn,
        boolean feedback,
        double underwaterEngineMult,
        double boostedGradePenalty,
        double lavaRatedBps) {

    /** Design defaults (DESIGN s5) with the master switch off; used before any config is loaded. */
    public static final TensionSettings DEFAULTS = new TensionSettings(
            false, 13.5, false, 6.0, 10.0, 0.15, 0.003, 2.4, 11.4, 11.4, 4.0, 2.0, 40, 0.0, 0.85, true,
            0.5, 1.0, 32.0);

    /** Reads the loaded config. Throws IllegalStateException if the config is not loaded yet. */
    static TensionSettings fromConfig() {
        Double instant = MinecartOverhaulConfig.TENSION_TEAR_INSTANT_RATIO.get();
        return new TensionSettings(
                MinecartOverhaulConfig.TENSION_ENABLED.get(),
                MinecartOverhaulConfig.TENSION_ENGINE_PULL.get(),
                "duration_only".equals(MinecartOverhaulConfig.TENSION_FUEL_POWER_MODE.get()),
                MinecartOverhaulConfig.TENSION_RIDER_PULL.get(),
                MinecartOverhaulConfig.TENSION_RIDER_RATED_SPEED.get(),
                MinecartOverhaulConfig.TENSION_ROLLING_RESISTANCE.get(),
                MinecartOverhaulConfig.TENSION_AIR_DRAG.get(),
                MinecartOverhaulConfig.TENSION_GRADE_ACCEL.get(),
                MinecartOverhaulConfig.TENSION_COUPLER_TEAR_LIMIT.get(),
                MinecartOverhaulConfig.TENSION_BUFFER_LIMIT.get(),
                MinecartOverhaulConfig.TENSION_POWERED_RAIL_ASSIST.get(),
                MinecartOverhaulConfig.TENSION_TEAR_OVERLOAD.get(),
                MinecartOverhaulConfig.TENSION_TEAR_TICKS.get(),
                instant == null ? 0.0 : instant,
                MinecartOverhaulConfig.TENSION_STRAIN_WARN.get(),
                MinecartOverhaulConfig.TENSION_FEEDBACK.get(),
                MinecartOverhaulConfig.ENGINE_UNDERWATER_SPEED_MULT.get(),
                MinecartOverhaulConfig.BOOSTED_GRADE_PENALTY.get(),
                BlastFurnaceMinecartEntity.lavaRatedBps());
    }
}
