package com.temog.notminelegacy.overdueoverhauls.minecart;

import net.minecraftforge.common.ForgeConfigSpec;

/**
 * All configurable values for the Overdue Overhauls minecart overhaul.
 * <p>
 * Registered as a COMMON config. It is NOT synced to clients: each side reads its
 * own local file. The client HUD receives the server's values over the network
 * rather than reading this config.
 */
public final class MinecartOverhaulConfig {

    private MinecartOverhaulConfig() {}

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();

    // ─── Speed ─────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.DoubleValue MAX_SPEED;
    public static final ForgeConfigSpec.DoubleValue BOOSTED_MAX_SPEED_BPS;

    // ─── Motion Governor ───────────────────────────────────────────────────

    public static final ForgeConfigSpec.BooleanValue USE_MOTION_GOVERNOR;
    public static final ForgeConfigSpec.BooleanValue DEBUG_MOTION_GOVERNOR;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_A_CAP_UP;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_A_CAP_DOWN;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_JERK_CAP;
    public static final ForgeConfigSpec.DoubleValue GOVERNOR_GAMMA;
    public static final ForgeConfigSpec.BooleanValue GOVERNOR_EXEMPT_BRAKES;

    // ─── Train ─────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.IntValue MAX_TRAIN_LENGTH;
    public static final ForgeConfigSpec.BooleanValue CONSUME_CHAIN_ON_LINK;
    public static final ForgeConfigSpec.BooleanValue RETURN_CHAIN_ON_UNLINK;
    public static final ForgeConfigSpec.BooleanValue RETURN_CHAIN_ON_BREAK;
    public static final ForgeConfigSpec.DoubleValue TRAIN_CART_SPACING;
    public static final ForgeConfigSpec.DoubleValue WEIGHT_SPEED_PENALTY;
    public static final ForgeConfigSpec.BooleanValue IDLE_TRAIN_COAST;
    public static final ForgeConfigSpec.DoubleValue DRIVERLESS_FRICTION;
    public static final ForgeConfigSpec.DoubleValue POWERED_RAIL_ADDITIVE_BOOST;
    public static final ForgeConfigSpec.BooleanValue RIDER_BRAKES_ENGINE_TRAINS;
    public static final ForgeConfigSpec.BooleanValue DRIVERLESS_FRICTION_ON_RAILS;
    public static final ForgeConfigSpec.BooleanValue SLOPE_ROLLBACK;

    // ─── Crash ─────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.DoubleValue CRASH_DELTA_V_THRESHOLD;
    public static final ForgeConfigSpec.DoubleValue CART_MAX_HEALTH;
    public static final ForgeConfigSpec.DoubleValue EJECT_VELOCITY_SCALE;
    public static final ForgeConfigSpec.DoubleValue PASSENGER_DAMAGE_SCALE;
    public static final ForgeConfigSpec.DoubleValue MAX_PASSENGER_DAMAGE;
    public static final ForgeConfigSpec.DoubleValue BLOCK_CRASH_SPEED_THRESHOLD;

    // ─── Collision ─────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.DoubleValue RAM_SPEED_THRESHOLD_BPS;
    public static final ForgeConfigSpec.BooleanValue RAM_DAMAGES_PLAYERS;
    public static final ForgeConfigSpec.DoubleValue LARGE_ENTITY_BREAK_SPEED_BPS;
    public static final ForgeConfigSpec.DoubleValue RIDER_DAMAGE_MULTIPLIER;
    public static final ForgeConfigSpec.BooleanValue RIDER_RESISTANCE_INCLUDES_BOATS;
    public static final ForgeConfigSpec.DoubleValue PICKAXE_HIT_DAMAGE;
    public static final ForgeConfigSpec.BooleanValue CARTS_TAKE_ENVIRONMENTAL_DAMAGE;
    public static final ForgeConfigSpec.BooleanValue PLAYERS_PUSH_IDLE_TRAINS;
    public static final ForgeConfigSpec.DoubleValue RAM_BASE_DAMAGE;
    public static final ForgeConfigSpec.DoubleValue RAM_DAMAGE_PER_BPS;
    public static final ForgeConfigSpec.DoubleValue RAM_MAX_DAMAGE;
    public static final ForgeConfigSpec.DoubleValue RAM_MAX_PLAYER_DAMAGE;
    public static final ForgeConfigSpec.DoubleValue RAM_KNOCKBACK_SCALE;
    public static final ForgeConfigSpec.DoubleValue RAM_SPEED_LOSS_PER_HIT;
    public static final ForgeConfigSpec.DoubleValue RAM_MAX_SPEED_LOSS_PER_TICK;

    // ─── Engine ────────────────────────────────────────────────────────────

    public static final ForgeConfigSpec.DoubleValue ENGINE_POWER_SPEED;
    public static final ForgeConfigSpec.IntValue ENGINE_FUEL_BURN_PER_TICK;
    public static final ForgeConfigSpec.DoubleValue ENGINE_UNDERWATER_SPEED_MULT;
    public static final ForgeConfigSpec.BooleanValue ENGINE_BURN_WHILE_STOPPED;

    // ─── Furnace Minecart (distance-clock smelter) ─────────────────────

    public static final ForgeConfigSpec.IntValue FURNACE_BLOCKS_PER_SMELT;
    public static final ForgeConfigSpec.DoubleValue FURNACE_MAX_SMELT_RATE;
    public static final ForgeConfigSpec.DoubleValue FURNACE_MIN_SMELT_SPEED;

    // ─── Train logistics (hopper carts, neighbours only) ───────────────

    public static final ForgeConfigSpec.BooleanValue LOGISTICS_ENABLED;
    public static final ForgeConfigSpec.IntValue LOGISTICS_INTERVAL;
    public static final ForgeConfigSpec.DoubleValue LOGISTICS_MIN_TRANSFER_SPEED;
    public static final ForgeConfigSpec.BooleanValue LOGISTICS_PULL_OUTPUT;
    public static final ForgeConfigSpec.BooleanValue LOGISTICS_TNT_PRIMING;

    // ─── Cargo hold (open top: raw ores and cauldron fluids) ───────────

    public static final ForgeConfigSpec.BooleanValue CARGO_ENABLED;
    public static final ForgeConfigSpec.IntValue CARGO_INTAKE_INTERVAL;
    public static final ForgeConfigSpec.BooleanValue CARGO_HOPPER_PULL;
    public static final ForgeConfigSpec.BooleanValue CARGO_PRECIPITATION;
    public static final ForgeConfigSpec.BooleanValue CARGO_DRIPSTONE;
    public static final ForgeConfigSpec.BooleanValue CARGO_LAVA_DAMAGE;
    public static final ForgeConfigSpec.BooleanValue CARGO_COMPARATOR;
    public static final ForgeConfigSpec.DoubleValue CARGO_MASS_SOLID_LEVEL;
    public static final ForgeConfigSpec.DoubleValue CARGO_MASS_WATER_LEVEL;
    public static final ForgeConfigSpec.DoubleValue CARGO_MASS_POWDER_SNOW_LEVEL;
    public static final ForgeConfigSpec.DoubleValue CARGO_MASS_LAVA_LEVEL;

    // ─── Train tension (power / load / chain model; off by default) ────

    public static final ForgeConfigSpec.BooleanValue TENSION_ENABLED;
    public static final ForgeConfigSpec.DoubleValue TENSION_ENGINE_PULL;
    public static final ForgeConfigSpec.ConfigValue<String> TENSION_FUEL_POWER_MODE;
    public static final ForgeConfigSpec.DoubleValue TENSION_RIDER_PULL;
    public static final ForgeConfigSpec.DoubleValue TENSION_RIDER_RATED_SPEED;
    public static final ForgeConfigSpec.DoubleValue TENSION_ROLLING_RESISTANCE;
    public static final ForgeConfigSpec.DoubleValue TENSION_AIR_DRAG;
    public static final ForgeConfigSpec.DoubleValue TENSION_GRADE_ACCEL;
    public static final ForgeConfigSpec.DoubleValue TENSION_COUPLER_TEAR_LIMIT;
    public static final ForgeConfigSpec.DoubleValue TENSION_BUFFER_LIMIT;
    public static final ForgeConfigSpec.DoubleValue TENSION_POWERED_RAIL_ASSIST;
    public static final ForgeConfigSpec.DoubleValue TENSION_TEAR_OVERLOAD;
    public static final ForgeConfigSpec.IntValue TENSION_TEAR_TICKS;
    public static final ForgeConfigSpec.ConfigValue<Double> TENSION_TEAR_INSTANT_RATIO;
    public static final ForgeConfigSpec.DoubleValue TENSION_STRAIN_WARN;
    public static final ForgeConfigSpec.BooleanValue TENSION_FEEDBACK;
    public static final ForgeConfigSpec.BooleanValue TENSION_PUSHING;
    public static final ForgeConfigSpec.DoubleValue TENSION_PUSH_CAPTURE_SPEED;
    public static final ForgeConfigSpec.DoubleValue TENSION_PUSH_CONTACT_GAP;
    public static final ForgeConfigSpec.DoubleValue TENSION_PUSH_RELEASE_GAP;
    public static final ForgeConfigSpec.IntValue TENSION_PUSH_RELEASE_TICKS;

    // ─── Boost / Powered Rail ──────────────────────────────────────────

    public static final ForgeConfigSpec.IntValue BOOST_STREAK_THRESHOLD;
    public static final ForgeConfigSpec.IntValue BOOST_STREAK_GRACE_RAILS;
    public static final ForgeConfigSpec.BooleanValue BOOST_LIFTS_DRIVEN_TRAINS;
    public static final ForgeConfigSpec.DoubleValue UNPOWERED_BRAKE_COEFF;
    public static final ForgeConfigSpec.DoubleValue ENGINE_MIN_SPEED_FOR_BOOST;
    public static final ForgeConfigSpec.DoubleValue BOOSTED_BRAKE_PENALTY;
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

    // ─── Train visuals ─────────────────────────────────────────────────

    public static final ForgeConfigSpec.BooleanValue TRAIN_MOTION_STREAM;
    public static final ForgeConfigSpec.IntValue RENDER_DELAY_TICKS;

    static {
        BUILDER.push("minecartOverhaul");

        // ── Speed ──────────────────────────────────────────────────────
        BUILDER.comment("Speed settings for the minecart overhaul")
               .push("speed");

        MAX_SPEED = BUILDER
                .comment("Base maximum minecart cruise speed in blocks/sec (vanilla = 8). "
                       + "Capped at 64 (the physics ceiling); older configs allowed up to 256 but were already limited to 64 in play, "
                       + "and a value above 64 is reset to the default by Forge. Default: 36")
                .defineInRange("maxSpeed", 36.0, 8.0, 64.0);

        BOOSTED_MAX_SPEED_BPS = BUILDER
                .comment("Top speed in boosted (powered-streak) mode, b/s. 64 is the hard ceiling. "
                       + "Must be >= maxSpeed; a lower value is raised to maxSpeed. "
                       + "Replaces the old boostedMaxSpeed key, which was never read; a stale boostedMaxSpeed entry is ignored. Default: 48")
                .defineInRange("boostedMaxSpeedBps", 48.0, 8.0, 64.0);

        BUILDER.pop();

        // ── Motion Governor ────────────────────────────────────────────
        BUILDER.comment("End-of-tick motion governor (single-writer finalizer). "
                      + "The caps, jerk and gamma below drive the 'default' physics profile.")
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

        GOVERNOR_EXEMPT_BRAKES = BUILDER
                .comment("Deliberate brakes (unpowered powered rail, player brake) and external hard stops "
                       + "(crashes, collisions) bypass the deceleration cap; when false the governor limits "
                       + "them to aCapDownBps2. Default: true")
                .define("exemptDeliberateBrakes", true);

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
                .comment("Target 3D distance between linked cart centers in blocks (measured along slopes, so the horizontal gap on an incline is smaller). Default: 1.8")
                .defineInRange("cartSpacing", 1.8, 1.0, 2.2);

        WEIGHT_SPEED_PENALTY = BUILDER
                .comment("Percent max-speed reduction per unit of train mass above 1 (empty minecart = 1). E.g. 5 = 5% slower per unit. "
                       + "The weight multiplier never goes below 20%. Default: 5")
                .defineInRange("weightSpeedPenalty", 5.0, 0.0, 50.0);

        IDLE_TRAIN_COAST = BUILDER
                .comment("When true, trains with no driver and no engine coast instead of being frozen in place. Default: false")
                .define("idleTrainCoast", false);

        DRIVERLESS_FRICTION = BUILDER
                .comment("Per-tick velocity multiplier (1.0 = no friction) for unridden single carts with no fueled engine. "
                       + "See driverlessFrictionOnRails for the on-rail case. "
                       + "Applies to linked idle trains only when idleTrainCoast is true. Default: 0.95")
                .defineInRange("driverlessFriction", 0.95, 0.80, 1.0);

        POWERED_RAIL_ADDITIVE_BOOST = BUILDER
                .comment("Extra blocks/tick added each tick while an unridden cart or idle train moves over an active powered rail "
                       + "(vanilla's push is 0.06). It does not raise speed above speed.maxSpeed. "
                       + "Idle trains need idleTrainCoast=true. Ridden carts and fueled engines are unaffected. 0 = off. Default: 0.0")
                .defineInRange("poweredRailAdditiveBoost", 0.0, 0.0, 0.2);

        RIDER_BRAKES_ENGINE_TRAINS = BUILDER
                .comment("Allow a rider to brake a train driven by a Blast Furnace engine. Default: true")
                .define("riderBrakesEngineTrains", true);

        DRIVERLESS_FRICTION_ON_RAILS = BUILDER
                .comment("When false, driverlessFriction only applies to unridden carts that are off the rails or derailing; "
                       + "on rails the normal minecart slowdown applies, as in vanilla. "
                       + "Set true for the old, stickier pass-1 behaviour. Default: false")
                .define("driverlessFrictionOnRails", false);

        SLOPE_ROLLBACK = BUILDER
                .comment("A single unlinked, unridden cart that stops on an ascending rail rolls back down. "
                       + "Carts held by an unpowered powered rail and linked trains never roll. Default: true")
                .define("slopeRollback", true);

        BUILDER.pop();

        // ── Logistics (neighbours only) ────────────────────────────────
        BUILDER.comment("Train logistics: hopper carts move items from the front of the moving train to the back")
               .push("logistics");

        LOGISTICS_ENABLED = BUILDER
                .comment("Coupled hopper carts move items from the front of the moving train to the back: a hopper cart takes from the cart coupled directly AHEAD of it and gives to the cart coupled directly BEHIND it "
                       + "(furnace carts take smeltables only; Blast Furnace carts take fuel; TNT carts are primed; cargo carts, chest carts and further hopper carts take items), only while the train is moving. "
                       + "Only hopper carts move items; no other cart passes items on by itself.")
                .define("enabled", true);

        LOGISTICS_INTERVAL = BUILDER
                .comment("Ticks between transfer attempts of one hopper cart. Each attempt moves at most one item out of the hopper cart "
                       + "and pulls at most one item of furnace output into it. A hopper cart that receives an item waits one interval "
                       + "before passing it on. Vanilla block hopper = 8.")
                .defineInRange("transferIntervalTicks", 8, 1, 40);

        LOGISTICS_MIN_TRANSFER_SPEED = BUILDER
                .comment("Minimum train speed, in blocks per second, for hopper carts to transfer anything (push, pull or TNT priming). "
                       + "Below it, or when stopped, nothing moves. Must be above 0. Default 0.5.")
                .defineInRange("minTransferSpeed", 0.5, 0.05, 20.0);

        LOGISTICS_PULL_OUTPUT = BUILDER
                .comment("Hopper carts pull smelted results from a furnace cart coupled directly ahead of them "
                       + "into their own slots, then pass them on to the cart behind. "
                       + "Also gates pulling ore from a cargo cart ahead (together with cargo.hopperPull).")
                .define("pullFurnaceOutput", true);

        LOGISTICS_TNT_PRIMING = BUILDER
                .comment("A fire charge or flint and steel in a coupled hopper cart primes an unprimed TNT cart coupled directly behind it, "
                       + "once that TNT cart has been its neighbour for 3 seconds of travel. "
                       + "Turn off on servers where coupling should never arm TNT.")
                .define("tntPriming", true);

        BUILDER.pop();

        // ── Crash ──────────────────────────────────────────────────────
        BUILDER.comment("High-speed crash system settings")
               .push("crash");

        CRASH_DELTA_V_THRESHOLD = BUILDER
                .comment("Minimum sudden speed drop (blocks/sec) to trigger a crash event. Default: 6")
                .defineInRange("crashDeltaVThreshold", 6.0, 1.0, 50.0);

        CART_MAX_HEALTH = BUILDER
                .comment("Maximum health for each minecart (like mob HP). Default: 40")
                .defineInRange("cartMaxHealth", 40.0, 1.0, 1000.0);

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

        // ── Collision ──────────────────────────────────────────────────
        BUILDER.comment("Minecart ramming, rider and entity-collision settings. "
                      + "Ram damage = ramBaseDamage + ramDamagePerBps*(speed - ramSpeedThreshold).")
               .push("collision");

        RAM_SPEED_THRESHOLD_BPS = BUILDER
                .comment("Minimum cart speed (blocks/sec) for a minecart to ram and damage mobs. Default: 4")
                .defineInRange("ramSpeedThreshold", 4.0, 0.5, 64.0);

        RAM_DAMAGES_PLAYERS = BUILDER
                .comment("Whether ramming minecarts can damage players. Default: true")
                .define("ramDamagesPlayers", true);

        LARGE_ENTITY_BREAK_SPEED_BPS = BUILDER
                .comment("At or above this cart speed, hitting a large or boss entity DESTROYS the cart. "
                       + "Between ramSpeedThreshold and this value the cart just stops. "
                       + "Ram checks only start at ramSpeedThreshold, so the effective value is max(this, ramSpeedThreshold). Default: 4")
                .defineInRange("largeEntityBreakSpeed", 4.0, 0.5, 64.0);

        RIDER_DAMAGE_MULTIPLIER = BUILDER
                .comment("Multiplier on crash/fling and ram damage taken by a cart's own riders (0 = immune, 1 = full). Default: 0.6")
                .defineInRange("riderDamageMultiplier", 0.6, 0.0, 1.0);

        RIDER_RESISTANCE_INCLUDES_BOATS = BUILDER
                .comment("Whether riders sitting in a boat on a cart also receive the rider damage multiplier. Default: true")
                .define("riderResistanceIncludesBoats", true);

        PICKAXE_HIT_DAMAGE = BUILDER
                .comment("Damage dealt to a minecart by a pickaxe hit. Default: 20")
                .defineInRange("pickaxeHitDamage", 20.0, 1.0, 1000.0);

        CARTS_TAKE_ENVIRONMENTAL_DAMAGE = BUILDER
                .comment("Whether minecarts take environmental damage (fire, lava, explosions, etc.). Default: false")
                .define("cartsTakeEnvironmentalDamage", false);

        PLAYERS_PUSH_IDLE_TRAINS = BUILDER
                .comment("Whether players can push idle (driverless, engineless) trains by walking into them. Default: false")
                .define("playersPushIdleTrains", false);

        RAM_BASE_DAMAGE = BUILDER
                .comment("Base ram damage dealt at ramSpeedThreshold. Default: 2.0")
                .defineInRange("ramBaseDamage", 2.0, 0.0, 100.0);

        RAM_DAMAGE_PER_BPS = BUILDER
                .comment("Extra ram damage per b/s of speed above ramSpeedThreshold. Default: 0.5")
                .defineInRange("ramDamagePerBps", 0.5, 0.0, 10.0);

        RAM_MAX_DAMAGE = BUILDER
                .comment("Cap on ram damage dealt to any entity. 0 = uncapped (the original behaviour). Default: 0.0")
                .defineInRange("ramMaxDamage", 0.0, 0.0, 1000.0);

        RAM_MAX_PLAYER_DAMAGE = BUILDER
                .comment("Caps ram damage dealt to players before armor so a boosted cart cannot one-shot an unarmored player. "
                       + "0 = uncapped. Default: 16.0")
                .defineInRange("ramMaxPlayerDamage", 16.0, 0.0, 1000.0);

        RAM_KNOCKBACK_SCALE = BUILDER
                .comment("Multiplier on the knockback a ram applies to the target. Default: 1.0")
                .defineInRange("ramKnockbackScale", 1.0, 0.0, 5.0);

        RAM_SPEED_LOSS_PER_HIT = BUILDER
                .comment("Fraction of its speed a cart loses for each entity it rams. Default: 0.05")
                .defineInRange("ramSpeedLossPerHit", 0.05, 0.0, 1.0);

        RAM_MAX_SPEED_LOSS_PER_TICK = BUILDER
                .comment("Total fraction of speed one cart can lose to rams in one tick. Default: 0.25")
                .defineInRange("ramMaxSpeedLossPerTick", 0.25, 0.0, 1.0);

        BUILDER.pop();

        // ── Engine ─────────────────────────────────────────────────────
        BUILDER.comment("Blast Furnace Minecart engine settings")
               .push("engine");

        ENGINE_POWER_SPEED = BUILDER
                .comment("Upper limit on a Blast Furnace engine's own cruise speed (b/s). Actual speed depends on fuel quality "
                       + "(about 4 b/s + burn time/700 at nominal defaults: coal about 6, coal block about 27, lava bucket about 32) "
                       + "and is also limited by speed.maxSpeed. Capped at 64 (older configs allowed 256; a value above 64 is reset to the default). Default: 32")
                .defineInRange("enginePowerSpeed", 32.0, 1.0, 64.0);

        ENGINE_FUEL_BURN_PER_TICK = BUILDER
                .comment("Fuel ticks consumed per game tick while the engine runs. Higher = burns faster. "
                       + "Replaces the old fuelBurnRate key (default 3), which was never read, so engines always burned 1 per tick; "
                       + "a stale fuelBurnRate entry is ignored. Default: 1")
                .defineInRange("fuelBurnPerTick", 1, 1, 20);

        ENGINE_UNDERWATER_SPEED_MULT = BUILDER
                .comment("Speed multiplier for engine cruise when the engine is in water (0.0-1.0). Default: 0.5")
                .defineInRange("underwaterSpeedMult", 0.5, 0.0, 1.0);

        ENGINE_BURN_WHILE_STOPPED = BUILDER
                .comment("When false, a Blast Furnace engine pauses its fuel burn while blocked by a wall, "
                       + "held on an unpowered powered rail, or braked by a rider. Default: false")
                .define("engineBurnWhileStopped", false);

        BUILDER.pop();

        // ── Furnace Minecart (distance-clock smelter) ─────────────────────
        BUILDER.comment("Furnace Minecart (distance-clock smelter; motion is the fuel, no fuel needed)")
               .push("furnaceMinecart");

        FURNACE_BLOCKS_PER_SMELT = BUILDER
                .comment("Blocks of rail travel for one vanilla 200-tick smelt, while the cart is moving at or below its rate-cap speed. "
                       + "The cart needs no fuel: it smelts from motion alone. Default: 20")
                .defineInRange("blocksPerSmelt", 20, 1, 200);

        FURNACE_MAX_SMELT_RATE = BUILDER
                .comment("Fastest the cart may cook, in cook-ticks per server tick (vanilla furnace = 1.0). "
                       + "The cart smelts one item per blocksPerSmelt blocks but never faster than one per 200/maxSmeltRate ticks. "
                       + "The cap is reached at maxSmeltRate*blocksPerSmelt/10 blocks/s; above that smelting is time-based "
                       + "and extra speed adds nothing. Default 2.0 = 5 s per item (Blast Furnace parity), reached at 4 blocks/s with the default 20 blocks.")
                .defineInRange("maxSmeltRate", 2.0, 0.5, 8.0);

        FURNACE_MIN_SMELT_SPEED = BUILDER
                .comment("Slowest horizontal speed (blocks/s) at which the cart smelts. Below it, or stopped, "
                       + "smelting pauses and its progress is kept. 0 = smelts at any movement. Default: 1.0")
                .defineInRange("minSmeltSpeed", 1.0, 0.0, 20.0);

        BUILDER.pop();

        // ── Boost / Powered Rail ───────────────────────────────────────
        BUILDER.comment("Powered-rail boost streak and brake settings")
               .push("boost");

        BOOST_STREAK_THRESHOLD = BUILDER
                .comment("Number of consecutive distinct powered rails a train must cross to enter boosted mode. Default: 12")
                .defineInRange("streakThreshold", 12, 1, 64);

        BOOST_STREAK_GRACE_RAILS = BUILDER
                .comment("Plain rails allowed between powered rails before the boost streak resets. "
                       + "Only powered rails count toward the threshold. Default: 3")
                .defineInRange("boostStreakGraceRails", 3, 0, 16);

        BOOST_LIFTS_DRIVEN_TRAINS = BUILDER
                .comment("When boosted, rider-driven and engine trains may exceed their cruise speed up to boostedMaxSpeedBps. "
                       + "Weight and direction penalties still apply. Default: true")
                .define("boostLiftsDrivenTrains", true);

        UNPOWERED_BRAKE_COEFF = BUILDER
                .comment("Braking deceleration (b/s²) applied when any cart is on an unpowered powered rail. Default: 48")
                .defineInRange("unpoweredBrakeCoeff", 48.0, 1.0, 200.0);

        ENGINE_MIN_SPEED_FOR_BOOST = BUILDER
                .comment("Minimum speed (b/s) a Blast Furnace engine must have before powered rails provide an assist boost. Default: 4")
                .defineInRange("engineMinSpeedForBoost", 4.0, 0.0, 64.0);

        BOOSTED_BRAKE_PENALTY = BUILDER
                .comment("Multiplier on brake effectiveness while in boosted mode (< 1.0 = weaker brakes). "
                       + "Only affects non-exempt deceleration in the motion governor. "
                       + "With motionGovernor.exemptDeliberateBrakes=true (default), rider brakes and station rails are unaffected. Default: 0.6")
                .defineInRange("boostedBrakePenalty", 0.6, 0.1, 2.0);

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
                .comment("Log every coupler/chain break (derail, overtake, stretch, opposing pull) and suppressed-break decisions. Default: false")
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

        // ── Train visuals ──────────────────────────────────────────────
        BUILDER.comment("Train motion stream and client playback")
               .push("trainVisuals");

        TRAIN_MOTION_STREAM = BUILDER
                .comment("Server: send one compact tick-stamped motion packet per moving train to the players tracking it, "
                        + "so every cart of a train is drawn from the same server instant. When false nothing is sent and "
                        + "clients use the vanilla entity packets. Default: true")
                .define("minecartTrainMotionStream", true);

        RENDER_DELAY_TICKS = BUILDER
                .comment("Client: how many server ticks behind the newest stream sample trains are drawn. Higher is smoother "
                        + "under network jitter, lower is more current. Default: 2")
                .defineInRange("minecartRenderDelayTicks", 2, 1, 4);

        BUILDER.pop();

        // ── Cargo hold ─────────────────────────────────────────────────
        BUILDER.comment("Cargo hold: every ordinary minecart is open-topped and can carry raw ores and cauldron fluids")
               .push("cargo");

        CARGO_ENABLED = BUILDER
                .comment("Master switch. When false carts behave as plain minecarts: nothing is taken in, buckets and "
                       + "empty hands do nothing special, nothing is drawn and cargo adds no weight. A cart that "
                       + "already holds cargo keeps it in its save data and behaves as empty. Default: true")
                .define("enabled", true);

        CARGO_INTAKE_INTERVAL = BUILDER
                .comment("Ticks between checks for raw items falling into a cart's open top. 1 = every tick. Default: 1")
                .defineInRange("intakeIntervalTicks", 1, 1, 20);

        CARGO_HOPPER_PULL = BUILDER
                .comment("A hopper cart takes raw items out of a cargo cart coupled directly AHEAD of it (front of the moving train), while the train moves. Cargo carts never move items on their own. Default: true")
                .define("hopperPull", true);

        CARGO_PRECIPITATION = BUILDER
                .comment("Rain and snow fill carts under open sky at the same rate a cauldron is filled. Default: true")
                .define("precipitation", true);

        CARGO_DRIPSTONE = BUILDER
                .comment("Pointed dripstone fills a cart standing under it, like a cauldron. Default: true")
                .define("dripstone", true);

        CARGO_LAVA_DAMAGE = BUILDER
                .comment("Riders of a cart full of lava burn as if standing in a lava cauldron. Default: true")
                .define("lavaDamage", true);

        CARGO_COMPARATOR = BUILDER
                .comment("A detector rail under a cart reads its fill level as its analog output. Default: true")
                .define("comparator", true);

        CARGO_MASS_SOLID_LEVEL = BUILDER
                .comment("Train mass added per render state (8 items) of raw ore. An empty cart weighs exactly 1.0. Default: 0.15")
                .defineInRange("massPerSolidLevel", 0.15, 0.0, 10.0);

        CARGO_MASS_WATER_LEVEL = BUILDER
                .comment("Train mass added per level of water (3 levels when full). Default: 0.30")
                .defineInRange("massWaterPerLevel", 0.30, 0.0, 10.0);

        CARGO_MASS_POWDER_SNOW_LEVEL = BUILDER
                .comment("Train mass added per level of powder snow. Default: 0.10")
                .defineInRange("massPowderSnowPerLevel", 0.10, 0.0, 10.0);

        CARGO_MASS_LAVA_LEVEL = BUILDER
                .comment("Train mass added per level of lava (always 3 levels when carried). Default: 0.45")
                .defineInRange("massLavaPerLevel", 0.45, 0.0, 10.0);

        BUILDER.pop();

        // ── Train tension (power / load / chain model) ──────────────────
        BUILDER.comment("Train power and chain tension model for linked trains. Solo carts always keep the plain path")
               .push("tension");

        TENSION_ENABLED = BUILDER
                .comment("Master switch. When false linked trains behave exactly as before the tension model existed. Default: true")
                .define("enabled", true);

        TENSION_ENGINE_PULL = BUILDER
                .comment("Pull of one fueled Blast Furnace engine at or below its rated speed (mass x b/s^2); constant power above. Default: 13.5")
                .defineInRange("enginePull", 13.5, 1.0, 100.0);

        TENSION_FUEL_POWER_MODE = BUILDER
                .comment("rated: an engine's rated speed comes from its fuel. duration_only: every engine is rated like lava and fuel only sets how long it burns. Default: rated")
                .defineInList("fuelPowerMode", "rated", java.util.List.of("rated", "duration_only"));

        TENSION_RIDER_PULL = BUILDER
                .comment("Pull of a rider-driven train that has no fueled engine. Default: 6.0")
                .defineInRange("riderPull", 6.0, 0.0, 100.0);

        TENSION_RIDER_RATED_SPEED = BUILDER
                .comment("Speed (b/s) up to which the rider-driven pull is full. Default: 10.0")
                .defineInRange("riderRatedSpeed", 10.0, 1.0, 64.0);

        TENSION_ROLLING_RESISTANCE = BUILDER
                .comment("Rolling resistance, b/s^2 per unit of mass. Default: 0.15")
                .defineInRange("rollingResistance", 0.15, 0.0, 5.0);

        TENSION_AIR_DRAG = BUILDER
                .comment("Air drag per cart per (b/s)^2. Default: 0.003")
                .defineInRange("airDrag", 0.003, 0.0, 0.1);

        TENSION_GRADE_ACCEL = BUILDER
                .comment("Grade pull, b/s^2 per unit of mass on a 45 degree rail, up and down. Default: 2.35")
                .defineInRange("gradeAccel", 2.35, 0.0, 20.0);

        TENSION_COUPLER_TEAR_LIMIT = BUILDER
                .comment("Most pull one chain carries before the governor holds the engines back. Default: 11.4")
                .defineInRange("couplerTearLimit", 11.4, 1.0, 1000.0);

        TENSION_BUFFER_LIMIT = BUILDER
                .comment("Most compression one coupling carries. Default: 11.4")
                .defineInRange("bufferLimit", 11.4, 1.0, 1000.0);

        TENSION_POWERED_RAIL_ASSIST = BUILDER
                .comment("b/s^2 per unit of mass given by an active powered rail under a cart. Default: 4.0")
                .defineInRange("poweredRailAssist", 4.0, 0.0, 20.0);

        TENSION_TEAR_OVERLOAD = BUILDER
                .comment("Chain tension above (limit x this) builds fatigue. Default: 2.0")
                .defineInRange("tearOverload", 2.0, 1.0, 5.0);

        TENSION_TEAR_TICKS = BUILDER
                .comment("Fatigue ticks needed to tear a chain (+1 per tick over, -2 per tick under). Default: 40")
                .defineInRange("tearTicks", 40, 1, 200);

        TENSION_TEAR_INSTANT_RATIO = BUILDER
                .comment("0 = off. Otherwise a chain tears at once above (limit x this); allowed range 1.5 to 10. Default: 0")
                .define("tearInstantRatio", 0.0,
                        o -> o instanceof Double d && (d == 0.0 || (d >= 1.5 && d <= 10.0)));

        TENSION_STRAIN_WARN = BUILDER
                .comment("Fraction of the chain limit at which the creak starts. Default: 0.85")
                .defineInRange("strainWarn", 0.85, 0.0, 1.0);

        TENSION_FEEDBACK = BUILDER
                .comment("Sounds, particles, chain shape and the speed-bar notch for strain. Default: true")
                .define("feedback", true);

        TENSION_PUSHING = BUILDER
                .comment("Unchained pushing: carts in contact on one rail form a short-lived push group (engine force, load and slope shared by mass). Only acts when enabled is true. Default: true")
                .define("pushing", true);

        TENSION_PUSH_CAPTURE_SPEED = BUILDER
                .comment("Closing speed (b/s) below which a touch becomes a push contact; faster touches keep the clang and bounce. Default: 6.0")
                .defineInRange("pushCaptureSpeed", 6.0, 1.0, 24.0);

        TENSION_PUSH_CONTACT_GAP = BUILDER
                .comment("Centre-to-centre gap (blocks) that counts as touching. Default: 1.15")
                .defineInRange("pushContactGap", 1.15, 1.0, 1.5);

        TENSION_PUSH_RELEASE_GAP = BUILDER
                .comment("Gap (blocks) at which a push contact always lets go. Default: 1.30")
                .defineInRange("pushReleaseGap", 1.30, 1.1, 2.0);

        TENSION_PUSH_RELEASE_TICKS = BUILDER
                .comment("Ticks a contact must have to pull before it lets go. Default: 2")
                .defineInRange("pushReleaseTicks", 2, 1, 20);

        BUILDER.pop();

        BUILDER.pop(); // minecartOverhaul
    }

    public static final ForgeConfigSpec SPEC = BUILDER.build();
}
