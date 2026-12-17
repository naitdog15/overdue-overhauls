package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;
import com.temog.notminelegacy.overdueoverhauls.minecart.client.CartPoseSmoother;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.MinecartRenderer;
import net.minecraft.world.entity.vehicle.AbstractMinecart;

/**
 * Draws linked OO carts with the eased yaw/pitch of {@link CartPoseSmoother} instead of the per-frame rail-sample value. Only the
 * two rotation angles of the model change (the first two {@code Axis.rotationDegrees} calls of {@code render}: the yaw about Y, the
 * pitch about Z); the position, hurt roll and everything else stay vanilla. Any cart the smoother does not handle (foreign,
 * unlinked, off rail) keeps vanilla's own argument.
 */
@Mixin(MinecartRenderer.class)
public abstract class MinecartRendererPoseMixin {

    private static final String RENDER = "render(Lnet/minecraft/world/entity/vehicle/AbstractMinecart;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V";
    private static final String ROTATION = "Lcom/mojang/math/Axis;rotationDegrees(F)Lorg/joml/Quaternionf;";

    @Inject(method = RENDER, at = @At("HEAD"))
    private void overdueoverhauls$beginPose(AbstractMinecart cart, float yaw, float partialTicks, PoseStack poseStack,
                                            MultiBufferSource buffer, int light, CallbackInfo ci) {
        CartPoseSmoother.beginRender(cart, partialTicks);
    }

    /** Axis.YP.rotationDegrees(180 - yaw). */
    @ModifyArg(method = RENDER, at = @At(value = "INVOKE", target = ROTATION, ordinal = 0), index = 0)
    private float overdueoverhauls$smoothYaw(float vanillaArg) {
        return CartPoseSmoother.renderYawArg(vanillaArg);
    }

    /** Axis.ZP.rotationDegrees(-pitch). */
    @ModifyArg(method = RENDER, at = @At(value = "INVOKE", target = ROTATION, ordinal = 1), index = 0)
    private float overdueoverhauls$smoothPitch(float vanillaArg) {
        return CartPoseSmoother.renderPitchArg(vanillaArg);
    }

    @Inject(method = RENDER, at = @At("RETURN"))
    private void overdueoverhauls$endPose(AbstractMinecart cart, float yaw, float partialTicks, PoseStack poseStack,
                                          MultiBufferSource buffer, int light, CallbackInfo ci) {
        CartPoseSmoother.endRender();
    }
}
