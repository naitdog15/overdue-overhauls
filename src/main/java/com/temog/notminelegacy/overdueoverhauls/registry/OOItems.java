package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * Standalone item registrations for Overdue Overhauls.
 * Block items are registered in {@link OOBlocks}.
 */
public final class OOItems {

    public static final DeferredRegister<Item> ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, OverdueOverhauls.MODID);

    // Items will go here as needed (e.g., glow-specific crafting results)

    public static void register(IEventBus bus) {
        ITEMS.register(bus);
    }

    private OOItems() {}
}
