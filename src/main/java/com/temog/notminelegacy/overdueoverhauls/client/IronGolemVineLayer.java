package com.temog.notminelegacy.overdueoverhauls.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.temog.notminelegacy.overdueoverhauls.iron.IronGolemDecayAccess;

import net.minecraft.client.model.IronGolemModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.animal.IronGolem;

public class IronGolemVineLayer extends RenderLayer<IronGolem, IronGolemModel<IronGolem>> {
    public IronGolemVineLayer(RenderLayerParent<IronGolem, IronGolemModel<IronGolem>> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int packedLight, IronGolem golem,
            float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks,
            float netHeadYaw, float headPitch) {
        if (golem.isInvisible() || !(golem instanceof IronGolemDecayAccess decay)) {
            return;
        }

        ResourceLocation vines = OOIronGolemTextures.vineOverlay(decay.overdueoverhauls$getVineLevel());
        if (vines == null) {
            return;
        }

        renderColoredCutoutModel(this.getParentModel(), vines, poseStack, bufferSource,
                packedLight, golem, 1.0F, 1.0F, 1.0F);
    }
}
