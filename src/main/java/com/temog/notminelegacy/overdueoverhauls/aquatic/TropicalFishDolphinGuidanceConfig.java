package com.temog.notminelegacy.overdueoverhauls.aquatic;

import net.minecraftforge.common.ForgeConfigSpec;

public final class TropicalFishDolphinGuidanceConfig {

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();

    public static final ForgeConfigSpec.IntValue REEF_SEARCH_RADIUS;
    public static final ForgeConfigSpec.IntValue REEF_VALIDATION_RADIUS;
    public static final ForgeConfigSpec.IntValue REEF_VALIDATION_SAMPLE_STEP;
    public static final ForgeConfigSpec.IntValue REEF_MIN_CORAL_HITS;
    public static final ForgeConfigSpec.IntValue REEF_MIN_WATER_DEPTH;

    public static final ForgeConfigSpec.IntValue GUIDANCE_TIMEOUT_TICKS;
    public static final ForgeConfigSpec.DoubleValue ARRIVAL_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue DISENGAGE_DISTANCE;

    public static final ForgeConfigSpec.BooleanValue REEF_FALLBACK_ENABLED;
    public static final ForgeConfigSpec.BooleanValue SEA_VILLAGE_GUIDANCE_ENABLED;
    public static final ForgeConfigSpec.IntValue SEA_VILLAGE_SEARCH_RADIUS;

    public static final ForgeConfigSpec.IntValue SOUND_CADENCE_TICKS;
    public static final ForgeConfigSpec.IntValue PARTICLE_CADENCE_TICKS;

    public static final ForgeConfigSpec SPEC;

    static {
        BUILDER.push("tropicalFishDolphinGuidance");

        BUILDER.comment("Warm-ocean reef search and validation settings")
                .push("reefSearch");

        REEF_SEARCH_RADIUS = BUILDER
                .comment("Maximum reef-search radius in blocks for Tropical Fish-fed dolphins")
                .defineInRange("reefSearchRadius", 512, 64, 4096);

        REEF_VALIDATION_RADIUS = BUILDER
                .comment("Horizontal sample radius in blocks used to validate coral-rich warm-ocean reef candidates")
                .defineInRange("reefValidationRadius", 12, 4, 48);

        REEF_VALIDATION_SAMPLE_STEP = BUILDER
                .comment("Sample spacing in blocks when validating or scanning reef candidates")
                .defineInRange("reefValidationSampleStep", 4, 1, 16);

        REEF_MIN_CORAL_HITS = BUILDER
                .comment("Minimum coral-positive samples required before a warm ocean is treated as a reef")
                .defineInRange("reefMinCoralHits", 8, 1, 256);

        REEF_MIN_WATER_DEPTH = BUILDER
                .comment("Minimum vertical water depth required for a reef sample to count")
                .defineInRange("reefMinWaterDepth", 4, 1, 16);

        BUILDER.pop();

        BUILDER.comment("Treasure-guidance lifecycle settings")
                .push("guidance");

        GUIDANCE_TIMEOUT_TICKS = BUILDER
                .comment("Maximum active guidance time in ticks before the tropical-fish guidance state expires")
                .defineInRange("guidanceTimeoutTicks", 1800, 100, 12000);

        ARRIVAL_THRESHOLD = BUILDER
                .comment("Distance in blocks that counts as arriving at a reef or Sea Village target")
                .defineInRange("arrivalThreshold", 4.0D, 1.0D, 32.0D);

        DISENGAGE_DISTANCE = BUILDER
                .comment("Distance in blocks before the fed player is treated as disengaged from the dolphin")
                .defineInRange("disengageDistance", 48.0D, 8.0D, 256.0D);

        BUILDER.pop();

        BUILDER.comment("Optional Sea Village routing used when Tidal Accord and Sea Dwellers are fully available")
                .push("seaVillage");

        REEF_FALLBACK_ENABLED = BUILDER
                .comment("If true, Tropical Fish falls back to warm-ocean coral reef guidance when Sea Village routing is unavailable")
                .define("reefFallbackEnabled", true);

        SEA_VILLAGE_GUIDANCE_ENABLED = BUILDER
                .comment("Enable Tidal Accord Sea Village guidance when NML, Tidal Accord, and RealmRPG: Sea Dwellers are all loaded and Tidal Accord has registered its bridge")
                .define("seaVillageGuidanceEnabled", true);

        SEA_VILLAGE_SEARCH_RADIUS = BUILDER
                .comment("Maximum search radius in blocks for Sea Village lookups triggered by Tropical Fish-fed dolphins")
                .defineInRange("seaVillageSearchRadius", 1536, 128, 8192);

        BUILDER.pop();

        BUILDER.comment("Audio and particle cadence while a dolphin is actively guiding a player")
                .push("feedback");

        SOUND_CADENCE_TICKS = BUILDER
                .comment("Ticks between low-volume dolphin guidance swim sounds")
                .defineInRange("soundCadenceTicks", 60, 5, 400);

        PARTICLE_CADENCE_TICKS = BUILDER
                .comment("Ticks between guidance particle pulses")
                .defineInRange("particleCadenceTicks", 12, 1, 200);

        BUILDER.pop();
        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    private TropicalFishDolphinGuidanceConfig() {
    }
}