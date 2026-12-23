package com.temog.notminelegacy.overdueoverhauls.client;

import java.io.InputStream;
import java.util.Map;
import java.util.Optional;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;

import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.atlas.SpriteSource;
import net.minecraft.client.renderer.texture.atlas.SpriteSourceType;
import net.minecraft.client.renderer.texture.atlas.SpriteSources;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.entity.decoration.PaintingVariant;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

/**
 * Atlas source that makes an item icon for every registered painting, whichever mod added it, from the same
 * texture the placed painting uses. Runs on each resource load, so resource packs are followed.
 */
public final class PaintingIconSpriteSource implements SpriteSource {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final PaintingIconSpriteSource INSTANCE = new PaintingIconSpriteSource();
    private static final SpriteSourceType TYPE = new SpriteSourceType(Codec.unit(INSTANCE));

    private PaintingIconSpriteSource() {}

    /** Must run before the first resource load reads {@code atlases/blocks.json}. */
    public static void register() {
        SpriteSources.TYPES.putIfAbsent(new ResourceLocation(OverdueOverhauls.MODID, "painting_icons"), TYPE);
    }

    public static ResourceLocation iconId(String namespace, String path) {
        return new ResourceLocation(OverdueOverhauls.MODID, "item/painting_icons/" + namespace + "/" + path);
    }

    @Override
    public void run(ResourceManager resources, Output output) {
        for (Map.Entry<ResourceKey<PaintingVariant>, PaintingVariant> entry : BuiltInRegistries.PAINTING_VARIANT.entrySet()) {
            ResourceLocation variant = entry.getKey().location();
            Optional<Resource> texture = resources.getResource(
                    TEXTURE_ID_CONVERTER.idToFile(variant.withPrefix("painting/")));
            if (texture.isEmpty()) continue; // falls back to the plain painting item
            ResourceLocation icon = iconId(variant.getNamespace(), variant.getPath());
            output.add(icon, () -> createIcon(icon, texture.get(), entry.getValue()));
        }
    }

    @Nullable
    private static SpriteContents createIcon(ResourceLocation icon, Resource texture, PaintingVariant variant) {
        try (InputStream stream = texture.open(); NativeImage source = NativeImage.read(stream)) {
            int width = source.getWidth();
            int height = source.getHeight();
            Optional<AnimationMetadataSection> animation = texture.metadata().getSection(AnimationMetadataSection.SERIALIZER);
            if (animation.isPresent()) {
                FrameSize frame = animation.get().calculateFrameSize(width, height);
                width = Math.min(width, frame.width());
                height = Math.min(height, frame.height());
            }

            int[] pixels = new int[width * height];
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    pixels[y * width + x] = swapRedBlue(source.getPixelRGBA(x, y));
                }
            }
            int[] composed = PaintingIconFormula.compose(pixels, width, height,
                    variant.getWidth() / 16.0D, variant.getHeight() / 16.0D);

            int size = PaintingIconFormula.SIZE;
            NativeImage image = new NativeImage(size, size, true);
            for (int i = 0; i < composed.length; i++) {
                image.setPixelRGBA(i % size, i / size, swapRedBlue(composed[i]));
            }
            return new SpriteContents(icon, new FrameSize(size, size), image, AnimationMetadataSection.EMPTY);
        } catch (Exception e) {
            LOGGER.warn("[OverdueOverhauls] Could not make an item icon for painting {}", icon, e);
            return null;
        }
    }

    /** ARGB to NativeImage's ABGR and back. */
    private static int swapRedBlue(int color) {
        return color & 0xFF00FF00 | (color & 0xFF) << 16 | color >> 16 & 0xFF;
    }

    @Override
    public SpriteSourceType type() {
        return TYPE;
    }
}
