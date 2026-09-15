package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.armortrim.ArmorTrim;

/**
 * Diagnostic mixin that logs missing trim sprites in the armor_trims atlas.
 * When {@code HumanoidArmorLayer.renderTrim()} tries to render a trim and the
 * required sprite is missing (resulting in magenta/black), this logs exactly
 * which texture was expected. Only logs each missing texture once.
 */
@Mixin(HumanoidArmorLayer.class)
public abstract class HumanoidArmorLayerTrimMixin {

    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();

    /** Track which missing textures we already logged so we don't spam. */
    private static final Set<ResourceLocation> LOGGED_MISSING = ConcurrentHashMap.newKeySet();

    @Shadow
    @Final
    private TextureAtlas armorTrimAtlas;

        @Inject(
        method = "renderTrim(Lnet/minecraft/world/item/ArmorMaterial;"
            + "Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;I"
            + "Lnet/minecraft/world/item/armortrim/ArmorTrim;"
            + "Lnet/minecraft/client/model/HumanoidModel;Z)V",
        at = @At("HEAD"))
    private void notMineLegacy$logMissingTrimSprite(
            ArmorMaterial armorMaterial,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int light,
            ArmorTrim trim,
            HumanoidModel model,
            boolean isInner,
            CallbackInfo ci) {

        ResourceLocation textureLoc = isInner
                ? trim.innerTexture(armorMaterial)
                : trim.outerTexture(armorMaterial);

        if (!LOGGED_MISSING.contains(textureLoc)) {
            TextureAtlasSprite sprite = armorTrimAtlas.getSprite(textureLoc);
            if (sprite.contents().name().equals(MissingTextureAtlasSprite.getLocation())) {
                LOGGED_MISSING.add(textureLoc);
                LOGGER.warn("[NotMineLegacy] MISSING trim sprite in armor_trims atlas: '{}' " +
                        "(armor_material={}, trim_material={}, pattern={}, inner={})",
                        textureLoc,
                        armorMaterial,
                        trim.material().value().assetName(),
                        trim.pattern().value().assetId(),
                        isInner);
            }
        }
    }
}
