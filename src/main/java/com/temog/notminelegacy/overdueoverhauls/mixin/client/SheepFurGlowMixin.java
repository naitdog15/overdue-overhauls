package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.temog.notminelegacy.overdueoverhauls.client.TemogRenderTypes;
import com.temog.notminelegacy.overdueoverhauls.SheepGlowData;
import com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler;

import net.minecraft.client.model.SheepFurModel;
import net.minecraft.client.model.SheepModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.entity.layers.SheepFurLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.item.DyeColor;

/**
 * When a sheep has been right-clicked with a glow ink sac
 * ({@code ForgeData."Glowing":true}), this mixin:
 * <ol>
 *   <li>Overrides packedLight to fullbright in {@code render()}</li>
 *   <li>Renders an additional additive glow pass using a custom render type
 *       ({@link TemogRenderTypes#trimGlow}) that combines the additive blend
 *       of {@link RenderType#eyes} with {@code VIEW_OFFSET_Z_LAYERING} to
 *       produce a visible emissive glow effect on the sheep's wool</li>
 * </ol>
 * <p>
 * This mirrors the approach used for glowing armor trims in
 * {@link ArmorTrimGlowMixin}.
 */
@Mixin(SheepFurLayer.class)
public abstract class SheepFurGlowMixin extends RenderLayer<Sheep, SheepModel<Sheep>> {

    private static final ResourceLocation SHEEP_FUR_LOCATION =
            new ResourceLocation("textures/entity/sheep/sheep_fur.png");

    @Shadow @Final
    private SheepFurModel<Sheep> model;

    /** Required by mixin — never called. */
    private SheepFurGlowMixin() {
        super(null);
    }

    // ── Fullbright lighting for wool ────────────────────────────────────

    /**
     * Replace the packedLight parameter with fullbright if the sheep is glowing.
     */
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

    // ── Additive glow overlay pass ───────────────────────────────────

    /**
     * After the normal fur render, re-render the fur model with an additive
     * glow blend to create a visible emissive effect that stands out in
     * darkness — same technique as the armor trim glow.
     * <p>
     * We use the wool's dye color (including jeb_ rainbow) as the glow
     * tint so the glow matches the sheep's current color.
     */
    @Inject(
        method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/animal/Sheep;FFFFFF)V",
        at = @At("TAIL")
    )
    private void temog$renderGlowOverlay(
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            Sheep sheep,
            float limbSwing,
            float limbSwingAmount,
            float partialTick,
            float ageInTicks,
            float netHeadYaw,
            float headPitch,
            CallbackInfo ci) {
        if (sheep.isSheared() || sheep.isInvisible()) return;
        if (!sheep.getEntityData().get(SheepGlowData.GLOWING)) return;

        // Resolve the wool color (including jeb_ rainbow interpolation)
        float r, g, b;
        if (sheep.hasCustomName() && "jeb_".equals(sheep.getName().getString())) {
            int i = sheep.tickCount / 25 + sheep.getId();
            int j = DyeColor.values().length;
            int k = i % j;
            int l = (i + 1) % j;
            float f3 = ((float)(sheep.tickCount % 25) + partialTick) / 25.0F;
            float[] c1 = Sheep.getColorArray(DyeColor.byId(k));
            float[] c2 = Sheep.getColorArray(DyeColor.byId(l));
            r = c1[0] * (1.0F - f3) + c2[0] * f3;
            g = c1[1] * (1.0F - f3) + c2[1] * f3;
            b = c1[2] * (1.0F - f3) + c2[2] * f3;
        } else {
            float[] color = Sheep.getColorArray(sheep.getColor());
            r = color[0];
            g = color[1];
            b = color[2];
        }

        // Prepare the fur model (copy parent pose + animate)
        this.getParentModel().copyPropertiesTo(this.model);
        this.model.prepareMobModel(sheep, limbSwing, limbSwingAmount, partialTick);
        this.model.setupAnim(sheep, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);

        // Additive glow overlay.
        // Bright colours benefit from extra additive bloom on top of the
        // fullbright pass. Dark colours (brown, black, grey) already look
        // correct from the fullbright pass alone — adding light on top just
        // washes them out. So we scale the overlay intensity down to near-zero
        // for dark wools and only apply it meaningfully for bright ones.
        float luminance = r * 0.299F + g * 0.587F + b * 0.114F;
        // Smoothly ramp from 0 (black) to full (bright colours).
        // Below luminance 0.25 → essentially no overlay.
        // Above luminance 0.5 → full 0.3 intensity (same as before).
        float intensity = 0.3F * Math.min(1.0F, Math.max(0.0F, (luminance - 0.15F) / 0.35F));

        if (intensity > 0.01F) {
            RenderType glowType = TemogRenderTypes.trimGlow(SHEEP_FUR_LOCATION);
            for (int pass = 0; pass < 2; pass++) {
                VertexConsumer glowConsumer = bufferSource.getBuffer(glowType);
                this.model.renderToBuffer(poseStack, glowConsumer, 0xF000F0,
                        OverlayTexture.NO_OVERLAY, r * intensity, g * intensity, b * intensity, 1.0F);
            }
        }
    }
}
