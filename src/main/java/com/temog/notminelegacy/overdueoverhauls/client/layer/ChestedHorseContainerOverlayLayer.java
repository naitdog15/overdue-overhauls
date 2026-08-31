package com.temog.notminelegacy.overdueoverhauls.client.layer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.horse.ChestedHorseContainerAccess;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.horse.AbstractChestedHorse;
import net.minecraft.world.item.DyeColor;

/**
 * Renders OverdueOverhauls' own ender-chest / shulker-box container kinds on
 * donkeys/mules. Entirely self-contained: reads only {@link ChestedHorseContainerAccess}
 * (this module's own mixin-exposed interface, auto-synced via vanilla entity data —
 * no custom network packet needed), and has no dependency on Building Bridges' own
 * separate variant-chest overlay layer, which handles the external-mod (Quark /
 * Ascended Quark / Twilight Forest) wooden chest variants instead.
 *
 * <p>Same decal technique as that layer (and the vanilla iron-golem-cracks layer):
 * re-render the already-posed parent model with a mostly-transparent overlay
 * texture whose only opaque pixels sit on the chest-bag UVs — identical pose stack
 * means bit-identical depth, so it draws cleanly over the vanilla chest pixels with
 * no z-fighting and no extra geometry.
 *
 * <p>The shulker box is dye-tintable the vanilla way (sheep wool / wolf collar):
 * one near-white greyscale texture ({@code shulker_box_donkey_tintable.png}) whose
 * RGB is multiplied at render time by {@link DyeColor#getTextureDiffuseColors()},
 * mirroring {@code WolfCollarLayer}'s {@code renderToBuffer(..., r, g, b, 1.0F)}
 * idiom — replacing the never-finished 16-precomputed-colour texture set (archived
 * under {@code reference/Old Assets/}, not restored). An undyed shulker box
 * (color id -1) keeps rendering exactly as before: the original hand-composed
 * {@code shulker_box_donkey.png} at white tint (1,1,1).
 */
public class ChestedHorseContainerOverlayLayer<T extends LivingEntity, M extends EntityModel<T>>
        extends RenderLayer<T, M> {

    private static final ResourceLocation ENDER_CHEST_TEXTURE = new ResourceLocation(
            OverdueOverhauls.MODID, "textures/entity/chested_horse/ender_chest_donkey.png");
    private static final ResourceLocation SHULKER_BOX_TEXTURE = new ResourceLocation(
            OverdueOverhauls.MODID, "textures/entity/chested_horse/shulker_box_donkey.png");
    private static final ResourceLocation SHULKER_BOX_TINTABLE_TEXTURE = new ResourceLocation(
            OverdueOverhauls.MODID, "textures/entity/chested_horse/shulker_box_donkey_tintable.png");

    public ChestedHorseContainerOverlayLayer(RenderLayerParent<T, M> parent) {
        super(parent);
    }

    @Override
    public void render(PoseStack poseStack, MultiBufferSource bufferSource, int packedLight, T entity,
                       float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks,
                       float netHeadYaw, float headPitch) {
        if (entity.isInvisible()) return;
        if (!(entity instanceof AbstractChestedHorse horse) || !horse.hasChest()) return;
        if (!(entity instanceof ChestedHorseContainerAccess access)) return;

        ResourceLocation texture;
        float r = 1.0f;
        float g = 1.0f;
        float b = 1.0f;
        int type = access.overdueoverhauls$getContainerType();
        if (type == ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST) {
            texture = ENDER_CHEST_TEXTURE;
        } else if (type == ChestedHorseContainerAccess.CONTAINER_SHULKER_BOX) {
            int colorId = access.overdueoverhauls$getShulkerColor();
            if (colorId < 0) {
                texture = SHULKER_BOX_TEXTURE; // undyed — unchanged from before
            } else {
                texture = SHULKER_BOX_TINTABLE_TEXTURE;
                float[] diffuse = DyeColor.byId(colorId).getTextureDiffuseColors();
                r = diffuse[0];
                g = diffuse[1];
                b = diffuse[2];
            }
        } else {
            return; // plain/variant wooden chest — Building Bridges' own layer handles that
        }

        VertexConsumer buffer = bufferSource.getBuffer(RenderType.entityCutoutNoCull(texture));
        this.getParentModel().renderToBuffer(poseStack, buffer, packedLight, OverlayTexture.NO_OVERLAY,
                r, g, b, 1.0f);
    }
}
