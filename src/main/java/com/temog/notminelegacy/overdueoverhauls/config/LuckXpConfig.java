package com.temog.notminelegacy.overdueoverhauls.config;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * Forge COMMON config for the Luck/Bad Luck XP-orb tier modifier.
 * Registered in {@link com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls}.
 */
public final class LuckXpConfig {

    private LuckXpConfig() {}

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();
    public  static final ForgeConfigSpec SPEC;

    public static final ForgeConfigSpec.BooleanValue ENABLED;
    public static final ForgeConfigSpec.BooleanValue MOB_KILLS;
    public static final ForgeConfigSpec.BooleanValue BLOCK_BREAKS;
    public static final ForgeConfigSpec.BooleanValue XP_BOTTLES;
    public static final ForgeConfigSpec.IntValue MAX_EFFECT_LEVEL;
    public static final ForgeConfigSpec.DoubleValue PIN_CHANCE_AT_MAX_LEVEL;
    public static final ForgeConfigSpec.DoubleValue STATIC_MODIFIER_MAX;

    static {
        BUILDER.comment("Luck / Bad Luck XP-orb tier modifier.").push("luck_xp");

        ENABLED = BUILDER
                .comment("Master enable for the Luck/Bad Luck XP modifier.")
                .define("enabled", true);
        MOB_KILLS = BUILDER
                .comment("Apply the modifier to mob-kill XP drops.")
                .define("affect_mob_kills", true);
        BLOCK_BREAKS = BUILDER
                .comment("Apply the modifier to block-break XP drops.")
                .define("affect_block_breaks", true);
        XP_BOTTLES = BUILDER
                .comment("Apply the modifier to thrown XP bottle rolls.")
                .define("affect_xp_bottles", true);
        MAX_EFFECT_LEVEL = BUILDER
                .comment("Status effect level at which the modifier caps out.")
                .defineInRange("max_effect_level", 3, 1, 10);
        PIN_CHANCE_AT_MAX_LEVEL = BUILDER
                .comment("Chance to pin a flex XP roll to its best/worst bound at max effect level.")
                .defineInRange("pin_chance_at_max_level", 0.80D, 0.0D, 1.0D);
        STATIC_MODIFIER_MAX = BUILDER
                .comment("Multiplier applied to static (mob-kill) XP at max effect level.")
                .defineInRange("static_modifier_max", 1.35D, 1.0D, 4.0D);

        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    public static boolean enabled() {
        return SPEC.isLoaded() ? ENABLED.get() : ENABLED.getDefault();
    }

    public static boolean affectMobKills() {
        return SPEC.isLoaded() ? MOB_KILLS.get() : MOB_KILLS.getDefault();
    }

    public static boolean affectBlockBreaks() {
        return SPEC.isLoaded() ? BLOCK_BREAKS.get() : BLOCK_BREAKS.getDefault();
    }

    public static boolean affectXpBottles() {
        return SPEC.isLoaded() ? XP_BOTTLES.get() : XP_BOTTLES.getDefault();
    }

    public static int maxEffectLevel() {
        return SPEC.isLoaded() ? MAX_EFFECT_LEVEL.get() : MAX_EFFECT_LEVEL.getDefault();
    }

    public static double pinChanceAtMaxLevel() {
        return SPEC.isLoaded() ? PIN_CHANCE_AT_MAX_LEVEL.get() : PIN_CHANCE_AT_MAX_LEVEL.getDefault();
    }

    public static double staticModifierMax() {
        return SPEC.isLoaded() ? STATIC_MODIFIER_MAX.get() : STATIC_MODIFIER_MAX.getDefault();
    }
}
