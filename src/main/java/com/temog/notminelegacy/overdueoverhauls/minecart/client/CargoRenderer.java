package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoGeometry;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoHold;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoKind;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoRules;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import java.util.HashMap;
import java.util.Map;

/**
 * Draws a cart's cargo inside the minecart model: stepped-cube piles of raw ore (the approved pile textures, tiled in model
 * pixels) and flat cauldron-style fluid surfaces. Called from {@code MinecartRendererCargoMixin} AFTER the cart body is drawn (the
 * translucent water must come after the floor and walls, see the mixin), in the model frame (y up, 16 px to the block; the mixin
 * undoes the body's {@code scale(-1,-1,1)}), so the smoothed cart pose and the hurt shake carry over. The shapes come
 * from {@link CargoGeometry}.
 */
public final class CargoRenderer {

    private CargoRenderer() {}

    private static final String PILE_DIR = "textures/entity/cargo_pile/wagon_pile_";

    /** Items with their own painted pile set; every other tagged item uses the greyscale generic set, tinted. */
    private static final Map<Item, String> OWN_SETS = new HashMap<>();

    static {
        OWN_SETS.put(Items.RAW_IRON, "raw_iron");
        OWN_SETS.put(Items.RAW_COPPER, "raw_copper");
        OWN_SETS.put(Items.RAW_GOLD, "raw_gold");
    }

    /** Average sprite colour (0xRRGGBB, already scaled for the greyscale set) per item, filled on first use. */
    private static final Map<Item, Integer> TINTS = new HashMap<>();
    private static final int FALLBACK_TINT = 0x8A8A8A;
    /** Mean grey of the generic set is about 0.49, so the tint is lifted to land near the item's own brightness. */
    private static final float TINT_LIFT_MAX = 2.0F;

    private static final Map<String, ResourceLocation> SETS = new HashMap<>();

    private static ResourceLocation tex(String set, String face) {
        return SETS.computeIfAbsent(set + "_" + face,
                k -> new ResourceLocation("overdueoverhauls", PILE_DIR + k + ".png"));
    }

    private static final ResourceLocation WATER = new ResourceLocation("block/water_still");
    private static final ResourceLocation LAVA = new ResourceLocation("block/lava_still");
    private static final ResourceLocation SNOW = new ResourceLocation("block/powder_snow");

    private static final float PX = 1.0F / 16.0F;

    /** Draws the cargo of {@code cart}. The caller has checked {@link CargoRules#shouldRender}. */
    public static void render(OORideableMinecart cart, PoseStack ps, MultiBufferSource buf, int light) {
        CargoHold hold = cart.getCargo();
        CargoKind kind = hold.kind();
        if (kind == CargoKind.SOLID && hold.item() != null) {
            renderPile(hold, ps, buf, light);
        } else if (kind.isFluid()) {
            renderFluid(cart, hold, ps, buf, light);
        }
    }

    // ─── Solids ────────────────────────────────────────────────────────

    private static void renderPile(CargoHold hold, PoseStack ps, MultiBufferSource buf, int light) {
        Item item = hold.item();
        String own = OWN_SETS.get(item);
        String set = own != null ? own : "generic";
        int tint = own != null ? 0xFFFFFF : tintFor(item);
        float r = (tint >> 16 & 0xFF) / 255.0F, g = (tint >> 8 & 0xFF) / 255.0F, b = (tint & 0xFF) / 255.0F;
        VertexConsumer top = buf.getBuffer(RenderType.entityCutoutNoCull(tex(set, "top")));
        VertexConsumer side = buf.getBuffer(RenderType.entityCutoutNoCull(tex(set, "side")));
        PoseStack.Pose pose = ps.last();
        Matrix4f m = pose.pose();
        Matrix3f n = pose.normal();
        double[][] boxes = CargoGeometry.boxes(hold.renderState());
        for (double[] bx : boxes) {
            float x0 = (float) bx[0], x1 = (float) bx[3];
            float z0 = (float) bx[2], z1 = (float) bx[5];
            float y0 = (float) (CargoGeometry.FLOOR_Y_PX + bx[1]), y1 = (float) (CargoGeometry.FLOOR_Y_PX + bx[4]);
            // Top face: pixel-anchored over the interior, so neighbouring steps keep one continuous texture.
            quad(top, m, n, light, r, g, b, 1.0F,
                    x0 * PX, y1 * PX, z0 * PX, (x0 + 8) / 16, (z0 + 6) / 16,
                    x0 * PX, y1 * PX, z1 * PX, (x0 + 8) / 16, (z1 + 6) / 16,
                    x1 * PX, y1 * PX, z1 * PX, (x1 + 8) / 16, (z1 + 6) / 16,
                    x1 * PX, y1 * PX, z0 * PX, (x1 + 8) / 16, (z0 + 6) / 16,
                    0, 1, 0);
            // Sides: row 0 of the side texture is the ragged top edge, so it sits at the top of every step.
            float vTop = 0.0F, vBot = (y1 - y0) / 16.0F;
            // -z / +z faces run along x
            quad(side, m, n, light, r, g, b, 1.0F,
                    x0 * PX, y1 * PX, z0 * PX, (x0 + 8) / 16, vTop,
                    x1 * PX, y1 * PX, z0 * PX, (x1 + 8) / 16, vTop,
                    x1 * PX, y0 * PX, z0 * PX, (x1 + 8) / 16, vBot,
                    x0 * PX, y0 * PX, z0 * PX, (x0 + 8) / 16, vBot,
                    0, 0, -1);
            quad(side, m, n, light, r, g, b, 1.0F,
                    x1 * PX, y1 * PX, z1 * PX, (x1 + 8) / 16, vTop,
                    x0 * PX, y1 * PX, z1 * PX, (x0 + 8) / 16, vTop,
                    x0 * PX, y0 * PX, z1 * PX, (x0 + 8) / 16, vBot,
                    x1 * PX, y0 * PX, z1 * PX, (x1 + 8) / 16, vBot,
                    0, 0, 1);
            // -x / +x faces run along z
            quad(side, m, n, light, r, g, b, 1.0F,
                    x0 * PX, y1 * PX, z1 * PX, (z1 + 6) / 16, vTop,
                    x0 * PX, y1 * PX, z0 * PX, (z0 + 6) / 16, vTop,
                    x0 * PX, y0 * PX, z0 * PX, (z0 + 6) / 16, vBot,
                    x0 * PX, y0 * PX, z1 * PX, (z1 + 6) / 16, vBot,
                    -1, 0, 0);
            quad(side, m, n, light, r, g, b, 1.0F,
                    x1 * PX, y1 * PX, z0 * PX, (z0 + 6) / 16, vTop,
                    x1 * PX, y1 * PX, z1 * PX, (z1 + 6) / 16, vTop,
                    x1 * PX, y0 * PX, z1 * PX, (z1 + 6) / 16, vBot,
                    x1 * PX, y0 * PX, z0 * PX, (z0 + 6) / 16, vBot,
                    1, 0, 0);
        }
    }

    /** The generic set's tint for an item: its model's particle sprite averaged once, kept in hue and lifted to suit the grey set. */
    private static int tintFor(Item item) {
        Integer cached = TINTS.get(item);
        if (cached != null) return cached;
        int tint = FALLBACK_TINT;
        try {
            TextureAtlasSprite sprite = Minecraft.getInstance().getItemRenderer()
                    .getModel(new ItemStack(item), null, null, 0).getParticleIcon();
            NativeImage img = sprite.contents().getOriginalImage();
            long r = 0, g = 0, b = 0;
            int count = 0;
            for (int y = 0; y < img.getHeight(); y++) {
                for (int x = 0; x < img.getWidth(); x++) {
                    int abgr = img.getPixelRGBA(x, y);
                    if ((abgr >>> 24) < 128) continue;
                    r += abgr & 0xFF;
                    g += abgr >> 8 & 0xFF;
                    b += abgr >> 16 & 0xFF;
                    count++;
                }
            }
            if (count > 0) {
                float ar = (float) r / count, ag = (float) g / count, ab = (float) b / count;
                float max = Math.max(1.0F, Math.max(ar, Math.max(ag, ab)));
                float lift = Math.min(TINT_LIFT_MAX, 255.0F / max);
                tint = (Math.min(255, Math.round(ar * lift)) << 16) | (Math.min(255, Math.round(ag * lift)) << 8)
                        | Math.min(255, Math.round(ab * lift));
            }
        } catch (Throwable ignored) {
            // no pixel access for this model: keep the neutral tint
        }
        TINTS.put(item, tint);
        return tint;
    }

    // ─── Fluids ────────────────────────────────────────────────────────

    private static void renderFluid(OORideableMinecart cart, CargoHold hold, PoseStack ps, MultiBufferSource buf, int light) {
        CargoKind kind = hold.kind();
        ResourceLocation spriteName = kind == CargoKind.LAVA ? LAVA : kind == CargoKind.WATER ? WATER : SNOW;
        TextureAtlasSprite sprite = Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS).apply(spriteName);
        float r = 1.0F, g = 1.0F, b = 1.0F, a = 1.0F;
        int lit = light;
        RenderType type = RenderType.entityCutoutNoCull(TextureAtlas.LOCATION_BLOCKS);
        if (kind == CargoKind.WATER) {
            int rgb = BiomeColors.getAverageWaterColor(cart.level(), cart.blockPosition());
            r = (rgb >> 16 & 0xFF) / 255.0F;
            g = (rgb >> 8 & 0xFF) / 255.0F;
            b = (rgb & 0xFF) / 255.0F;
            a = 0.85F;
            type = RenderType.entityTranslucent(TextureAtlas.LOCATION_BLOCKS);
        } else if (kind == CargoKind.LAVA) {
            lit = LightTexture.FULL_BRIGHT;
        }
        VertexConsumer vc = buf.getBuffer(type);
        PoseStack.Pose pose = ps.last();
        float y = (float) (CargoGeometry.FLOOR_Y_PX + CargoGeometry.fluidTopPx(hold.amount())) * PX;
        float x0 = (float) -CargoGeometry.HALF_X_PX * PX, x1 = (float) CargoGeometry.HALF_X_PX * PX;
        float z0 = (float) -CargoGeometry.HALF_Z_PX * PX, z1 = (float) CargoGeometry.HALF_Z_PX * PX;
        float u0 = sprite.getU0(), u1 = sprite.getU(16.0), v0 = sprite.getV0();
        float vSpan = sprite.getV1() - v0;
        // 16 x 12 px window of the sprite's first frame (the atlas keeps the animated frame in that rectangle)
        float vz = v0 + vSpan * (12.0F / 16.0F);
        quad(vc, pose.pose(), pose.normal(), lit, r, g, b, a,
                x0, y, z0, u0, v0,
                x0, y, z1, u0, vz,
                x1, y, z1, u1, vz,
                x1, y, z0, u1, v0,
                0, 1, 0);
    }

    // ─── Vertex helper ─────────────────────────────────────────────────

    private static void quad(VertexConsumer vc, Matrix4f m, Matrix3f n, int light, float r, float g, float b, float a,
                             float ax, float ay, float az, float au, float av,
                             float bx, float by, float bz, float bu, float bv,
                             float cx, float cy, float cz, float cu, float cv,
                             float dx, float dy, float dz, float du, float dv,
                             float nx, float ny, float nz) {
        vertex(vc, m, n, light, r, g, b, a, ax, ay, az, au, av, nx, ny, nz);
        vertex(vc, m, n, light, r, g, b, a, bx, by, bz, bu, bv, nx, ny, nz);
        vertex(vc, m, n, light, r, g, b, a, cx, cy, cz, cu, cv, nx, ny, nz);
        vertex(vc, m, n, light, r, g, b, a, dx, dy, dz, du, dv, nx, ny, nz);
    }

    private static void vertex(VertexConsumer vc, Matrix4f m, Matrix3f n, int light, float r, float g, float b, float a,
                               float x, float y, float z, float u, float v, float nx, float ny, float nz) {
        vc.vertex(m, x, y, z).color(r, g, b, a).uv(u, v).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light)
                .normal(n, nx, ny, nz).endVertex();
    }
}
