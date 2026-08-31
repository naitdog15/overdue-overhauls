package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;

import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockSource;
import net.minecraft.core.Direction;
import net.minecraft.core.dispenser.DefaultDispenseItemBehavior;
import net.minecraft.core.dispenser.DispenseItemBehavior;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.gameevent.GameEvent;

/**
 * Item that places a {@link BlastFurnaceMinecartEntity} on a rail.
 * Behaves like vanilla minecart items (e.g. MinecartItem).
 */
public class BlastFurnaceMinecartItem extends Item {

    public BlastFurnaceMinecartItem(Properties props) {
        super(props);

        // Register dispenser behaviour so dispensers can place this cart
        DispenserBlock.registerBehavior(this, DISPENSE_BEHAVIOUR);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Level level = ctx.getLevel();
        BlockPos pos = ctx.getClickedPos();
        BlockState state = level.getBlockState(pos);

        if (!state.is(BlockTags.RAILS)) {
            return InteractionResult.FAIL;
        }

        ItemStack stack = ctx.getItemInHand();
        if (!level.isClientSide()) {
            RailShape shape = state.getBlock() instanceof BaseRailBlock rail
                    ? rail.getRailDirection(state, level, pos, null)
                    : RailShape.NORTH_SOUTH;

            double yOffset = 0.0;
            if (shape.isAscending()) {
                yOffset = 0.5;
            }

            BlastFurnaceMinecartEntity cart = new BlastFurnaceMinecartEntity(
                    level,
                    (double) pos.getX() + 0.5,
                    (double) pos.getY() + 0.0625 + yOffset,
                    (double) pos.getZ() + 0.5
            );

            if (stack.hasCustomHoverName()) {
                cart.setCustomName(stack.getHoverName());
            }

            level.addFreshEntity(cart);
            level.gameEvent(GameEvent.ENTITY_PLACE, pos, GameEvent.Context.of(ctx.getPlayer(), level.getBlockState(pos.below())));
        }

        stack.shrink(1);
        return InteractionResult.sidedSuccess(level.isClientSide());
    }

    // ─── Dispenser support ─────────────────────────────────────────────

    private static final DispenseItemBehavior DISPENSE_BEHAVIOUR = new DefaultDispenseItemBehavior() {

        @Override
        public ItemStack execute(BlockSource source, ItemStack stack) {
            Direction dir = source.getBlockState().getValue(DispenserBlock.FACING);
            Level level = source.getLevel();
            BlockPos railPos = source.getPos().relative(dir);
            BlockState railState = level.getBlockState(railPos);

            if (railState.is(BlockTags.RAILS)) {
                double yOffset = 0.0;
                if (railState.getBlock() instanceof BaseRailBlock rail) {
                    RailShape shape = rail.getRailDirection(railState, level, railPos, null);
                    if (shape.isAscending()) {
                        yOffset = 0.5;
                    }
                }

                BlastFurnaceMinecartEntity cart = new BlastFurnaceMinecartEntity(
                        level,
                        railPos.getX() + 0.5,
                        railPos.getY() + 0.0625 + yOffset,
                        railPos.getZ() + 0.5
                );

                if (stack.hasCustomHoverName()) {
                    cart.setCustomName(stack.getHoverName());
                }

                level.addFreshEntity(cart);
                stack.shrink(1);
                return stack;
            }

            return super.execute(source, stack);
        }
    };
}
