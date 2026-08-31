package com.temog.notminelegacy.overdueoverhauls.client.layer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.model.HorseModel;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.item.HorseArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * Draws the enchantment glint pass for enchanted horse armor rendered ON the horse.
 *
 * <p><b>Why this is a separate additive layer and not a mixin:</b> vanilla
 * {@code net.minecraft.client.renderer.entity.layers.HorseArmorLayer#render} builds its vertex
 * consumer as a plain {@code bufferSource.getBuffer(RenderType.entityCutoutNoCull(texture))} —
 * no foil/glint pass at all, so enchanted horse armor never glints on the entity even though the
 * same stack glints correctly in an inventory slot. Fixing that inside vanilla's own method would
 * mean a mixin whose target selector is a vanilla-owned, overridden method name
 * ({@code RenderLayer#render}). This project generates <b>no refmap</b> (see the "Mixin pitfalls"
 * section of CLAUDE.md): a {@code remap = true} selector on a vanilla-owned method resolves fine
 * in dev under official mappings but is exactly the class of thing that can silently fail to
 * match in a reobfuscated production jar. So instead of touching vanilla's layer at all, this
 * class is a second, independent {@link RenderLayer} added right after it that re-poses the same
 * {@code horse_armor} model geometry and draws ONLY the glint pass over it. Vanilla's own
 * {@code ItemRenderer.getArmorFoilBuffer} does exactly this in a single call — base buffer plus
 * {@code armorEntityGlint()} combined via {@code VertexMultiConsumer} — but that helper can't be
 * retrofitted into vanilla's existing base pass without mixining it; drawing the glint as a
 * second full pass over identically-posed geometry is the visual equivalent. This is the same
 * additive-decal technique {@link ChestedHorseContainerOverlayLayer} already uses in this module
 * (re-render the posed parent model with a second buffer) — here the "decal" is the vanilla
 * enchant-glint {@link RenderType} instead of an overlay texture.
 *
 * <p>Posing sequence below is copied verbatim from vanilla {@code HorseArmorLayer#render} —
 * {@code copyPropertiesTo} + {@code prepareMobModel} + {@code setupAnim} on this layer's own
 * {@code horse_armor}-layer model instance — so the glint geometry lands bit-identically on top
 * of vanilla's own armor geometry with no z-fighting and no drift.
 *
 * <p><b>Deliberately no {@code isInvisible()} guard,</b> unlike this module's
 * {@link ChestedHorseContainerOverlayLayer} — that one decals the horse's BODY, which does
 * vanish, whereas vanilla renders equipped armor on an invisible mob regardless (layers run for
 * every non-spectator), so the armor floats visibly and must still glint, exactly as it does on
 * an invisible player. Safe because {@code ARMOR_ENTITY_GLINT} is built with
 * {@code EQUAL_DEPTH_TEST}: this pass can only produce pixels where an earlier pass wrote an
 * exactly-matching depth value, so it is inherently self-gating — wherever vanilla's base armor
 * pass drew nothing, this draws nothing. That same property is why the posing sequence above
 * must stay byte-for-byte identical to vanilla's: drift the pose and the depths stop matching,
 * and the glint silently vanishes rather than landing visibly in the wrong place.
 */
@OnlyIn(Dist.CLIENT)
public class HorseArmorGlintLayer extends RenderLayer<Horse, HorseModel<Horse>> {

    private final HorseModel<Horse> model;

    public HorseArmorGlintLayer(RenderLayerParent<Horse, HorseModel<Horse>> parent, EntityModelSet modelSet) {
        super(parent);
        this.model = new HorseModel<>(modelSet.bakeLayer(ModelLayers.HORSE_ARMOR));
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int packedLight, Horse horse,
                        float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks,
                        float netHeadYaw, float headPitch) {
        ItemStack stack = horse.getArmor();
        if (!(stack.getItem() instanceof HorseArmorItem) || !stack.hasFoil()) return;

        this.getParentModel().copyPropertiesTo(this.model);
        this.model.prepareMobModel(horse, limbSwing, limbSwingAmount, partialTick);
        this.model.setupAnim(horse, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);

        VertexConsumer glintBuffer = bufferSource.getBuffer(RenderType.armorEntityGlint());
        this.model.renderToBuffer(poseStack, glintBuffer, packedLight, OverlayTexture.NO_OVERLAY,
                1.0F, 1.0F, 1.0F, 1.0F);
    }
}
