package com.temog.notminelegacy.overdueoverhauls.client;

import java.io.IOException;

import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

/**
 * Registers custom shaders used by Temog rendering effects and holds static
 * references to the loaded {@link ShaderInstance}s.
 * <p>
 * Currently registers:
 * <ul>
 *   <li><b>temog_pot_glow_inverted</b> — a variant of {@code rendertype_eyes}
 *       that <em>inverts</em> the texture RGB in the fragment shader. Dark
 *       pattern pixels become bright and bright background pixels become dark,
 *       so that when combined with additive blending only the design shape on
 *       a decorated pot glows.</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID,
        bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class TemogShaders {

    private TemogShaders() {}

    // ── Pot glow (inverted) ─────────────────────────────────────────

    private static ShaderInstance potGlowInvertedShader;

    /**
     * Returns the loaded inverted-pot-glow shader instance.
     * Used by {@link TemogRenderTypes} to build the pot glow render type.
     *
     * @throws IllegalStateException if called before shader registration
     */
    public static ShaderInstance getPotGlowInvertedShader() {
        return potGlowInvertedShader;
    }

    // ── Registration ────────────────────────────────────────────────

    @SubscribeEvent
    public static void onRegisterShaders(RegisterShadersEvent event) throws IOException {
        event.registerShader(
                new ShaderInstance(event.getResourceProvider(),
                        "temog_pot_glow_inverted",
                        DefaultVertexFormat.NEW_ENTITY),
                shader -> potGlowInvertedShader = shader
        );
    }
}
