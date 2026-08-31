package com.temog.notminelegacy.overdueoverhauls.mixin.client;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.temog.notminelegacy.overdueoverhauls.EchoTrimData;
import com.temog.notminelegacy.overdueoverhauls.client.EchoPulse;
import com.temog.notminelegacy.overdueoverhauls.client.TemogRenderTypes;
import com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler;

import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;

/**
 * When armor has the "GlowingTrim" NBT tag (applied via smithing table with
 * a glow ink sac), this mixin:
 * <ol>
 *   <li>Overrides packedLight to fullbright in {@code renderTrim()}</li>
 *   <li>Renders an additional additive glow pass using a custom render type
 *       ({@link TemogRenderTypes#trimGlow}) that combines the additive blend
 *       of {@link RenderType#eyes} with {@code VIEW_OFFSET_Z_LAYERING} to
 *       prevent z-fighting against the base armor geometry</li>
 * </ol>
 */
@Mixin(HumanoidArmorLayer.class)
public class ArmorTrimGlowMixin {

    @Shadow @Final
    private TextureAtlas armorTrimAtlas;

    @Unique
    private static final ThreadLocal<Boolean> temog$trimGlowing = ThreadLocal.withInitial(() -> false);
    @Unique
    private static final ThreadLocal<Boolean> temog$trimEchoing = ThreadLocal.withInitial(() -> false);
    @Unique
    private static final ThreadLocal<LivingEntity> temog$currentEntity = new ThreadLocal<>();

    // ── Capture glowing state from the armor ItemStack ──────────────────

    @Inject(method = "renderArmorPiece", at = @At("HEAD"), require = 0)
    private void temog$captureGlowingTrim(
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            LivingEntity entity,
            EquipmentSlot slot,
            int packedLight,
            HumanoidModel<?> model,
            CallbackInfo ci) {
        ItemStack stack = entity.getItemBySlot(slot);
        boolean glowing = stack.hasTag()
                && stack.getTag().getBoolean(GlowInkSacHandler.TAG_GLOWING_TRIM);
        temog$trimGlowing.set(glowing);
        temog$trimEchoing.set(EchoTrimData.isEchoing(stack));
        temog$currentEntity.set(entity);
    }

    @Inject(method = "renderArmorPiece", at = @At("RETURN"), require = 0)
    private void temog$clearGlowingTrim(
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            LivingEntity entity,
            EquipmentSlot slot,
            int packedLight,
            HumanoidModel<?> model,
            CallbackInfo ci) {
        temog$trimGlowing.set(false);
        temog$trimEchoing.set(false);
        temog$currentEntity.remove();
    }

    // ── Fullbright lighting for trim ────────────────────────────────────

    @ModifyVariable(method = "renderTrim", at = @At("HEAD"), ordinal = 0, argsOnly = true, require = 0)
    private int temog$fullbrightTrimLight(int packedLight) {
        return temog$trimGlowing.get() ? 0xF000F0 : packedLight;
    }

    // ── Echo pulse modulation on the standard trim render ────────────

    /**
     * Intercepts the {@code model.renderToBuffer()} call inside
     * {@code renderTrim()} to modulate the trim colour intensity with the
     * echo heartbeat pulse when the armor piece has the Echoing tag.
     * <p>
     * At pulse-trough the trim fades to ~50% brightness; at peak it is full.
     * Non-echoing trims pass through unmodified.
     */
    @Redirect(
        method = "renderTrim(Lnet/minecraft/world/item/ArmorMaterial;"
                + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                + "Lnet/minecraft/client/renderer/MultiBufferSource;I"
                + "Lnet/minecraft/world/item/armortrim/ArmorTrim;"
                + "Lnet/minecraft/client/model/Model;Z)V",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/client/model/Model;renderToBuffer("
                        + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                + "Lcom/mojang/blaze3d/vertex/VertexConsumer;IIFFFF)V"),
        require = 0)
    private void temog$modulateEchoPulse(
            Model model, PoseStack poseStack, VertexConsumer consumer,
            int light, int overlay, float r, float g, float b, float a) {

        if (temog$trimEchoing.get()) {
            LivingEntity entity = temog$currentEntity.get();
            if (entity != null) {
                float partial = Minecraft.getInstance().getFrameTime();
                float pulse = EchoPulse.echoPulse(entity, partial);
                float mod = Mth.lerp(pulse, 0.5f, 1.0f);
                r *= mod;
                g *= mod;
                b *= mod;
            }
        }
        model.renderToBuffer(poseStack, consumer, light, overlay, r, g, b, a);
    }

    // ── Additive glow overlay pass ───────────────────────────────────

    /**
     * After the normal trim render, re-render the trim with an additive blend
     * (like enderman/spider eyes) to create a visible emissive glow that
     * stands out clearly in darkness.
     * <p>
     * Uses {@link TemogRenderTypes#trimGlow} instead of vanilla
     * {@link RenderType#eyes} — the custom type adds
     * {@code VIEW_OFFSET_Z_LAYERING}, which applies a polygon offset so the
     * glow geometry renders slightly in front of the base armor. Without this,
     * the glow sits at the exact same depth as the armor and gets occluded by
     * the depth test.
     * <p>
     * Targets only the {@code Model} overload (the one that actually renders),
     * not the generic {@code A} overload that just delegates.
     */
    @Inject(
        method = "renderTrim(Lnet/minecraft/world/item/ArmorMaterial;"
                + "Lcom/mojang/blaze3d/vertex/PoseStack;"
                + "Lnet/minecraft/client/renderer/MultiBufferSource;I"
                + "Lnet/minecraft/world/item/armortrim/ArmorTrim;"
                + "Lnet/minecraft/client/model/Model;Z)V",
        at = @At("TAIL"),
        require = 0)
    private void temog$renderGlowOverlay(
            ArmorMaterial material,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            int packedLight,
            ArmorTrim trim,
            Model model,
            boolean innerModel,
            CallbackInfo ci) {
        if (!temog$trimGlowing.get()) return;

        TextureAtlasSprite sprite = armorTrimAtlas.getSprite(
                innerModel ? trim.innerTexture(material) : trim.outerTexture(material));

        // Compute glow intensity — pulse-modulated when echoing
        float glowIntensity = 0.25F;
        if (temog$trimEchoing.get()) {
            LivingEntity entity = temog$currentEntity.get();
            if (entity != null) {
                float partial = Minecraft.getInstance().getFrameTime();
                float pulse = EchoPulse.echoPulse(entity, partial);
                // Reduced range to preserve trim colour hue
                glowIntensity = Mth.lerp(pulse, 0.08F, 0.30F);
            }
        }

        // Custom RenderType: additive blend + z-layer offset (prevents z-fighting)
        // Single pass at lower intensity to avoid washing trim colours to white.
        RenderType glowType = TemogRenderTypes.trimGlow(armorTrimAtlas.location());
        VertexConsumer glowConsumer = sprite.wrap(
                bufferSource.getBuffer(glowType));
        model.renderToBuffer(poseStack, glowConsumer, 0xF000F0,
                OverlayTexture.NO_OVERLAY, glowIntensity, glowIntensity,
                glowIntensity, 1.0F);
    }
}
