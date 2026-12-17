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
}
