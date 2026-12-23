package com.temog.notminelegacy.overdueoverhauls.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.HangingEntityItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Prevents placement of painting items that have no specific variant selected.
 * <p>
 * In vanilla, right-clicking a wall with a painting item randomly selects a
 * painting variant that fits. This handler blocks that random behaviour —
 * paintings must first be assigned a variant through the Easel (from Easel
 * Does It) before they can be placed.
 * <p>
 * Only active when Easel Does It is installed; otherwise vanilla placement applies.
 * <p>
 * A painting item is considered "assigned" if it has an
 * {@code EntityTag.variant} NBT tag (e.g.
 * {@code {EntityTag:{variant:"minecraft:kebab"}}}).
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class PaintingPlacementHandler {

    private static final ResourceLocation EASEL_BLOCK_ID = new ResourceLocation("easel_does_it", "easel");

    private PaintingPlacementHandler() {}

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        ItemStack stack = event.getItemStack();
        if (!(stack.getItem() instanceof HangingEntityItem)) return;

        // Without Easel Does It there is no way to pick a variant, so keep vanilla's random placement
        if (!ModList.get().isLoaded(EASEL_BLOCK_ID.getNamespace())) return;

        // Only block painting items — item frames are also HangingEntityItem
        if (!stack.is(net.minecraft.world.item.Items.PAINTING)) return;

        // Allow placement if the painting has a variant assigned
        CompoundTag tag = stack.getTag();
        if (tag != null && tag.contains("EntityTag")) {
            CompoundTag entityTag = tag.getCompound("EntityTag");
            if (entityTag.contains("variant")) {
                return; // Has a variant selected — allow placement
            }
        }

        // If this is an unassigned painting used on the Easel, open the Easel GUI
        // instead of letting item-use logic attempt random painting placement.
        BlockState state = event.getLevel().getBlockState(event.getPos());
        ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(state.getBlock());
        if (EASEL_BLOCK_ID.equals(blockId)) {
            if (!event.getLevel().isClientSide && !(event.getEntity() instanceof FakePlayer)) {
                event.getEntity().openMenu(state.getMenuProvider(event.getLevel(), event.getPos()));
            }
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.sidedSuccess(event.getLevel().isClientSide));
            return;
        }

        // No variant tag — block placement (painting must be configured via Easel first)
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.FAIL);
    }
}
