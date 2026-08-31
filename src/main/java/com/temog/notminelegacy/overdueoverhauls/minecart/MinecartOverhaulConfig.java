package com.temog.notminelegacy.overdueoverhauls.minecart;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * All configurable values for the Overdue Overhauls minecart overhaul.
 * Registered as a COMMON config so settings are shared between client and server.
 */
public final class MinecartOverhaulConfig {

    private MinecartOverhaulConfig() {}

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();

    // ─── Speed ─────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.DoubleValue MAX_SPEED;
    public static final ForgeConfigSpec.DoubleValue BOOSTED_MAX_SPEED;
    public static final ForgeConfigSpec.DoubleValue ACCELERATION_RATE;
    public static final ForgeConfigSpec.DoubleValue DECELERATION_RATE;

    // ─── Motion Governor ───────────────────────────────────────────────────

    public static final ForgeConfigSpec.BooleanValue USE_MOTION_GOVERNOR;
    public static final ForgeConfigSpec.BooleanValue DEBUG_MOTION_GOVERNOR;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_A_CAP_UP;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_A_CAP_DOWN;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_JERK_CAP;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_GAMMA;

    // ─── Train ─────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.IntValue MAX_TRAIN_LENGTH;
    public static final ForgeConfigSpec.BooleanValue CONSUME_CHAIN_ON_LINK;
    public static final ForgeConfigSpec.BooleanValue RETURN_CHAIN_ON_UNLINK;
    public static final ForgeConfigSpec.BooleanValue RETURN_CHAIN_ON_BREAK;
    public static final ForgeConfigSpec.DoubleValue TRAIN_CART_SPACING;
    public static final ForgeConfigSpec.DoubleValue WEIGHT_SPEED_PENALTY;

    // ─── Crash ─────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.DoubleValue SAFETY_SPEED_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue CRASH_DELTA_V_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue CART_MAX_HEALTH;
    public static final ForgeConfigSpec.DoubleValue DAMAGE_PER_IMPACT_SCALE;
    public static final ForgeConfigSpec.DoubleValue EJECT_VELOCITY_SCALE;
    public static final ForgeConfigSpec.DoubleValue PASSENGER_DAMAGE_SCALE;
    public static final ForgeConfigSpec.DoubleValue MAX_PASSENGER_DAMAGE;
    public static final ForgeConfigSpec.DoubleValue BLOCK_CRASH_SPEED_THRESHOLD;

    // ─── Engine ────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.DoubleValue ENGINE_POWER_SPEED;
    public static final ForgeConfigSpec.IntValue ENGINE_FUEL_BURN_RATE;
    public static final ForgeConfigSpec.DoubleValue ENGINE_UNDERWATER_SPEED_MULT;

    // ─── Furnace Minecart (Kinetic Smelter) ────────────────────────────

    public static final ForgeConfigSpec.BooleanValue ENABLE_KINETIC_SMELTING;
    public static final ForgeConfigSpec.DoubleValue KINETIC_SPEED_THRESHOLD;
    public static final ForgeConfigSpec.IntValue SMELT_TIME_TICKS;
    public static final ForgeConfigSpec.BooleanValue ENABLE_RAW_ORE_BONUS;
    public static final ForgeConfigSpec.IntValue RAW_ORE_BONUS_MIN;
    public static final ForgeConfigSpec.IntValue RAW_ORE_BONUS_MAX;
    public static final ForgeConfigSpec.BooleanValue ENABLE_PUSH_FUEL_PUSHER;
    public static final ForgeConfigSpec.DoubleValue REAR_PUSHER_EFFICIENCY;
    public static final ForgeConfigSpec.IntValue FURNACE_MAX_TRAIN;

    // ─── Boost / Powered Rail ──────────────────────────────────────────

    public static final ForgeConfigSpec.IntValue BOOST_STREAK_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue UNPOWERED_BRAKE_COEFF;
    public static final ForgeConfigSpec.DoubleValue ENGINE_MIN_SPEED_FOR_BOOST;
    public static final ForgeConfigSpec.DoubleValue BOOSTED_BRAKE_PENALTY;
    public static final ForgeConfigSpec.DoubleValue BOOSTED_CURVE_PENALTY;
    public static final ForgeConfigSpec.DoubleValue BOOSTED_GRADE_PENALTY;
    public static final ForgeConfigSpec.BooleanValue ALLOW_COUPLER_BREAK_FROM_GOVERNOR;

    // ─── Debug ─────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.BooleanValue DEBUG_BOOST_STATE;
    public static final ForgeConfigSpec.BooleanValue DEBUG_RAIL_HOLD;
    public static final ForgeConfigSpec.BooleanValue DEBUG_COUPLER_BREAK;

    // ─── Performance ───────────────────────────────────────────────────

    public static final ForgeConfigSpec.BooleanValue PERF_DEBUG;
    public static final ForgeConfigSpec.IntValue PERF_SAMPLE_EVERY_TICKS;
    public static final ForgeConfigSpec.BooleanValue VALIDATE_NO_BEHAVIOR_CHANGE;

    static {
        BUILDER.push("minecartOverhaul");

        // ── Speed ──────────────────────────────────────────────────────
        BUILDER.comment("Speed settings for the minecart overhaul")
               .push("speed");

        MAX_SPEED = BUILDER
                .comment("Base maximum minecart cruise speed in blocks/sec (vanilla = 8). Default: 36")
                .defineInRange("maxSpeed", 36.0, 8.0, 256.0);

        BOOSTED_MAX_SPEED = BUILDER
                .comment("Maximum speed when on powered rails, in blocks/sec. Default: 64")
                .defineInRange("boostedMaxSpeed", 64.0, 8.0, 256.0);

        ACCELERATION_RATE = BUILDER
                .comment("Acceleration rate in blocks/sec² when holding W. Default: 16")
                .defineInRange("accelerationRate", 16.0, 1.0, 100.0);

        DECELERATION_RATE = BUILDER
                .comment("Deceleration rate in blocks/sec² when holding S. Default: 32")
                .defineInRange("decelerationRate", 32.0, 1.0, 200.0);

        BUILDER.pop();

        // ── Motion Governor ────────────────────────────────────────────
        BUILDER.comment("End-of-tick motion governor (single-writer finalizer)")
               .push("motionGovernor");

        USE_MOTION_GOVERNOR = BUILDER
                .comment("Enable the motion governor finalizer. When true, speed/accel caps are enforced once at end-of-tick. Default: true")
                .define("enabled", true);

        DEBUG_MOTION_GOVERNOR = BUILDER
                .comment("Log per-cart governor decisions each tick (verbose). Default: false")
                .define("debugLogging", false);

        GOVERNOR_A_CAP_UP = BUILDER
                .comment("Global default max positive acceleration in b/s². Train profiles override this. Default: 16")
                .defineInRange("aCapUpBps2", 16.0, 0.1, 200.0);

        GOVERNOR_A_CAP_DOWN = BUILDER
                .comment("Global default max negative acceleration (braking) in b/s². Default: 32")
                .defineInRange("aCapDownBps2", 32.0, 0.1, 400.0);

        GOVERNOR_JERK_CAP = BUILDER
                .comment("Global jerk limit in b/s³. 0 = disabled. Default: 0")
                .defineInRange("jerkCapBps3", 0.0, 0.0, 1000.0);

        GOVERNOR_GAMMA = BUILDER
                .comment("Headroom exponent for soft approach to speed cap. 0 = linear (no softening). Default: 0")
                .defineInRange("gamma", 0.0, 0.0, 5.0);

        BUILDER.pop();

        // ── Train ──────────────────────────────────────────────────────
        BUILDER.comment("Minecart train / chaining settings")
               .push("train");

        MAX_TRAIN_LENGTH = BUILDER
                .comment("Maximum number of carts in a single train. Default: 8")
                .defineInRange("maxTrainLength", 8, 2, 32);

        CONSUME_CHAIN_ON_LINK = BUILDER
                .comment("Consume a Chain item when linking two carts. Default: true")
                .define("consumeChainOnLink", true);

        RETURN_CHAIN_ON_UNLINK = BUILDER
                .comment("Return a Chain item when manually unlinking carts. Default: true")
                .define("returnChainOnUnlink", true);

        RETURN_CHAIN_ON_BREAK = BUILDER
                .comment("Drop Chain items when a linked cart is destroyed. Default: true")
                .define("returnChainOnBreak", true);

        TRAIN_CART_SPACING = BUILDER
                .comment("Target distance between linked cart centers in blocks. Default: 1.8")
                .defineInRange("cartSpacing", 1.8, 1.0, 5.0);

        WEIGHT_SPEED_PENALTY = BUILDER
                .comment("Percent max-speed reduction per extra cart in a train. E.g. 5 = 5% slower per cart. Default: 5")
                .defineInRange("weightSpeedPenalty", 5.0, 0.0, 50.0);

        BUILDER.pop();

        // ── Crash ──────────────────────────────────────────────────────
        BUILDER.comment("High-speed crash system settings")
               .push("crash");

        SAFETY_SPEED_THRESHOLD = BUILDER
                .comment("Speed (blocks/sec) above which crashes eject + damage passengers. Default: 27")
                .defineInRange("safetySpeedThreshold", 27.0, 0.0, 256.0);

        CRASH_DELTA_V_THRESHOLD = BUILDER
                .comment("Minimum sudden speed drop (blocks/sec) to trigger a crash event. Default: 6")
                .defineInRange("crashDeltaVThreshold", 6.0, 1.0, 50.0);

        CART_MAX_HEALTH = BUILDER
                .comment("Maximum health for each minecart (like mob HP). Default: 40")
                .defineInRange("cartMaxHealth", 40.0, 1.0, 1000.0);

        DAMAGE_PER_IMPACT_SCALE = BUILDER
                .comment("Cart damage = deltaV_blocksPerSec * this value. Default: 3.0")
                .defineInRange("damagePerImpactScale", 3.0, 0.0, 100.0);

        EJECT_VELOCITY_SCALE = BUILDER
                .comment("Fraction of cart velocity transferred to the ejected passenger. Default: 0.8")
                .defineInRange("ejectVelocityScale", 0.8, 0.0, 5.0);

        PASSENGER_DAMAGE_SCALE = BUILDER
                .comment("Passenger damage = deltaV_blocksPerSec * this value. Default: 0.5")
                .defineInRange("passengerDamageScale", 0.5, 0.0, 10.0);

        MAX_PASSENGER_DAMAGE = BUILDER
                .comment("Cap on passenger crash damage (20 = 10 hearts). Default: 20")
                .defineInRange("maxPassengerDamage", 20.0, 0.0, 1000.0);

        BLOCK_CRASH_SPEED_THRESHOLD = BUILDER
                .comment("Speed (blocks/sec) above which hitting a blocking wall destroys the cart. Corresponds to the orange/red zone of the speed bar. Default: 24")
                .defineInRange("blockCrashSpeedThreshold", 24.0, 1.0, 256.0);

        BUILDER.pop();

        // ── Engine ─────────────────────────────────────────────────────
        BUILDER.comment("Blast Furnace Minecart engine settings")
               .push("engine");

        ENGINE_POWER_SPEED = BUILDER
                .comment("Cruise speed (blocks/sec) that a fueled engine maintains without powered rails. Default: 32")
                .defineInRange("enginePowerSpeed", 32.0, 1.0, 256.0);

        ENGINE_FUEL_BURN_RATE = BUILDER
                .comment("Fuel ticks consumed per game tick. Higher = burns faster. Default: 3")
                .defineInRange("fuelBurnRate", 3, 1, 20);

        ENGINE_UNDERWATER_SPEED_MULT = BUILDER
                .comment("Speed multiplier for engine cruise when the engine is in water (0.0-1.0). Default: 0.5")
                .defineInRange("underwaterSpeedMult", 0.5, 0.0, 1.0);

        BUILDER.pop();

        // ── Furnace Minecart (Kinetic Smelter) ────────────────────────────
        BUILDER.comment("Furnace Minecart kinetic smelter settings")
               .push("furnaceMinecart");

        ENABLE_KINETIC_SMELTING = BUILDER
                .comment("Enable kinetic smelting (smelts only while the cart is moving). Default: true")
                .define("enableKineticSmelting", true);

        KINETIC_SPEED_THRESHOLD = BUILDER
                .comment("Minimum cart speed in blocks/sec for smelting to progress. Default: 2.0")
                .defineInRange("kineticSpeedThreshold", 2.0, 0.0, 64.0);

        SMELT_TIME_TICKS = BUILDER
                .comment("Ticks to smelt one item (vanilla furnace = 200). Default: 200")
                .defineInRange("smeltTimeTicks", 200, 20, 6000);

        ENABLE_RAW_ORE_BONUS = BUILDER
                .comment("Enable bonus nuggets when smelting raw ore. Default: true")
                .define("enableRawOreBonus", true);

        RAW_ORE_BONUS_MIN = BUILDER
                .comment("Minimum bonus nuggets from raw ore smelting. Default: 3")
                .defineInRange("rawOreBonusMin", 3, 1, 16);

        RAW_ORE_BONUS_MAX = BUILDER
                .comment("Maximum bonus nuggets from raw ore smelting. Default: 6")
                .defineInRange("rawOreBonusMax", 6, 1, 16);

        ENABLE_PUSH_FUEL_PUSHER = BUILDER
                .comment("Enable the push fuel slot providing engine power. Default: true")
                .define("enablePushFuelPusher", true);

        REAR_PUSHER_EFFICIENCY = BUILDER
                .comment("Push efficiency when cart is at the rear of a train (0.0-1.0). Default: 0.5")
                .defineInRange("rearPusherEfficiency", 0.5, 0.0, 1.0);

        FURNACE_MAX_TRAIN = BUILDER
                .comment("Maximum train size when a Furnace Minecart is the engine (including itself). Default: 5")
                .defineInRange("furnaceMaxTrain", 5, 2, 16);

        BUILDER.pop();

        // ── Boost / Powered Rail ───────────────────────────────────────
        BUILDER.comment("Powered-rail boost streak and brake settings")
               .push("boost");

        BOOST_STREAK_THRESHOLD = BUILDER
                .comment("Number of consecutive distinct powered rails a train must cross to enter boosted mode. Default: 12")
                .defineInRange("streakThreshold", 12, 1, 64);

        UNPOWERED_BRAKE_COEFF = BUILDER
                .comment("Braking deceleration (b/s²) applied when any cart is on an unpowered powered rail. Default: 48")
                .defineInRange("unpoweredBrakeCoeff", 48.0, 1.0, 200.0);

        ENGINE_MIN_SPEED_FOR_BOOST = BUILDER
                .comment("Minimum speed (b/s) an engine cart must have before powered rails provide an assist boost. Default: 4")
                .defineInRange("engineMinSpeedForBoost", 4.0, 0.0, 64.0);

        BOOSTED_BRAKE_PENALTY = BUILDER
                .comment("Multiplier on brake effectiveness while in boosted mode (< 1.0 = weaker brakes). Default: 0.6")
                .defineInRange("boostedBrakePenalty", 0.6, 0.1, 2.0);

        BOOSTED_CURVE_PENALTY = BUILDER
                .comment("Extra curve resistance multiplier while in boosted mode. Default: 1.5")
                .defineInRange("boostedCurvePenalty", 1.5, 1.0, 5.0);

        BOOSTED_GRADE_PENALTY = BUILDER
                .comment("Extra grade (slope) resistance multiplier while in boosted mode. Default: 1.3")
                .defineInRange("boostedGradePenalty", 1.3, 1.0, 5.0);

        ALLOW_COUPLER_BREAK_FROM_GOVERNOR = BUILDER
                .comment("Allow chain integrity/sequence violations caused by governor speed clamping to break couplers. "
                       + "When false (default), coupler break checks are suppressed for governor-induced tension. Default: false")
                .define("allowCouplerBreakFromGovernor", false);

        BUILDER.pop();

        // ── Debug ──────────────────────────────────────────────────────
        BUILDER.comment("Debug logging flags (all off by default)")
               .push("debug");

        DEBUG_BOOST_STATE = BUILDER
                .comment("Log powered-rail streak and boosted-mode transitions. Default: false")
                .define("debugBoostState", false);

        DEBUG_RAIL_HOLD = BUILDER
                .comment("Log unpowered-rail brake hold events. Default: false")
                .define("debugRailHold", false);

        DEBUG_COUPLER_BREAK = BUILDER
                .comment("Log coupler break suppression events (when governor clamping is blocked from triggering breaks). Default: false")
                .define("debugCouplerBreak", false);

        BUILDER.pop();

        // ── Performance ────────────────────────────────────────────────
        BUILDER.comment("Performance profiling and validation (developer tools)")
               .push("performance");

        PERF_DEBUG = BUILDER
                .comment("Enable per-tick Phase-B timing profiler. Prints summary every perfSampleEveryTicks ticks. Default: false")
                .define("perfDebug", false);

        PERF_SAMPLE_EVERY_TICKS = BUILDER
                .comment("Ticks between profiler summary lines (only when perfDebug=true). Default: 100")
                .defineInRange("perfSampleEveryTicks", 100, 10, 10000);

        VALIDATE_NO_BEHAVIOR_CHANGE = BUILDER
                .comment("When perfDebug is also true, log a warning if governor intervention exceeds expected bounds. Default: false")
                .define("validateNoBehaviorChange", false);

        BUILDER.pop();

        BUILDER.pop(); // minecartOverhaul
    }

    public static final ForgeConfigSpec SPEC = BUILDER.build();
}
