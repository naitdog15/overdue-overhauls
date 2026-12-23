package com.temog.notminelegacy.overdueoverhauls.client;

import java.util.Map;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

/**
 * Wraps the painting item model with {@link VisualPaintingBakedModel} so that
 * each painting variant (e.g. "minecraft:kebab") gets its own unique item
 * texture at render time.
 * <p>
 * Registered under the Overdue Overhauls mod id on the MOD event bus.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID,
        bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class VisualPaintingModelHandler {

    private static final Logger LOGGER = LogUtils.getLogger();

    private VisualPaintingModelHandler() {}

    /** Fires before the first resource load, which is when atlas source types are looked up. */
    @SubscribeEvent
    public static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        PaintingIconSpriteSource.register();
    }

    @SubscribeEvent
    public static void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        Map<ResourceLocation, BakedModel> models = event.getModels();

        ModelResourceLocation paintingLoc = new ModelResourceLocation(
                ForgeRegistries.ITEMS.getKey(Items.PAINTING), "inventory");
        BakedModel paintingModel = models.get(paintingLoc);
        if (paintingModel != null) {
            models.put(paintingLoc, new VisualPaintingBakedModel(paintingModel));
            LOGGER.info("[OverdueOverhauls] Wrapped painting item for per-variant visual textures");
        }
    }
}
