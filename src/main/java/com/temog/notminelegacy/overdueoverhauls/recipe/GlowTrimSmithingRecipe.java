package com.temog.notminelegacy.overdueoverhauls.recipe;

import com.google.gson.JsonObject;

import com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler;
import com.temog.notminelegacy.overdueoverhauls.registry.OORecipes;

import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.level.Level;

/**
 * Custom smithing table recipe that permanently applies a glowing trim effect
 * to trimmed armor by adding the {@code "GlowingTrim": true} NBT tag.
 *
 * <p>Slot layout:
 * <ul>
 *   <li>Template (0): empty — no template item needed</li>
 *   <li>Base (1): any armor item that already has an {@link ArmorTrim}</li>
 *   <li>Addition (2): glow ink sac</li>
 * </ul>
 *
 * <p>Output: the same armor with {@code "GlowingTrim": true} written into its NBT.
 * Applying again toggles it back off.
 */
public class GlowTrimSmithingRecipe implements SmithingRecipe {

    private final ResourceLocation id;

    public GlowTrimSmithingRecipe(ResourceLocation id) {
        this.id = id;
    }

    // ── Recipe logic ───────────────────────────────────────────────────

    @Override
    public boolean matches(Container container, Level level) {
        ItemStack template = container.getItem(0); // template slot
        ItemStack base     = container.getItem(1); // armor slot
        ItemStack addition = container.getItem(2); // addition slot

        // Template slot must be empty (no template item needed)
        if (!template.isEmpty()) return false;
        // Addition must be glow ink sac
        if (!addition.is(Items.GLOW_INK_SAC)) return false;
        // Base must be armor
        if (!(base.getItem() instanceof ArmorItem)) return false;
        // Armor must already have a trim applied
        return ArmorTrim.getTrim(level.registryAccess(), base).isPresent();
    }

    @Override
    public ItemStack assemble(Container container, RegistryAccess registryAccess) {
        ItemStack result = container.getItem(1).copy();
        result.setCount(1);
        // Toggle: if already glowing, turn it off; otherwise turn it on
        boolean currentlyGlowing = result.hasTag()
                && result.getTag().getBoolean(GlowInkSacHandler.TAG_GLOWING_TRIM);
        if (currentlyGlowing) {
            result.getOrCreateTag().remove(GlowInkSacHandler.TAG_GLOWING_TRIM);
        } else {
            result.getOrCreateTag().putBoolean(GlowInkSacHandler.TAG_GLOWING_TRIM, true);
        }
        return result;
    }

    /**
     * The result preview shown in the output slot.
     * Since the actual armor type is dynamic, we return EMPTY here and let the
     * smithing screen call {@link #assemble} once ingredients are filled.
     */
    @Override
    public ItemStack getResultItem(RegistryAccess registryAccess) {
        return ItemStack.EMPTY;
    }

    // ── SmithingRecipe slot predicates (used by UI highlighting) ──────

    @Override
    public boolean isTemplateIngredient(ItemStack stack) {
        // No template required — slot should be empty
        return stack.isEmpty();
    }

    @Override
    public boolean isBaseIngredient(ItemStack stack) {
        return stack.getItem() instanceof ArmorItem;
    }

    @Override
    public boolean isAdditionIngredient(ItemStack stack) {
        return stack.is(Items.GLOW_INK_SAC);
    }

    // ── Recipe boilerplate ─────────────────────────────────────────────

    @Override
    public ResourceLocation getId() {
        return id;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return OORecipes.GLOW_TRIM_SMITHING_SERIALIZER.get();
    }

    // ── Inner serializer ───────────────────────────────────────────────

    public static class Serializer implements RecipeSerializer<GlowTrimSmithingRecipe> {

        @Override
        public GlowTrimSmithingRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new GlowTrimSmithingRecipe(id);
        }

        @Override
        public GlowTrimSmithingRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            return new GlowTrimSmithingRecipe(id);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, GlowTrimSmithingRecipe recipe) {
            // No variable data to serialize
        }
    }
}
