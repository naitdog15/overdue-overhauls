package com.temog.notminelegacy.overdueoverhauls.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.client.layer.ChestedHorseContainerOverlayLayer;
import com.temog.notminelegacy.overdueoverhauls.client.layer.HorseArmorGlintLayer;
import com.temog.notminelegacy.overdueoverhauls.minecart.client.OOFurnaceScreen;
import com.temog.notminelegacy.overdueoverhauls.registry.OOMenus;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.model.HorseModel;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

/**
 * Client-side render layer registration for OverdueOverhauls' own donkey/mule
 * container kinds (ender chest / shulker box) and its horse-armor enchant glint
 * fix. Independent of Building Bridges' own equivalent registration for external
 * variant wooden chests — always added regardless of any other mod being present,
 * since these features need none.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class OverdueOverhaulsClientEvents {

    private OverdueOverhaulsClientEvents() {}

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> MenuScreens.register(OOMenus.FURNACE_MINECART_MENU.get(), OOFurnaceScreen::new));
    }

    @SubscribeEvent
    public static void onAddLayers(EntityRenderersEvent.AddLayers event) {
        addContainerOverlayLayer(event.getEntityRenderer(EntityType.DONKEY));
        addContainerOverlayLayer(event.getEntityRenderer(EntityType.MULE));
        addHorseArmorGlintLayer(event.getEntityRenderer(EntityType.HORSE), event);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void addContainerOverlayLayer(EntityRenderer<?> renderer) {
        if (!(renderer instanceof LivingEntityRenderer living)) return;
        // 'layers' is AT'd public (see accesstransformer.cfg); addLayer() is protected.
        living.layers.add(new ChestedHorseContainerOverlayLayer<>(living));
    }

    // Only EntityType.HORSE actually renders a vanilla HorseArmorLayer (HorseRenderer adds it;
    // donkeys/mules/skeleton/zombie horses have no armor slot or HorseArmorLayer at all), so
    // this glint fix is only ever attached there.
    @SuppressWarnings("unchecked")
    private static void addHorseArmorGlintLayer(EntityRenderer<?> renderer, EntityRenderersEvent.AddLayers event) {
        if (!(renderer instanceof LivingEntityRenderer<?, ?> living)) return;
        LivingEntityRenderer<Horse, HorseModel<Horse>> horseRenderer =
                (LivingEntityRenderer<Horse, HorseModel<Horse>>) living;
        // 'layers' is AT'd public (see accesstransformer.cfg); addLayer() is protected.
        horseRenderer.layers.add(new HorseArmorGlintLayer(horseRenderer, event.getEntityModels()));
    }
}
