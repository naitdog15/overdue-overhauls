package com.temog.notminelegacy.overdueoverhauls.events;

import java.util.List;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * "Waxed" item state — applied by {@link com.temog.notminelegacy.overdueoverhauls.recipe.HoneycombWaxRecipe},
 * removed by {@link com.temog.notminelegacy.overdueoverhauls.recipe.SoapWaxRemoveRecipe}. While
 * waxed, an item cannot be enchanted at the enchanting table (see
 * {@link com.temog.notminelegacy.overdueoverhauls.mixin.common.WaxedItemEnchantGateMixin}).
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class WaxedItemHandler {

    /** NBT tag stored on a waxed ItemStack. */
    public static final String TAG_WAXED = "OverdueOverhaulsWaxed";

    private WaxedItemHandler() {}

    public static boolean isWaxed(ItemStack stack) {
        return stack.hasTag() && stack.getTag().getBoolean(TAG_WAXED);
    }

    @SubscribeEvent
    public static void onItemTooltip(ItemTooltipEvent event) {
        ItemStack stack = event.getItemStack();
        if (!isWaxed(stack)) return;

        List<Component> tooltip = event.getToolTip();
        MutableComponent line = Component.translatable("tooltip.overdueoverhauls.waxed")
                .withStyle(ChatFormatting.GRAY);
        tooltip.add(Math.min(1, tooltip.size()), line);
    }
}
