package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.mojang.blaze3d.vertex.PoseStack;
import com.temog.notminelegacy.overdueoverhauls.SheepGlowData;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.SheepFurLayer;
import net.minecraft.world.entity.animal.Sheep;

// Glowing sheep: the fur layer (whatever texture it uses) renders at full bright in a single pass.
@Mixin(SheepFurLayer.class)
public abstract class SheepFurGlowMixin {

    @ModifyVariable(
        method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/animal/Sheep;FFFFFF)V",
        at = @At("HEAD"),
        ordinal = 0,
        argsOnly = true
    )
    private int temog$fullbrightWoolLight(int packedLight,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int light, Sheep sheep) {
        if (sheep.getEntityData().get(SheepGlowData.GLOWING)) {
            return 0xF000F0;
        }
        return packedLight;
    }
}
