package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Rain and snow filling a cart under open sky, at the rate a cauldron receives it. A cauldron is picked by the
 * random column pick of the weather tick (1 in 16 chunk ticks, then 1 in 256 columns) and then rolls 5% for rain or
 * 10% for snow; a cart rolls that product itself every tick. Rain adds a water level, snow a powder snow level;
 * rain never touches snow, lava or solids and snow never touches water, lava or solids.
 */
public final class CargoPrecipitation {

    /** Per-tick chance a cart under rain gains a level: {@code (1/16)(1/256) * 0.05}, what a cauldron receives. */
    public static final double RAIN_PER_TICK = 0.05 / (16.0 * 256.0);
    /** Per-tick chance a cart under snow gains a level: {@code (1/16)(1/256) * 0.10}. */
    public static final double SNOW_PER_TICK = 0.10 / (16.0 * 256.0);

    private CargoPrecipitation() {}

    private static boolean configOn() {
        try {
            return MinecartOverhaulConfig.CARGO_PRECIPITATION.get();
        } catch (IllegalStateException notLoaded) {
            return true;
        }
    }

    public static double chanceFor(Biome.Precipitation precipitation) {
        return precipitation == Biome.Precipitation.SNOW ? SNOW_PER_TICK : precipitation == Biome.Precipitation.RAIN ? RAIN_PER_TICK : 0.0;
    }

    /** Server tick: while it rains or snows over this cart's biome, roll the per-tick chance. */
    public static void tick(OORideableMinecart cart) {
        Level level = cart.level();
        if (level.isClientSide || !CargoRules.enabled() || !configOn() || !level.isRaining()) return;
        // Roll first: the biome and sky lookups are only worth doing for the rare roll that can succeed (snow is the larger chance).
        double roll = level.getRandom().nextDouble();
        if (roll >= SNOW_PER_TICK) return;
        Biome.Precipitation precipitation = level.getBiome(cart.blockPosition()).value().getPrecipitationAt(cart.blockPosition());
        if (precipitation == Biome.Precipitation.NONE || roll >= chanceFor(precipitation)) return;
        if (!openSky(cart)) return;
        apply(cart, precipitation);
    }

    /** True when nothing blocks the sky above the cart (the weather's own test for a column). */
    public static boolean openSky(OORideableMinecart cart) {
        BlockPos pos = cart.blockPosition();
        return cart.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos).getY() <= pos.getY();
    }

    /**
     * The gated roll: config on, {@code rng.nextDouble() < chance}, then open sky above the cart fills one level.
     * The rain/snow and biome gates belong to {@link #tick}; the random source is injectable so a test can force it.
     */
    public static boolean tryFill(OORideableMinecart cart, Biome.Precipitation precipitation, RandomSource rng, double chance) {
        if (!CargoRules.enabled() || !configOn() || precipitation == Biome.Precipitation.NONE) return false;
        if (rng.nextDouble() >= chance) return false;
        if (!openSky(cart)) return false;
        return apply(cart, precipitation);
    }

    /** One level of rain or snow with no roll and no gates (tests, and the tail of a successful roll). */
    public static boolean apply(OORideableMinecart cart, Biome.Precipitation precipitation) {
        CargoKind fluid = precipitation == Biome.Precipitation.RAIN ? CargoKind.WATER
                : precipitation == Biome.Precipitation.SNOW ? CargoKind.POWDER_SNOW : CargoKind.NONE;
        if (fluid == CargoKind.NONE) return false;
        CargoHold hold = cart.getCargo();
        if (!hold.canAddFluid(fluid, 1)) return false;
        hold.addFluid(fluid, 1);
        cart.cargoChanged();
        return true;
    }
}
