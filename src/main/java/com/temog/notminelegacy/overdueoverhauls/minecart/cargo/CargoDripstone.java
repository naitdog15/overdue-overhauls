package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;

import java.util.List;
import java.util.Optional;

/**
 * Pointed dripstone filling a cart the way it fills a cauldron. {@link #onTransfer} runs at the head of vanilla's
 * {@code PointedDripstoneBlock.maybeTransferFluid} (vanilla then runs unchanged, so cauldrons keep working): it
 * repeats vanilla's gates and thresholds, scans straight down from the stalactite tip for the first cart that would
 * accept the drop, and queues one pending drip on it with vanilla's delay of {@code 50 + distance}. {@link
 * #tickPending} lands it, re-checking that the cart is still under the same tip.
 * <p>
 * Vanilla's private statics are reached through access transformers (see {@code accesstransformer.cfg}).
 */
public final class CargoDripstone {

    /** Vanilla's chance ceilings: water drips when the roll is below this... */
    public static final float WATER_CHANCE = 0.17578125F;
    /** ...and lava when it is below this. */
    public static final float LAVA_CHANCE = 0.05859375F;
    /** Vanilla searches 11 blocks for the root, the tip and (10 steps of) the cauldron below. */
    private static final int SEARCH = 11;
    /** Half-width of the vertical line a drip falls along, at the middle of the tip's block column. */
    private static final double COLUMN = 0.0625;

    private CargoDripstone() {}

    private static boolean configOn() {
        try {
            return MinecartOverhaulConfig.CARGO_DRIPSTONE.get();
        } catch (IllegalStateException notLoaded) {
            return true;
        }
    }

    /**
     * Vanilla's drip roll for the stalactite start at {@code pos}. Returns whether a cart was queued. The fluid is
     * water or lava only (mud above is left to vanilla's clay conversion).
     */
    public static boolean onTransfer(ServerLevel level, BlockPos pos, BlockState state, float randomChance) {
        if (!CargoRules.enabled() || !configOn()) return false;
        if (randomChance > WATER_CHANCE) return false;
        if (!PointedDripstoneBlock.isStalactiteStartPos(state, level, pos)) return false;
        Optional<BlockPos> root = PointedDripstoneBlock.findRootBlock(level, pos, state, SEARCH);
        if (root.isEmpty()) return false;
        BlockPos source = root.get().above();
        if (level.getBlockState(source).is(Blocks.MUD)) return false;
        Fluid fluid = level.getFluidState(source).getType();
        CargoKind kind;
        float threshold;
        if (fluid == Fluids.WATER) {
            kind = CargoKind.WATER;
            threshold = WATER_CHANCE;
        } else if (fluid == Fluids.LAVA) {
            kind = CargoKind.LAVA;
            threshold = LAVA_CHANCE;
        } else {
            return false;
        }
        if (randomChance >= threshold) return false;
        BlockPos tip = PointedDripstoneBlock.findTip(state, level, pos, SEARCH, false);
        if (tip == null) return false;
        OORideableMinecart cart = findCart(level, tip, kind);
        if (cart == null || cart.hasPendingDrip()) return false;
        long applyAt = level.getGameTime() + 50 + (tip.getY() - cart.blockPosition().getY());
        if (!cart.queueDrip(kind, tip, applyAt)) return false;
        // Vanilla plays the drip particle event only when a cauldron is found below the tip; do the same.
        if (PointedDripstoneBlock.findFillableCauldronBelowStalactiteTip(level, tip, fluid) == null) {
            level.levelEvent(1504, tip, 0);
        }
        return true;
    }

    private static int levelsFor(CargoKind kind) {
        return kind == CargoKind.LAVA ? CargoHold.MAX_FLUID_LEVELS : 1;
    }

    /**
     * The first cart straight below the tip (up to 10 blocks, stopping where vanilla's cauldron search stops) when
     * its hold takes the drop: one level of water (empty or water hold with room), or a full lava hold (empty only).
     * Like a full cauldron, a cart that cannot take the drop stops it: the search never reaches a cart below it.
     */
    public static OORideableMinecart findCart(ServerLevel level, BlockPos tip, CargoKind kind) {
        BlockPos.MutableBlockPos cell = tip.mutable();
        for (int i = 1; i < SEARCH; i++) {
            cell.move(Direction.DOWN);
            OORideableMinecart cart = cartIn(level, cell);
            if (cart != null) return cart.getCargo().canAddFluid(kind, levelsFor(kind)) ? cart : null;
            if (level.isOutsideBuildHeight(cell.getY())) return null;
            if (!PointedDripstoneBlock.canDripThrough(level, cell, level.getBlockState(cell))) return null;
        }
        return null;
    }

    private static OORideableMinecart cartIn(ServerLevel level, BlockPos cell) {
        double cx = cell.getX() + 0.5;
        double cz = cell.getZ() + 0.5;
        AABB line = new AABB(cx - COLUMN, cell.getY(), cz - COLUMN, cx + COLUMN, cell.getY() + 1.0, cz + COLUMN);
        List<OORideableMinecart> carts = level.getEntitiesOfClass(OORideableMinecart.class, line,
                OORideableMinecart::isAlive);
        return carts.isEmpty() ? null : carts.get(0);
    }

    /** Server tick: lands a queued drip once its delay is up, if the cart is still under the same tip. */
    public static void tickPending(OORideableMinecart cart) {
        if (!cart.hasPendingDrip()) return;
        Level world = cart.level();
        if (!(world instanceof ServerLevel level) || level.getGameTime() < cart.pendingDripAt()) return;
        CargoKind kind = cart.pendingDripKind();
        BlockPos tip = cart.pendingDripTip();
        cart.clearPendingDrip();
        if (!CargoRules.enabled() || !configOn()) return;
        if (!level.getBlockState(tip).is(Blocks.POINTED_DRIPSTONE)) return;
        if (findCart(level, tip, kind) != cart) return;
        if (!cart.getCargo().addFluid(kind, levelsFor(kind))) return;
        cart.cargoChanged();
        level.levelEvent(kind == CargoKind.LAVA ? 1046 : 1047, cart.blockPosition(), 0);
        level.gameEvent(null, GameEvent.FLUID_PLACE, cart.blockPosition());
    }
}
