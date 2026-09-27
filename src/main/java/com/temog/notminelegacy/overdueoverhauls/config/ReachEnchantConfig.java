package com.temog.notminelegacy.overdueoverhauls.config;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Forge COMMON config for the Reach enchantment.
 * Registered in {@link com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls}.
 */
public final class ReachEnchantConfig {

    private ReachEnchantConfig() {}

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    public  static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.DoubleValue MAX_TOTAL_REACH_BONUS;

    static {
        BUILDER.comment("Reach enchantment.").push("reach_enchant");

        MAX_TOTAL_REACH_BONUS = BUILDER
                .comment("Most extra reach, in blocks, that one tool may carry in total. Applies to block",
                         "reach and attack range separately. Counts the tool's own built-in reach (Aether",
                         "Valkyrie tools give +3.5) PLUS the Reach enchantment; the enchantment's bonus is",
                         "trimmed so the sum never goes above this. 6.0 means the cap is only reachable by",
                         "a tool that already reaches far AND carries Reach III.")
                .defineInRange("max_total_reach_bonus", 6.0D, 0.0D, 32.0D);

        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    public static double maxTotalReachBonus() {
        return SPEC.isLoaded() ? MAX_TOTAL_REACH_BONUS.get() : MAX_TOTAL_REACH_BONUS.getDefault();
    }
}
