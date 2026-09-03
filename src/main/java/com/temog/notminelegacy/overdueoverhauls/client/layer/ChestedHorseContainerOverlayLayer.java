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
 * <p>The shulker box uses 17 pre-generated textures ({@code shulker_box_donkey.png}
 * for the undyed box plus {@code shulker_box_donkey_<DyeColor name>.png} for each of
 * the 16 dye colours) instead of a single tinted texture. Their colours are resolved
 * from vanilla's own post-1.14 {@code textures/entity/shulker/*.png} sheets by the
 * workspace generator {@code _tools/generate_donkey_shulker_textures.py}; see the
 * design doc at {@code ../../_reference/overdue-overhauls/docs/donkey-shulker/PLAN.md}
 * for the construction and palette contract. Because the colours are baked in ahead
 * of time rather than sampled at render time, a resource pack that retextures
 * vanilla's own shulkers has no effect here — pack authors must override these 17
 * mod textures directly to reskin the donkey/mule overlay.
 */
public class ChestedHorseContainerOverlayLayer<T extends LivingEntity, M extends EntityModel<T>>
        extends RenderLayer<T, M> {

    private static final ResourceLocation ENDER_CHEST_TEXTURE = new ResourceLocation(
            OverdueOverhauls.MODID, "textures/entity/chested_horse/ender_chest_donkey.png");
    private static final ResourceLocation SHULKER_BOX_TEXTURE = new ResourceLocation(
            OverdueOverhauls.MODID, "textures/entity/chested_horse/shulker_box_donkey.png");
    private static final ResourceLocation[] SHULKER_BOX_DYED = buildDyedTextures();

    private static ResourceLocation[] buildDyedTextures() {
        ResourceLocation[] textures = new ResourceLocation[16];
        for (DyeColor color : DyeColor.values()) {
            textures[color.getId()] = new ResourceLocation(OverdueOverhauls.MODID,
                    "textures/entity/chested_horse/shulker_box_donkey_" + color.getName() + ".png");
        }
        return textures;
    }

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
        int type = access.overdueoverhauls$getContainerType();
        if (type == ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST) {
            texture = ENDER_CHEST_TEXTURE;
        } else if (type == ChestedHorseContainerAccess.CONTAINER_SHULKER_BOX) {
            int colorId = access.overdueoverhauls$getShulkerColor();
            if (colorId < 0) {
                texture = SHULKER_BOX_TEXTURE; // undyed — unchanged from before
            } else {
                // DyeColor.byId clamps out-of-range ids to WHITE.
                DyeColor color = DyeColor.byId(colorId);
                texture = SHULKER_BOX_DYED[color.getId()];
            }
        } else {
            return; // plain/variant wooden chest — Building Bridges' own layer handles that
        }

        VertexConsumer buffer = bufferSource.getBuffer(RenderType.entityCutoutNoCull(texture));
        this.getParentModel().renderToBuffer(poseStack, buffer, packedLight, OverlayTexture.NO_OVERLAY,
                1.0f, 1.0f, 1.0f, 1.0f);
    }
}
