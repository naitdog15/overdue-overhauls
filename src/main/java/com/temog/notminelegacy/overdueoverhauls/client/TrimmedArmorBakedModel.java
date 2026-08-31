package com.temog.notminelegacy.overdueoverhauls.client;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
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
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterials;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.level.block.state.BlockState;

import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.client.model.geometry.UnbakedGeometryHelper;

/**
 * A BakedModel wrapper that intercepts item override resolution and returns a
 * composite model (base + trim overlay) when an armor trim is detected.
 * <p>
 * Overlay quads are generated <b>on demand</b> for whatever trim material is
 * actually present on the item stack — no hardcoded material list required.
 * The block atlas is not available during {@code ModelEvent.ModifyBakingResult},
 * so overlays must be built at render time when the atlas IS available.
 */
public class TrimmedArmorBakedModel implements BakedModel {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Sentinel for "we tried to build this material but the sprite wasn't found". */
    private static final BakedModel NOT_FOUND_SENTINEL = null;

    private final BakedModel base;
    private final String slotName;
    private final ItemOverrides overrides;

    /** Cache of already-built composite models keyed by material asset name.
     *  A null value means the sprite wasn't found (negative cache). */
    private final Map<String, BakedModel> trimCache = new ConcurrentHashMap<>();

    public TrimmedArmorBakedModel(BakedModel base, String slotName) {
        this.base = base;
        this.slotName = slotName;
        this.overrides = new TrimAwareOverrides();
    }

    // ---------- On-demand overlay quad generation ----------

    /**
     * Build (or retrieve from cache) a composite model for the given trim
     * material, optionally using a pattern-specific overlay texture.
     * <p>
     * When {@code patternAssetName} is non-null the method first tries a
     * <b>Visual Armor Trims</b> sprite at
     * {@code trims/items/{slot}_trim_{pattern}_{material}}.
     * If that sprite is missing it falls back to the generic
     * {@code trims/items/{slot}_trim_{material}} — so cross-mod
     * compatibility and modded materials are never broken.
     *
     * @param materialAssetName  the palette name (e.g. "quartz", "iron_darker", "starstone")
     * @param patternAssetName   the trim pattern id path (e.g. "sentry"), or null for generic
     * @return a composite BakedModel, or null if no sprite could be found
     */
    @Nullable
    private BakedModel getOrBuildTrimComposite(String materialAssetName,
                                               @Nullable String patternAssetName) {
        // Cache key includes pattern so "sentry/quartz" and "coast/quartz" are distinct
        String cacheKey = (patternAssetName != null ? patternAssetName + "/" : "") + materialAssetName;

        // Fast path — already cached (including negative cache of null)
        if (trimCache.containsKey(cacheKey)) {
            return trimCache.get(cacheKey);
        }

        // Try pattern-specific sprite first (Visual Armor Trims), then generic
        ResourceLocation patternSpriteLoc = patternAssetName != null
                ? new ResourceLocation("trims/items/" + slotName + "_trim_" + patternAssetName + "_" + materialAssetName)
                : null;
        ResourceLocation genericSpriteLoc = new ResourceLocation(
            "trims/items/" + slotName + "_trim_" + materialAssetName);
        ResourceLocation spriteLoc = patternSpriteLoc != null ? patternSpriteLoc : genericSpriteLoc;

        Function<ResourceLocation, TextureAtlasSprite> atlas;
        try {
            atlas = Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS);
        } catch (Exception e) {
            // Atlas not ready — don't cache, will retry
            LOGGER.warn("[NotMineLegacy] Atlas not available for {} / {}", slotName, materialAssetName);
            return null;
        }

        TextureAtlasSprite sprite = null;

        // Attempt 1: pattern-specific sprite (Visual Armor Trims)
        if (patternSpriteLoc != null) {
            try {
                TextureAtlasSprite candidate = atlas.apply(patternSpriteLoc);
                if (candidate != null && !candidate.contents().name().equals(MissingTextureAtlasSprite.getLocation())) {
                    sprite = candidate;
                    spriteLoc = patternSpriteLoc;
                }
            } catch (Exception e) {
                // Pattern sprite not found — will try generic below
            }
        }

        // Attempt 2: generic sprite (vanilla / cross-mod fallback)
        if (sprite == null) {
            try {
                sprite = atlas.apply(genericSpriteLoc);
                spriteLoc = genericSpriteLoc;
            } catch (Exception e) {
                LOGGER.warn("[NotMineLegacy] Exception looking up sprite {}: {}", genericSpriteLoc, e.getMessage());
                trimCache.put(cacheKey, NOT_FOUND_SENTINEL);
                return null;
            }
        }

        if (sprite == null || sprite.contents().name().equals(MissingTextureAtlasSprite.getLocation())) {
            LOGGER.info("[NotMineLegacy] Trim sprite not found in blocks atlas: {} (slot={})",
                    genericSpriteLoc, slotName);
            trimCache.put(cacheKey, NOT_FOUND_SENTINEL);
            return null;
        }

        // Generate overlay quads at layer 1 (slight Z offset above base)
        List<BlockElement> elements = UnbakedGeometryHelper
            .createUnbakedItemElements(1, sprite.contents());

        // createUnbakedItemElements sets face textures to "layer1", which
        // bakeElements wraps in Material(BLOCK_ATLAS, RL("layer1")).
        // That RL doesn't exist in the atlas — we must return our actual sprite.
        final TextureAtlasSprite overlaySprite = sprite;
        Function<Material, TextureAtlasSprite> spriteGetter = m -> overlaySprite;

        List<BakedQuad> overlayQuads = UnbakedGeometryHelper.bakeElements(
            elements, spriteGetter, BlockModelRotation.X0_Y0, spriteLoc);

        BakedModel composite;
        if (!overlayQuads.isEmpty()) {
            composite = new CompositeModel(base, overlayQuads);
            LOGGER.info("[NotMineLegacy] Built trim overlay for {} / {} ({} quads, sprite={})",
                    slotName, cacheKey, overlayQuads.size(), spriteLoc);
        } else {
            composite = NOT_FOUND_SENTINEL;
        }
        trimCache.put(cacheKey, composite);
        return composite;
    }

    // ---------- Custom ItemOverrides that handles trims ----------

    private class TrimAwareOverrides extends ItemOverrides {

        /** Only log once per item type to avoid spam */
        private final Set<String> loggedItems = ConcurrentHashMap.newKeySet();

        @Override
        @Nullable
        public BakedModel resolve(BakedModel model, ItemStack stack,
                @Nullable ClientLevel level, @Nullable LivingEntity entity, int seed) {
            // Check for a trim on the item FIRST — our dynamic overlay handles
            // ALL materials (vanilla + modded) to avoid:
            //   1) Vanilla model-file bugs (e.g., netherite_chestplate_netherite_trim.json missing)
            //   2) item_model_index collisions between modded materials and vanilla
            //   3) Missing _darker variant models
            if (level != null && stack.getItem() instanceof ArmorItem armorItem) {
                var trimOpt = ArmorTrim.getTrim(level.registryAccess(), stack);
                if (trimOpt.isPresent()) {
                    ArmorTrim trim = trimOpt.get();
                    var trimMaterial = trim.material().value();
                    String materialAssetName = trimMaterial.assetName();

                    // Extract the pattern asset name for Visual Armor Trims lookup
                    // e.g. minecraft:sentry → "sentry"
                    String patternAssetName = trim.pattern().value().assetId().getPath();

                    // Check for same-material-on-same-armor darker variant
                    // (e.g., iron trim on iron armor → use "iron_darker" palette)
                    String paletteToUse = materialAssetName;
                    if (armorItem.getMaterial() instanceof ArmorMaterials armorMat) {
                        String override = trimMaterial.overrideArmorMaterials().get(armorMat);
                        if (override != null) {
                            paletteToUse = override;
                        }
                    }

                    String itemKey = stack.getItem().toString() + "/" + patternAssetName + "/" + paletteToUse;
                    if (loggedItems.add(itemKey)) {
                        ResourceLocation itemId = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
                        LOGGER.info("[NotMineLegacy] TrimAwareOverrides.resolve(): item={}, pattern={}, material={}, palette={}",
                                itemId, patternAssetName, materialAssetName, paletteToUse);
                    }

                    // Always use our dynamic overlay — it handles all materials correctly
                    // using the cross-pollinated palette sprites in the blocks atlas.
                    // Pattern-specific sprites (Visual Armor Trims) are tried first,
                    // with automatic fallback to generic sprites for cross-mod compat.
                    BakedModel trimModel = getOrBuildTrimComposite(paletteToUse, patternAssetName);
                    if (trimModel != null) {
                        return trimModel;
                    }
                }
            }

            // No trim present — try vanilla overrides, then fall back to base
            BakedModel originalResult = base.getOverrides().resolve(base, stack, level, entity, seed);
            if (originalResult != null && originalResult != base) {
                return originalResult;
            }
            return originalResult != null ? originalResult : base;
        }
    }

    // ---------- Composite model: base armor + trim overlay quads ----------

    public static class CompositeModel implements BakedModel {
        private final BakedModel base;
        private final List<BakedQuad> overlayQuads;
        private volatile boolean loggedQuads = false;

        public CompositeModel(BakedModel base, List<BakedQuad> overlayQuads) {
            this.base = base;
            this.overlayQuads = overlayQuads;
            LOGGER.info("[NotMineLegacy] CompositeModel created: base={}, overlays={}, isCustomRenderer={}",
                    base.getClass().getSimpleName(), overlayQuads.size(), base.isCustomRenderer());
            if (!overlayQuads.isEmpty()) {
                BakedQuad q = overlayQuads.get(0);
                LOGGER.info("[NotMineLegacy]   sample quad: dir={}, tint={}, shade={}, sprite={}",
                        q.getDirection(), q.getTintIndex(), q.isShade(),
                        q.getSprite() != null ? q.getSprite().contents().name() : "NULL");
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side, RandomSource random) {
            if (side != null) return base.getQuads(state, side, random);

            List<BakedQuad> baseQuads = base.getQuads(state, null, random);
            List<BakedQuad> combined = new java.util.ArrayList<>(baseQuads.size() + overlayQuads.size());
            combined.addAll(baseQuads);
            combined.addAll(overlayQuads);
            if (!loggedQuads) {
                loggedQuads = true;
                LOGGER.info("[NotMineLegacy] CompositeModel.getQuads(side=null): base={}, overlay={}, total={}",
                        baseQuads.size(), overlayQuads.size(), combined.size());
            }
            return combined;
        }

        @Override
        public List<BakedQuad> getQuads(@Nullable BlockState state, @Nullable Direction side,
                RandomSource random, ModelData modelData, @Nullable RenderType renderType) {
            if (side != null) return base.getQuads(state, side, random, modelData, renderType);

            List<BakedQuad> baseQuads = base.getQuads(state, null, random, modelData, renderType);
            List<BakedQuad> combined = new java.util.ArrayList<>(baseQuads.size() + overlayQuads.size());
            combined.addAll(baseQuads);
            combined.addAll(overlayQuads);
            return combined;
        }

        @Override public boolean useAmbientOcclusion() { return base.useAmbientOcclusion(); }
        @Override public boolean isGui3d() { return base.isGui3d(); }
        @Override public boolean usesBlockLight() { return base.usesBlockLight(); }
        @Override public boolean isCustomRenderer() { return base.isCustomRenderer(); }
        @Override @SuppressWarnings("deprecation")
        public TextureAtlasSprite getParticleIcon() { return base.getParticleIcon(); }
        @Override @SuppressWarnings("deprecation")
        public ItemTransforms getTransforms() { return base.getTransforms(); }
        @Override public ItemOverrides getOverrides() { return base.getOverrides(); }

        @Override
        public List<RenderType> getRenderTypes(ItemStack stack, boolean fabulous) {
            return base.getRenderTypes(stack, fabulous);
        }

        @Override
        public List<BakedModel> getRenderPasses(ItemStack stack, boolean fabulous) {
            // Must return THIS composite so that getQuads() is called on us (the overlay),
            // NOT on the base model.  Forge's ItemRenderer iterates getRenderPasses() and
            // calls getQuads() on each pass — returning [base] would skip our overlay.
            return List.of(this);
        }

        @Override
        public BakedModel applyTransform(ItemDisplayContext context, PoseStack poseStack, boolean applyLeftHandTransform) {
            // Apply the base model's transform (modifies poseStack) but return THIS composite,
            // NOT the base model.  ForgeHooksClient.handleCameraTransforms() uses the return
            // value to replace the model reference — returning base would drop the overlay.
            base.applyTransform(context, poseStack, applyLeftHandTransform);
            return this;
        }
    }

    // ---------- Delegate everything else to the base model ----------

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
