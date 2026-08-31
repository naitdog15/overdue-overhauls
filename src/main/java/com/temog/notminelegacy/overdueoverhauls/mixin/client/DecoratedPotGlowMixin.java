package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.temog.notminelegacy.overdueoverhauls.client.TemogRenderTypes;
import com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler;

import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.DecoratedPotRenderer;
import net.minecraft.client.resources.model.Material;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotPatterns;

/**
 * When a decorated pot has been right-clicked with a glow ink sac
 * ({@code ForgeData."Glowing":true}), this mixin renders an additive emissive
 * glow overlay on the four side / sherd faces using an <em>inverted</em>
 * texture shader — dark pattern pixels become bright, bright background pixels
 * become dark. Combined with additive blending, only the design shape glows
 * while the clay background stays subtle.
 * <p>
 * Uses a custom {@code temog_pot_glow_inverted} shader registered in
 * {@link com.temog.notminelegacy.overdueoverhauls.client.TemogShaders}, exposed via
 * {@link TemogRenderTypes#potGlowInverted}.
 */
@Mixin(DecoratedPotRenderer.class)
public class DecoratedPotGlowMixin {

    @Shadow private ModelPart frontSide;
    @Shadow private ModelPart backSide;
    @Shadow private ModelPart leftSide;
    @Shadow private ModelPart rightSide;

    /** Tracks whether the pot currently being rendered is glowing. */
    @Unique
    private boolean temog$isGlowing;

    /**
     * Capture the glowing state at the start of render().
     */
    @Inject(
        method = "render(Lnet/minecraft/world/level/block/entity/DecoratedPotBlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V",
        at = @At("HEAD")
    )
    private void temog$captureGlowState(DecoratedPotBlockEntity blockEntity, float partialTick,
            PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, int packedOverlay, CallbackInfo ci) {
        temog$isGlowing = blockEntity.getPersistentData().getBoolean(GlowInkSacHandler.TAG_GLOWING);
    }

    /**
     * Inject BEFORE {@code poseStack.popPose()} so the pot's world transform
     * is still active. Re-renders each side face with the inverted-texture
     * additive glow shader — the dark pattern design becomes the bright glow
     * source.
     */
    @Inject(
        method = "render(Lnet/minecraft/world/level/block/entity/DecoratedPotBlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;II)V",
        at = @At(value = "INVOKE",
                target = "Lcom/mojang/blaze3d/vertex/PoseStack;popPose()V")
    )
    private void temog$renderGlowOverlay(DecoratedPotBlockEntity pot, float partialTick,
            PoseStack poseStack, MultiBufferSource bufferSource,
            int packedLight, int packedOverlay, CallbackInfo ci) {
        if (!temog$isGlowing) return;

        DecoratedPotBlockEntity.Decorations decos = pot.getDecorations();

        // Render inverted-texture additive glow on each side face
        temog$renderSideGlow(this.frontSide, poseStack, bufferSource, packedOverlay,
                temog$getMaterial(decos.front()));
        temog$renderSideGlow(this.backSide, poseStack, bufferSource, packedOverlay,
                temog$getMaterial(decos.back()));
        temog$renderSideGlow(this.leftSide, poseStack, bufferSource, packedOverlay,
                temog$getMaterial(decos.left()));
        temog$renderSideGlow(this.rightSide, poseStack, bufferSource, packedOverlay,
                temog$getMaterial(decos.right()));
    }

    /**
     * Renders a side face with the darkness-mask glow shader (pattern emphasis)
     * plus a subtle full-face pass for soft border lightening.
     * <p>
     * We bypass {@link Material#buffer} because it caches the render type from
     * the vanilla pass ({@code entitySolid}). Instead we directly construct the
     * {@link VertexConsumer} from the atlas + sprite, using our custom render types.
     */
    @Unique
    private static void temog$renderSideGlow(ModelPart side, PoseStack poseStack,
            MultiBufferSource bufferSource, int packedOverlay,
            @Nullable Material material) {
        if (material == null) return;

        // ── Pattern glow: darkness-mask shader with glow-ink teal tint ──
        RenderType glowType = TemogRenderTypes.potGlowInverted(material.atlasLocation());
        VertexConsumer glowConsumer = material.sprite().wrap(bufferSource.getBuffer(glowType));

        // 3 additive passes at 70% — the shader's ^6 mask does the isolation,
        // the teal tint is baked into the shader so we pass neutral white here
        for (int pass = 0; pass < 3; pass++) {
            side.render(poseStack, glowConsumer, 0xF000F0, packedOverlay,
                    0.7F, 0.7F, 0.7F, 1.0F);
        }

        // ── Subtle face-wide lightening for soft border glow ──
        RenderType subtleType = TemogRenderTypes.trimGlow(material.atlasLocation());
        VertexConsumer subtleConsumer = material.sprite().wrap(bufferSource.getBuffer(subtleType));
        side.render(poseStack, subtleConsumer, 0xF000F0, packedOverlay,
                0.06F, 0.06F, 0.06F, 1.0F);
    }

    /** Resolves the {@link Material} for a decoration item (mirrors vanilla's private getMaterial). */
    @Unique
    @Nullable
    private static Material temog$getMaterial(Item item) {
        Material material = Sheets.getDecoratedPotMaterial(DecoratedPotPatterns.getResourceKey(item));
        if (material == null) {
            material = Sheets.getDecoratedPotMaterial(DecoratedPotPatterns.getResourceKey(Items.BRICK));
        }
        return material;
    }
}
