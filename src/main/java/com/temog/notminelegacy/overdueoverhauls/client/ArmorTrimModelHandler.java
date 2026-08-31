package com.temog.notminelegacy.overdueoverhauls.client;

import java.util.Map;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

/**
 * Dynamically adds armor trim overlay support to ALL armor items (from any mod)
 * that don't already have trim model overrides.
 * <p>
 * During {@code ModifyBakingResult}, atlas sprites are NOT yet uploaded, so we
 * cannot bake overlay quads here. Instead, we wrap each mod armor model with a
 * {@link TrimmedArmorBakedModel} that generates overlay quads <b>on demand</b>
 * at render time when a trim is detected on the item stack.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public class ArmorTrimModelHandler {

    private static final Logger LOGGER = LogUtils.getLogger();

    @SubscribeEvent
    public static void onModifyBakingResult(ModelEvent.ModifyBakingResult event) {
        Map<ResourceLocation, BakedModel> models = event.getModels();
        int wrapped = 0;

        for (Item item : ForgeRegistries.ITEMS) {
            if (!(item instanceof ArmorItem armorItem)) continue;

            ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(item);
            if (itemId == null) continue;

            // Include ALL armor items — vanilla items are wrapped so we can handle
            // modded trim materials whose item_model_index collides with vanilla indices

            ModelResourceLocation modelLoc = new ModelResourceLocation(itemId, "inventory");
            BakedModel existingModel = models.get(modelLoc);
            if (existingModel == null) continue;

            // Determine the slot name for trim overlay lookup
            String slotName = armorItem.getType().getName(); // "helmet", "chestplate", "leggings", "boots"

            // Wrap the model — overlay quads will be generated on-demand at render time
            // for whatever trim material is actually on the item stack
            models.put(modelLoc, new TrimmedArmorBakedModel(existingModel, slotName));
            wrapped++;
        }

        if (wrapped > 0) {
            LOGGER.info("[NotMineLegacy] Wrapped {} armor items for on-demand trim overlay support", wrapped);
        }
    }
}
