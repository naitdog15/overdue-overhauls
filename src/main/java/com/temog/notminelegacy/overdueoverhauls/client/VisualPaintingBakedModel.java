package com.temog.notminelegacy.overdueoverhauls.client;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockElement;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.BlockModelRotation;
import net.minecraft.client.resources.model.Material;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.level.block.state.BlockState;

import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.client.model.geometry.UnbakedGeometryHelper;

import com.temog.notminelegacy.overdueoverhauls.client.TrimmedArmorBakedModel;

/**
 * A BakedModel wrapper for the painting item that swaps the item texture
 * based on the {@code EntityTag.variant} NBT tag. Each painting variant
 * (e.g. "minecraft:kebab", "easel_does_it:culture") gets its own unique item
 * appearance.
 * <p>
 * Vanilla painting textures are at {@code overdueoverhauls:item/paintings/<path>}
 * (e.g. {@code item/paintings/kebab}). Modded painting textures live in subfolders
 * named after the mod (e.g. {@code item/paintings/easeldoesit/culture}).
 * <p>
 * This mirrors the approach used by {@link TrimmedArmorBakedModel} — wrap at
 * {@code ModelEvent.ModifyBakingResult}, resolve dynamically via
 * {@link ItemOverrides}.
 */
public class VisualPaintingBakedModel implements BakedModel {

    private static final Logger LOGGER = LogUtils.getLogger();

    /**
     * Maps mod namespaces to the folder names used under {@code item/paintings/}.
     * Mods whose namespace matches the folder name (after stripping underscores)
     * don't need an entry here — only mismatches require an explicit alias.
     */
        private static final Map<String, String> NAMESPACE_FOLDER_ALIASES = Map.of();

    private final BakedModel base;
    private final ItemOverrides overrides;

    /** Cache of fully-baked variant models keyed by variant path (e.g. "kebab"). */
    private final Map<String, BakedModel> variantCache = new ConcurrentHashMap<>();
    /** Negative cache — variants we've tried and found no texture for. */
    private final Map<String, Boolean> missingCache = new ConcurrentHashMap<>();

    public VisualPaintingBakedModel(BakedModel base) {
        this.base = base;
        this.overrides = new PaintingVariantOverrides();
    }

    // ---------- Namespace → folder resolution ----------

    /**
     * Converts a full variant string like {@code "easel_does_it:culture"} into
     * a list of candidate sprite paths to try, in priority order.
     * <p>
     * For {@code minecraft} namespace, returns just the path (e.g. {@code "kebab"}).
     * For modded namespaces, tries: explicit alias folder, underscores-stripped
     * folder, then raw namespace folder.
     */
    private static List<String> getCandidatePaths(String namespace, String path) {
        if ("minecraft".equals(namespace)) {
            return List.of(path);
        }

        java.util.ArrayList<String> candidates = new java.util.ArrayList<>(3);
        java.util.HashSet<String> seen = new java.util.HashSet<>(3);

        // 1. Explicit alias (e.g. alexsmobs → alexmobs)
        String alias = NAMESPACE_FOLDER_ALIASES.get(namespace);
        if (alias != null && seen.add(alias)) {
            candidates.add(alias + "/" + path);
        }

        // 2. Underscores stripped (e.g. easel_does_it → easeldoesit)
        String stripped = namespace.replace("_", "");
        if (seen.add(stripped)) {
            candidates.add(stripped + "/" + path);
        }

        // 3. Raw namespace as-is (e.g. supplementaries → supplementaries)
        if (seen.add(namespace)) {
            candidates.add(namespace + "/" + path);
        }

        return candidates;
    }

    // ---------- On-demand variant model generation ----------

    @Nullable
    private BakedModel getOrBuildVariantModel(String namespace, String path) {
        // Cache key is the full variant id
        String cacheKey = namespace + ":" + path;

        // Fast paths
        if (missingCache.containsKey(cacheKey)) return null;
        BakedModel cached = variantCache.get(cacheKey);
        if (cached != null) return cached;

        Function<ResourceLocation, TextureAtlasSprite> atlas;
        try {
            atlas = Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS);
        } catch (Exception e) {
            return null; // Atlas not ready — don't cache, will retry
        }

        // Try each candidate sprite path in priority order
        TextureAtlasSprite sprite = null;
        ResourceLocation spriteLoc = null;
        for (String candidate : getCandidatePaths(namespace, path)) {
            ResourceLocation loc = new ResourceLocation("overdueoverhauls", "item/paintings/" + candidate);
            try {
                TextureAtlasSprite s = atlas.apply(loc);
                if (s != null && !s.contents().name().equals(MissingTextureAtlasSprite.getLocation())) {
                    sprite = s;
                    spriteLoc = loc;
                    break;
                }
            } catch (Exception e) {
                // Try next candidate
            }
        }

        if (sprite == null) {
            missingCache.put(cacheKey, true);
            return null;
        }

        // Build a full item model from this sprite (layer 0 — replaces the painting texture)
        List<BlockElement> elements = UnbakedGeometryHelper
                .createUnbakedItemElements(0, sprite.contents());

        final TextureAtlasSprite variantSprite = sprite;
        Function<Material, TextureAtlasSprite> spriteGetter = m -> variantSprite;

        List<BakedQuad> quads = UnbakedGeometryHelper.bakeElements(
                elements, spriteGetter, BlockModelRotation.X0_Y0, spriteLoc);

        if (quads.isEmpty()) {
            missingCache.put(cacheKey, true);
            return null;
        }

        BakedModel variantModel = new ReplacedModel(base, quads);
        variantCache.put(cacheKey, variantModel);
        LOGGER.info("[OverdueOverhauls] Built visual painting model for variant '{}:{}' ({} quads, sprite={})",
                namespace, path, quads.size(), spriteLoc);
        return variantModel;
    }

    // ---------- Custom ItemOverrides ----------

    private class PaintingVariantOverrides extends ItemOverrides {
        @Override
        @Nullable
        public BakedModel resolve(BakedModel model, ItemStack stack,
                @Nullable ClientLevel level, @Nullable LivingEntity entity, int seed) {
            CompoundTag tag = stack.getTag();
            if (tag != null && tag.contains("EntityTag")) {
                CompoundTag entityTag = tag.getCompound("EntityTag");
                if (entityTag.contains("variant")) {
                    String variant = entityTag.getString("variant");
                    // Split "minecraft:kebab" → namespace="minecraft", path="kebab"
                    int colon = variant.indexOf(':');
                    String namespace = colon >= 0 ? variant.substring(0, colon) : "minecraft";
                    String path = colon >= 0 ? variant.substring(colon + 1) : variant;

                    BakedModel variantModel = getOrBuildVariantModel(namespace, path);
                    if (variantModel != null) {
                        return variantModel;
                    }
                }
            }

            // No variant tag or no texture — use vanilla painting model
            BakedModel originalResult = base.getOverrides().resolve(base, stack, level, entity, seed);
            return originalResult != null ? originalResult : base;
        }
    }

    // ---------- Replaced model: full texture swap (not overlay) ----------

    public static class ReplacedModel implements BakedModel {
        private final BakedModel base;
        private final List<BakedQuad> replacementQuads;

        public ReplacedModel(BakedModel base, List<BakedQuad> replacementQuads) {
            this.base = base;
            this.replacementQuads = replacementQuads;
        }

        @Override
        @SuppressWarnings("deprecation")
        public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random) {
            // Return ONLY our variant quads (full replacement, not composite)
            if (side != null) return List.of();
            return replacementQuads;
        }

        @Override
        public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side,
                RandomSource random, ModelData modelData, @Nullable RenderType renderType) {
            if (side != null) return List.of();
            return replacementQuads;
        }

        @Override public boolean useAmbientOcclusion() { return base.useAmbientOcclusion(); }
        @Override public boolean isGui3d() { return base.isGui3d(); }
        @Override public boolean usesBlockLight() { return base.usesBlockLight(); }
        @Override public boolean isCustomRenderer() { return base.isCustomRenderer(); }
        @Override @SuppressWarnings("deprecation")
        public TextureAtlasSprite getParticleIcon() { return base.getParticleIcon(); }
        @Override @SuppressWarnings("deprecation")
        public ItemTransforms getTransforms() { return base.getTransforms(); }
        @Override public ItemOverrides getOverrides() { return ItemOverrides.EMPTY; }

        @Override
        public List<RenderType> getRenderTypes(ItemStack stack, boolean fabulous) {
            return base.getRenderTypes(stack, fabulous);
        }

        @Override
        public List<BakedModel> getRenderPasses(ItemStack stack, boolean fabulous) {
            return List.of(this);
        }

        @Override
        public BakedModel applyTransform(ItemDisplayContext context, PoseStack poseStack, boolean applyLeftHandTransform) {
            base.applyTransform(context, poseStack, applyLeftHandTransform);
            return this;
        }
    }

    // ---------- Delegate to base ----------

    @Override
    @SuppressWarnings("deprecation")
    public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random) {
        return base.getQuads(state, side, random);
    }

    @Override
    public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side,
            RandomSource random, ModelData modelData, @Nullable RenderType renderType) {
        return base.getQuads(state, side, random, modelData, renderType);
    }

    @Override public boolean useAmbientOcclusion() { return base.useAmbientOcclusion(); }
    @Override public boolean isGui3d() { return base.isGui3d(); }
    @Override public boolean usesBlockLight() { return base.usesBlockLight(); }
    @Override public boolean isCustomRenderer() { return base.isCustomRenderer(); }
    @Override @SuppressWarnings("deprecation")
    public TextureAtlasSprite getParticleIcon() { return base.getParticleIcon(); }
    @Override @SuppressWarnings("deprecation")
    public ItemTransforms getTransforms() { return base.getTransforms(); }
    @Override public ItemOverrides getOverrides() { return overrides; }

    @Override
    public List<RenderType> getRenderTypes(ItemStack stack, boolean fabulous) {
        return base.getRenderTypes(stack, fabulous);
    }

    @Override
    public List<BakedModel> getRenderPasses(ItemStack stack, boolean fabulous) {
        return base.getRenderPasses(stack, fabulous);
    }

    @Override
    public BakedModel applyTransform(ItemDisplayContext context, PoseStack poseStack, boolean applyLeftHandTransform) {
        return base.applyTransform(context, poseStack, applyLeftHandTransform);
    }
}
