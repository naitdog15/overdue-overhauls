package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.FurnaceMinecartMenu;

import net.minecraft.world.inventory.MenuType;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class OOMenus {

    private OOMenus() {}

    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(ForgeRegistries.MENU_TYPES, OverdueOverhauls.MODID);

    public static final RegistryObject<MenuType<FurnaceMinecartMenu>> FURNACE_MINECART_MENU =
            MENUS.register("furnace_minecart", () ->
                    IForgeMenuType.create(FurnaceMinecartMenu::fromNetwork)
            );

    public static void register(IEventBus bus) {
        MENUS.register(bus);
    }
}
