package com.temog.notminelegacy.overdueoverhauls.client;

import java.util.function.Function;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.Util;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * Custom {@link RenderType} definitions for Overdue Overhauls rendering effects.
 * <p>
 * Extends {@link RenderStateShard} to gain access to the {@code protected static}
 * render state constants (shader, transparency, write mask, layering, etc.).
 */
public class TemogRenderTypes extends RenderStateShard {

    /** Never instantiated — only here for access to protected static fields. */
    private TemogRenderTypes() {
        super("temog_dummy", () -> {}, () -> {});
    }

    /**
     * An additive emissive render type similar to {@link RenderType#eyes} but
     * with {@code VIEW_OFFSET_Z_LAYERING} to prevent z-fighting when rendered
     * on top of armor models. Without the z-offset, the glow geometry sits at
     * the exact same depth as the base armor and gets occluded by the depth test.
     */
    private static final Function<ResourceLocation, RenderType> TRIM_GLOW =
            Util.memoize((texture) -> {
                RenderType.CompositeState state = RenderType.CompositeState.builder()
                        .setShaderState(RENDERTYPE_EYES_SHADER)
                        .setTextureState(new RenderStateShard.TextureStateShard(texture, false, false))
                        .setTransparencyState(ADDITIVE_TRANSPARENCY)
                        .setWriteMaskState(COLOR_WRITE)
                        .setLayeringState(VIEW_OFFSET_Z_LAYERING)
                        .setCullState(NO_CULL)
                        .createCompositeState(false);
                return RenderType.create(
                        "temog_trim_glow",
                        DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS,
                        256,
                        false, false,
                        state);
            });

    /**
     * Returns a cached additive-blend, emissive, z-offset render type suitable
     * for rendering glowing armor trim overlays on entity models.
     *
     * @param atlasTexture the armor trims atlas texture location
     * @return the render type (memoized per texture)
     */
    public static RenderType trimGlow(ResourceLocation atlasTexture) {
        return TRIM_GLOW.apply(atlasTexture);
    }

    // ── Inverted pot glow ───────────────────────────────────────────

    /**
     * Additive emissive render type using the custom
     * {@code temog_pot_glow_inverted} shader, which <em>inverts</em> the
     * texture RGB in the fragment stage. Dark pattern pixels become bright and
     * bright background pixels become dark, so only the design shape on a
     * decorated pot glows when combined with additive blending.
     */
    private static final ShaderStateShard POT_GLOW_INVERTED_SHADER =
            new ShaderStateShard(TemogShaders::getPotGlowInvertedShader);

    private static final Function<ResourceLocation, RenderType> POT_GLOW_INVERTED =
            Util.memoize((texture) -> {
                RenderType.CompositeState state = RenderType.CompositeState.builder()
                        .setShaderState(POT_GLOW_INVERTED_SHADER)
                        .setTextureState(new RenderStateShard.TextureStateShard(texture, false, false))
                        .setTransparencyState(ADDITIVE_TRANSPARENCY)
                        .setWriteMaskState(COLOR_WRITE)
                        .setLayeringState(VIEW_OFFSET_Z_LAYERING)
                        .setCullState(NO_CULL)
                        .createCompositeState(false);
                return RenderType.create(
                        "temog_pot_glow_inverted",
                        DefaultVertexFormat.NEW_ENTITY,
                        VertexFormat.Mode.QUADS,
                        256,
                        false, false,
                        state);
            });

    /**
     * Returns a cached additive-blend, emissive, inverted-texture render type
     * for rendering glowing design overlays on decorated pots.
     *
     * @param atlasTexture the decorated pot atlas texture location
     * @return the render type (memoized per texture)
     */
    public static RenderType potGlowInverted(ResourceLocation atlasTexture) {
        return POT_GLOW_INVERTED.apply(atlasTexture);
    }
}
