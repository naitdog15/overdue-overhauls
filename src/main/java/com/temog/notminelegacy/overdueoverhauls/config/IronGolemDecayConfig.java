package com.temog.notminelegacy.overdueoverhauls.config;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Forge COMMON config for iron golem decay stage progression and vine growth.
 * Registered in {@link com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls}.
 */
public final class IronGolemDecayConfig {

    private IronGolemDecayConfig() {}

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    public  static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.IntValue STAGE_DURATION_TICKS;
    public static final ForgeConfigSpec.IntValue VINE_GROWTH_INTERVAL_TICKS;

    static {
        BUILDER.comment("Iron golem decay stage progression.").push("decay");
        STAGE_DURATION_TICKS = BUILDER
                .comment("Ticks per decay stage. 120000 = 100 min at 20 TPS.")
                .defineInRange("stage_duration_ticks", 120000, 1, Integer.MAX_VALUE);
        BUILDER.pop();

        BUILDER.comment("Iron golem vine growth.").push("vines");
        VINE_GROWTH_INTERVAL_TICKS = BUILDER
                .comment("Ticks to grow one vine level toward the stage cap. 24000 = 20 min.")
                .defineInRange("vine_growth_interval_ticks", 24000, 1, Integer.MAX_VALUE);
        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    public static int stageDurationTicks() {
        return SPEC.isLoaded() ? STAGE_DURATION_TICKS.get() : STAGE_DURATION_TICKS.getDefault();
    }

    public static int vineGrowthIntervalTicks() {
        return SPEC.isLoaded() ? VINE_GROWTH_INTERVAL_TICKS.get() : VINE_GROWTH_INTERVAL_TICKS.getDefault();
    }
}
