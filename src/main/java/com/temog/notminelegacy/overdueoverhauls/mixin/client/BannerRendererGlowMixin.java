package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.world.level.block.entity.BannerBlockEntity;

/**
 * Makes banner pattern layers (but NOT the base layer) render at fullbright
 * when the banner has been right-clicked with a glow ink sac.
 * <p>
 * Strategy: modify {@code packedLight} at HEAD of {@code renderPatterns} to
 * fullbright (which the lambda-captured pattern renders will use), then
 * restore the original light for the base-layer 4-arg {@code ModelPart.render()}
 * call (which is a direct call, not inside the lambda).
 */
@Mixin(BannerRenderer.class)
public class BannerRendererGlowMixin {

    @Unique
    private static final ThreadLocal<Boolean> temog$glowing = ThreadLocal.withInitial(() -> false);

    /** Stores the original packedLight so we can restore it for the base layer. */
    @Unique
    private static final ThreadLocal<Integer> temog$originalLight = ThreadLocal.withInitial(() -> 0);

    // ── Capture glowing state from the block entity ──

    @Inject(method = "render(Lnet/minecraft/world/level/block/entity/BannerBlockEntity;"
            + "FLcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;II)V",
            at = @At("HEAD"),
            require = 0)
    private void temog$captureGlow(BannerBlockEntity banner, float partialTick,
            PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, int packedOverlay, CallbackInfo ci) {
        temog$glowing.set(banner.getPersistentData().getBoolean("Glowing"));
    }

    @Inject(method = "render(Lnet/minecraft/world/level/block/entity/BannerBlockEntity;"
            + "FLcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lnet/minecraft/client/renderer/MultiBufferSource;II)V",
            at = @At("RETURN"),
            require = 0)
    private void temog$clearGlow(BannerBlockEntity banner, float partialTick,
            PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, int packedOverlay, CallbackInfo ci) {
        temog$glowing.set(false);
    }

    // ── Modify packedLight in renderPatterns ──
    // Step 1: At HEAD, save original light and replace with fullbright.
    //         The lambda (pattern layers) captures this modified value → fullbright.
    // Step 2: @ModifyArg on the direct 4-arg ModelPart.render() call (base layer)
    //         restores the original light so the base layer renders normally.

    @ModifyVariable(
        method = "renderPatterns(Lcom/mojang/blaze3d/vertex/PoseStack;"
                + "Lnet/minecraft/client/renderer/MultiBufferSource;II"
                + "Lnet/minecraft/client/model/geom/ModelPart;"
                + "Lnet/minecraft/client/resources/model/Material;Z"
                + "Ljava/util/List;Z)V",
        at = @At("HEAD"),
        ordinal = 0,
        argsOnly = true,
        require = 0
    )
    private static int temog$setFullbrightForPatterns(int packedLight) {
        if (temog$glowing.get()) {
            temog$originalLight.set(packedLight);
            return 0xF000F0;
        }
        return packedLight;
    }

    /** Restore original light for the base layer (4-arg render, direct call). */
    @ModifyArg(
        method = "renderPatterns(Lcom/mojang/blaze3d/vertex/PoseStack;"
                + "Lnet/minecraft/client/renderer/MultiBufferSource;II"
                + "Lnet/minecraft/client/model/geom/ModelPart;"
                + "Lnet/minecraft/client/resources/model/Material;Z"
                + "Ljava/util/List;Z)V",
        at = @At(value = "INVOKE",
                target = "Lnet/minecraft/client/model/geom/ModelPart;render("
                        + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                        + "Lcom/mojang/blaze3d/vertex/VertexConsumer;II)V"),
        index = 2,
        require = 0
    )
    private static int temog$restoreBaseLightForBaseLayer(int packedLight) {
        if (temog$glowing.get()) {
            return temog$originalLight.get();
        }
        return packedLight;
    }
}
