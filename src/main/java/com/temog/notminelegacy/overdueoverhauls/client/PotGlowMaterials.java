package com.temog.notminelegacy.overdueoverhauls.client;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.Material;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID,
        bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class PotGlowMaterials {

    private static final Map<Material, Material> CACHE = new ConcurrentHashMap<>();

    private PotGlowMaterials() {}

    // <sprite>_glowing if the pot atlas has it (NF ships these), else the base material
    public static Material get(Material base) {
        if (!base.atlasLocation().equals(Sheets.DECORATED_POT_SHEET)) return base;
        return CACHE.computeIfAbsent(base, m -> {
            ResourceLocation id = m.texture();
            Material glow = new Material(m.atlasLocation(),
                    new ResourceLocation(id.getNamespace(), id.getPath() + "_glowing"));
            TextureAtlasSprite sprite = glow.sprite();
            return sprite.contents().name().equals(MissingTextureAtlasSprite.getLocation()) ? m : glow;
        });
    }

    @SubscribeEvent
    public static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> CACHE.clear());
    }
}
