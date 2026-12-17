package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoRules;
import com.temog.notminelegacy.overdueoverhauls.minecart.client.CargoRenderer;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.MinecartRenderer;
import net.minecraft.world.entity.vehicle.AbstractMinecart;

/**
 * Draws the cargo of an OO rideable cart INSIDE {@code MinecartRenderer.render}, right AFTER the body has been drawn, so the pile
 * follows exactly the pose the cart is drawn with (position, yaw, pitch smoothed by {@link MinecartRendererPoseMixin}, hurt shake).
 * <p>
 * The order matters for water: it is a translucent quad and {@code entityTranslucent} writes depth. A {@code BufferSource} flushes a
 * render type when a different one is requested, so cargo requested BEFORE the body is drawn BEFORE the body: the water surface
 * then wrote depth over the cart's floor, the floor failed the depth test and the rails behind the cart showed through the water.
 * After the body, the floor and walls are already in the frame and the water blends over them, like a cauldron.
 * <p>
 * At this point the pose still carries the body's {@code scale(-1,-1,1)} (it flips the model into place); the cargo is laid out in
 * the unflipped model frame, so it is undone around the call.
 */
@Mixin(MinecartRenderer.class)
public abstract class MinecartRendererCargoMixin {

    private static final String RENDER = "render(Lnet/minecraft/world/entity/vehicle/AbstractMinecart;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V";
    private static final String BODY = "Lnet/minecraft/client/model/EntityModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;IIFFFF)V";

    @Inject(method = RENDER, at = @At(value = "INVOKE", target = BODY, shift = At.Shift.AFTER))
    private void overdueoverhauls$renderCargo(AbstractMinecart cart, float yaw, float partialTicks, PoseStack poseStack,
                                              MultiBufferSource buffer, int light, CallbackInfo ci) {
        if (cart instanceof OORideableMinecart rc && CargoRules.shouldRender(rc)) {
            poseStack.pushPose();
            poseStack.scale(-1.0F, -1.0F, 1.0F);
            CargoRenderer.render(rc, poseStack, buffer, light);
            poseStack.popPose();
        }
    }
}
