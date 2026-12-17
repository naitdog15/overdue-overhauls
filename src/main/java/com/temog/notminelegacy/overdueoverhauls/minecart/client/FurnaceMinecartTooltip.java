package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import java.util.List;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.Mod.EventBusSubscriber.Bus;

/**
 * Client-side tooltips for the Furnace Minecart (distance-clock smelter, no fuel needed) and the Hopper Minecart
 * (coupled neighbour logistics).
 *
 * <p>Static text assumes default blocksPerSmelt=20 / maxSmeltRate=2.0 / minSmeltSpeed=1.0 and logistics defaults. The
 * config is COMMON, so a multiplayer client cannot know the server's values; do not format-arg
 * local config.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, value = Dist.CLIENT, bus = Bus.FORGE)
public final class FurnaceMinecartTooltip {

    private static final String[] FURNACE_KEYS = {
            "item.overdueoverhauls.furnace_minecart.tooltip.1",
            "item.overdueoverhauls.furnace_minecart.tooltip.2",
            "item.overdueoverhauls.furnace_minecart.tooltip.3"
    };

    private static final String[] HOPPER_KEYS = {
            "item.overdueoverhauls.hopper_minecart.tooltip.1",
            "item.overdueoverhauls.hopper_minecart.tooltip.2",
            "item.overdueoverhauls.hopper_minecart.tooltip.3"
    };

    private FurnaceMinecartTooltip() {}

    @SubscribeEvent
    public static void onTooltip(ItemTooltipEvent event) {
        Item item = event.getItemStack().getItem();
        String[] keys;
        if (item == Items.FURNACE_MINECART) {
            keys = FURNACE_KEYS;
        } else if (item == Items.HOPPER_MINECART) {
            keys = HOPPER_KEYS;
        } else {
            return;
        }
        List<Component> tooltip = event.getToolTip();
        for (String key : keys) {
            tooltip.add(Component.translatable(key).withStyle(ChatFormatting.GRAY));
        }
    }
}
