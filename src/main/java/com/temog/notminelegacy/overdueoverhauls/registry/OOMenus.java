package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMenu;

import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class OOMenus {

    private OOMenus() {}

    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, OverdueOverhauls.MODID);

    /** Fuel-free furnace minecart GUI; the client builds it from the open packet (id + inventory only). */
    public static final RegistryObject<MenuType<OOFurnaceMenu>> FURNACE_MINECART_MENU =
            MENUS.register("furnace_minecart", () ->
                    new MenuType<>(OOFurnaceMenu::new, FeatureFlags.VANILLA_SET));

    public static void register(IEventBus bus) {
        MENUS.register(bus);
    }
}
