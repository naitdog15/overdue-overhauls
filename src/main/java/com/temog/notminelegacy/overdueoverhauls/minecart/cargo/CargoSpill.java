package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

/**
 * A destroyed cart gives its hold back (C5). Raw items become item entities (when {@code doEntityDrops} is on, as
 * for any container cart); a fluid becomes ONE block placed the way a bucket places it: a full hold gives its source
 * block, and a part-full hold of any fluid gives NOTHING (owner ruling 2026-12-08: a partial hold must never become
 * a block, or breaking carts would become a way to generate water and lava). Only a replaceable cell takes the block (air, replaceable plants, fluid): a rail is not one, so a cart on
 * a rail leaves its fluid in the cell above (no waterlogging, so the rail is never touched). Only an actual destruction spills: chunk unload, {@code /kill} and a plain {@code discard()} never reach
 * {@link OORideableMinecart#destroy}, and the creative instant break calls {@link #releaseFrom} itself.
 */
public final class CargoSpill {

    private CargoSpill() {}

    /** The creative instant-break branch discards the cart without calling destroy(); it releases through here. */
    public static void releaseFrom(AbstractMinecart cart) {
        if (cart instanceof OORideableMinecart oo) release(oo);
    }

    /**
     * Gives the hold back once. The guard flag is set first and the hold is cleared in memory before anything is
     * spawned, so a re-entrant or repeated destroy cannot drop it twice. Does nothing when {@code cargo.enabled} is
     * off (a cart then behaves as empty) and never runs on the client.
     */
    public static void release(OORideableMinecart cart) {
        if (!(cart.level() instanceof ServerLevel level) || cart.isCargoReleased()) return;
        cart.markCargoReleased();
        if (!CargoRules.enabled()) return;
        CargoHold hold = cart.getCargo();
        if (hold.isEmpty()) return;
        CargoKind kind = hold.kind();
        Item item = hold.item();
        int amount = hold.amount();
        hold.clear();

        if (kind == CargoKind.SOLID) {
            if (item != null && level.getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)) {
                spawnItems(level, cart, item, amount);
            }
        } else if (kind.isFluid()) {
            placeFluid(level, cart.blockPosition(), kind, amount, level.dimensionType().ultraWarm());
        }
    }

    private static void spawnItems(ServerLevel level, OORideableMinecart cart, Item item, int amount) {
        RandomSource rng = level.getRandom();
        int stackSize = Math.max(1, new ItemStack(item).getMaxStackSize());
        for (int left = amount; left > 0; ) {
            int n = Math.min(left, stackSize);
            left -= n;
            ItemEntity drop = new ItemEntity(level, cart.getX(), cart.getY() + 0.5, cart.getZ(), new ItemStack(item, n));
            drop.setDeltaMovement((rng.nextDouble() - 0.5) * 0.2, 0.1 + rng.nextDouble() * 0.1, (rng.nextDouble() - 0.5) * 0.2);
            drop.setDefaultPickUpDelay();
            level.addFreshEntity(drop);
        }
    }

    /**
     * Places the block for a released fluid at {@code pos}, or in the cell directly above when {@code pos} is not
     * placeable (a cart on a rail sits in a non-replaceable rail block, so the block normally lands above it).
     * Returns whether a block was placed or the water sizzled away; false when nothing was placed (any part-full
     * hold, or both cells blocked: the fluid is lost, no exception).
     */
    public static boolean placeFluid(ServerLevel level, BlockPos pos, CargoKind kind, int levels, boolean ultraWarm) {
        if (!hasBlock(kind, levels)) return false;
        return placeAt(level, pos, kind, ultraWarm) || placeAt(level, pos.above(), kind, ultraWarm);
    }

    /** True only for a FULL hold of a fluid: nothing less than a whole bucket's worth ever leaves a block behind. */
    public static boolean hasBlock(CargoKind kind, int levels) {
        return kind.isFluid() && levels >= CargoHold.MAX_FLUID_LEVELS;
    }

    private static boolean placeAt(ServerLevel level, BlockPos pos, CargoKind kind, boolean ultraWarm) {
        BlockState existing = level.getBlockState(pos);
        if (kind == CargoKind.POWDER_SNOW) {
            if (!existing.isAir() && !existing.canBeReplaced()) return false;
            if (!existing.isAir() && !existing.liquid()) level.destroyBlock(pos, true);
            level.setBlock(pos, Blocks.POWDER_SNOW.defaultBlockState(), 11);
            level.playSound(null, pos, SoundEvents.BUCKET_EMPTY_POWDER_SNOW, SoundSource.BLOCKS, 1.0F, 1.0F);
            level.gameEvent(null, GameEvent.FLUID_PLACE, pos);
            return true;
        }
        Fluid fluid = kind == CargoKind.LAVA ? Fluids.LAVA : Fluids.WATER;
        if (!existing.isAir() && !existing.canBeReplaced()) return false;

        if (ultraWarm && kind == CargoKind.WATER) {
            sizzle(level, pos);
            return true;
        }
        if (!existing.isAir() && !existing.liquid()) level.destroyBlock(pos, true);
        if (!level.setBlock(pos, fluid.defaultFluidState().createLegacyBlock(), 11)) return false;
        level.playSound(null, pos, emptySound(kind), SoundSource.BLOCKS, 1.0F, 1.0F);
        level.gameEvent(null, GameEvent.FLUID_PLACE, pos);
        return true;
    }

    private static SoundEvent emptySound(CargoKind kind) {
        return kind == CargoKind.LAVA ? SoundEvents.BUCKET_EMPTY_LAVA : SoundEvents.BUCKET_EMPTY;
    }

    /** Water in an ultra-warm dimension (the Nether) evaporates the way a poured bucket does: no block. */
    private static void sizzle(ServerLevel level, BlockPos pos) {
        RandomSource rng = level.getRandom();
        level.playSound(null, pos, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.5F,
                2.6F + (rng.nextFloat() - rng.nextFloat()) * 0.8F);
        for (int i = 0; i < 8; i++) {
            level.sendParticles(ParticleTypes.LARGE_SMOKE, pos.getX() + rng.nextDouble(), pos.getY() + rng.nextDouble(),
                    pos.getZ() + rng.nextDouble(), 1, 0.0, 0.0, 0.0, 0.0);
        }
    }
}
