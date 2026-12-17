package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.temog.notminelegacy.overdueoverhauls.client.PotGlowMaterials;
import com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.DecoratedPotRenderer;
import net.minecraft.client.resources.model.Material;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;

// Glowing pots: sherd sides render once at full bright, using the _glowing sprite when present.
@Mixin(DecoratedPotRenderer.class)
public class DecoratedPotGlowMixin {

    @Shadow @Final private ModelPart frontSide;
    @Shadow @Final private ModelPart backSide;
    @Shadow @Final private ModelPart leftSide;
    @Shadow @Final private ModelPart rightSide;

    @Unique
    private boolean temog$isGlowing;

    @Inject(
        method = "render(Lnet/minecraft/world/level/block/entity/DecoratedPotBlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V",
        at = @At("HEAD")
    )
    private void temog$captureGlowState(DecoratedPotBlockEntity blockEntity, float partialTick,
            PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, int packedOverlay, CallbackInfo ci) {
        temog$isGlowing = blockEntity.getPersistentData().getBoolean(GlowInkSacHandler.TAG_GLOWING);
    }

    @WrapOperation(
        method = "render(Lnet/minecraft/world/level/block/entity/DecoratedPotBlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V",
        at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/renderer/blockentity/DecoratedPotRenderer;renderSide(Lnet/minecraft/client/model/geom/ModelPart;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IILnet/minecraft/client/resources/model/Material;)V")
    )
    private void temog$glowSide(DecoratedPotRenderer renderer, ModelPart part, PoseStack pose,
            MultiBufferSource buffers, int light, int overlay, Material material,
            Operation<Void> original, @Local(argsOnly = true) DecoratedPotBlockEntity pot) {
        if (temog$isGlowing && material != null && temog$sideItem(pot, part) != Items.BRICK) {
            original.call(renderer, part, pose, buffers, 0xF000F0, overlay, PotGlowMaterials.get(material));
            return;
        }
        original.call(renderer, part, pose, buffers, light, overlay, material);
    }

    @Unique
    private Item temog$sideItem(DecoratedPotBlockEntity pot, ModelPart part) {
        DecoratedPotBlockEntity.Decorations d = pot.getDecorations();
        if (part == frontSide) return d.front();
        if (part == backSide) return d.back();
        if (part == leftSide) return d.left();
        if (part == rightSide) return d.right();
        return Items.BRICK;
    }
}
