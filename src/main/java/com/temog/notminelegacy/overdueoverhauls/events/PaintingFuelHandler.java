package com.temog.notminelegacy.overdueoverhauls.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.event.furnace.FurnaceFuelBurnTimeEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Makes paintings a fuel source for furnaces and other fuel-consuming devices.
 * <p>
 * Each painting burns for 8000 ticks (40 seconds), equivalent to 8 sticks.
 * This is an easter egg reference to "A Ritual Of Transformation" and provides
 * a use for paintings the player has made but doesn't want.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class PaintingFuelHandler {

    /** Burn time in ticks: 8000 ticks = 40 seconds (8 sticks worth). */
    private static final int BURN_TIME = 8000;

    private PaintingFuelHandler() {}

    @SubscribeEvent
    public static void onFurnaceFuelBurnTime(FurnaceFuelBurnTimeEvent event) {
        ItemStack stack = event.getItemStack();
        if (stack.is(Items.PAINTING)) {
            event.setBurnTime(BURN_TIME);
        }
    }
}
