package com.temog.notminelegacy.overdueoverhauls.minecart;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;

import javax.annotation.Nullable;

/** Static rail lookup helpers shared by the minecart systems. */
public final class RailQueries {

    private RailQueries() {}

    /** Powered-rail state; activator rails and non-powered-rails are NONE. */
    public enum Powered { NONE, POWERED, UNPOWERED }

    /**
     * Mirrors vanilla {@code AbstractMinecart.tick}: checks the block below the
     * cart's feet first, then the cart's own block position.
     *
     * @return the rail position, or null if the cart is not on a rail
     */
    @Nullable
    public static BlockPos railPos(AbstractMinecart cart) {
        Level level = cart.level();
        BlockPos below = BlockPos.containing(cart.getX(), Mth.floor(cart.getY()) - 1, cart.getZ());
        if (level.getBlockState(below).is(BlockTags.RAILS)) return below;
        BlockPos at = cart.blockPosition();
        if (level.getBlockState(at).is(BlockTags.RAILS)) return at;
        return null;
    }

    /** Rail block state under the cart, or null if none. */
    @Nullable
    public static BlockState railState(AbstractMinecart cart) {
        BlockPos pos = railPos(cart);
        return pos == null ? null : cart.level().getBlockState(pos);
    }

    /** True only for a {@link BaseRailBlock} whose shape is an ascending slope. */
    public static boolean isAscending(BlockState state) {
        Block b = state.getBlock();
        if (!(b instanceof BaseRailBlock rail)) return false;
        return state.getValue(rail.getShapeProperty()).isAscending();
    }

    /** Forge rail direction for the given rail state (honours custom rails). */
    public static RailShape shape(BlockState state, Level level, BlockPos pos, AbstractMinecart cart) {
        return ((BaseRailBlock) state.getBlock()).getRailDirection(state, level, pos, cart);
    }

    /** Powered state of a powered rail; NONE for anything else, including activator rails. */
    public static Powered poweredRailState(BlockState state) {
        if (!(state.getBlock() instanceof PoweredRailBlock powered) || powered.isActivatorRail()) {
            return Powered.NONE;
        }
        return state.getValue(PoweredRailBlock.POWERED) ? Powered.POWERED : Powered.UNPOWERED;
    }
}
