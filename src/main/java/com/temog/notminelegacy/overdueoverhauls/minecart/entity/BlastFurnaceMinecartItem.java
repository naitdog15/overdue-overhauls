package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockSource;
import net.minecraft.core.Direction;
import net.minecraft.core.dispenser.DefaultDispenseItemBehavior;
import net.minecraft.core.dispenser.DispenseItemBehavior;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.gameevent.GameEvent;

import javax.annotation.Nullable;
import java.util.List;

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
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        tooltip.add(Component.translatable("item.overdueoverhauls.blast_furnace_minecart.tooltip")
                .withStyle(ChatFormatting.GRAY));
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
            spawnOnRail(level, pos, state, stack, ctx.getPlayer());
        }

        stack.shrink(1);
        return InteractionResult.sidedSuccess(level.isClientSide());
    }

    /**
     * Spawns a blast furnace cart on the rail at {@code pos} (server side only),
     * applying the ascending-rail y offset and the stack's custom name. Does not
     * shrink the stack.
     */
    public static BlastFurnaceMinecartEntity spawnOnRail(Level level, BlockPos pos, BlockState state,
                                                         ItemStack stack, @Nullable Player player) {
        RailShape shape = state.getBlock() instanceof BaseRailBlock rail
                ? rail.getRailDirection(state, level, pos, null)
                : RailShape.NORTH_SOUTH;

        double yOffset = shape.isAscending() ? 0.5 : 0.0;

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
        level.gameEvent(GameEvent.ENTITY_PLACE, pos, GameEvent.Context.of(player, level.getBlockState(pos.below())));
        return cart;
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
                spawnOnRail(level, railPos, railState, stack, null);
                stack.shrink(1);
                return stack;
            }

            // Vanilla parity: an air gap in front with a rail right below it also takes the cart
            if (railState.isAir()) {
                BlockPos lowerPos = railPos.below();
                BlockState lowerState = level.getBlockState(lowerPos);
                if (lowerState.is(BlockTags.RAILS)) {
                    spawnOnRail(level, lowerPos, lowerState, stack, null);
                    stack.shrink(1);
                    return stack;
                }
            }

            return super.execute(source, stack);
        }
    };
}
