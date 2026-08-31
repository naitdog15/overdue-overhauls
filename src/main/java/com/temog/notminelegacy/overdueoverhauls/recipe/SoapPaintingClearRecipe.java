package com.temog.notminelegacy.overdueoverhauls.recipe;

import com.google.gson.JsonObject;

import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;
import com.temog.notminelegacy.overdueoverhauls.registry.OORecipes;

import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Shapeless crafting recipe: <strong>Soap + Painted Painting → Blank Painting</strong>.
 * <p>
 * Consumes the soap item and strips the painting's {@code EntityTag.variant}
 * NBT, returning a blank (unassigned) painting. This is the only way to
 * "re-blank" a painting when Supplementaries is installed.
 * <p>
 * The recipe only matches when:
 * <ul>
 *   <li>Supplementaries is loaded (providing the soap item)</li>
 *   <li>Exactly two items are in the grid: one soap, one painting with a variant</li>
 * </ul>
 */
public class SoapPaintingClearRecipe extends CustomRecipe {

    public SoapPaintingClearRecipe(ResourceLocation id, CraftingBookCategory category) {
        super(id, category);
    }

    @Override
    public boolean matches(CraftingContainer container, Level level) {
        if (!SupplementariesCompat.isLoaded()) return false;

        boolean foundSoap = false;
        boolean foundPaintedPainting = false;
        int nonEmptySlots = 0;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            nonEmptySlots++;

            if (SupplementariesCompat.isSoap(stack)) {
                if (foundSoap) return false; // only one soap allowed
                foundSoap = true;
            } else if (stack.is(Items.PAINTING)) {
                if (foundPaintedPainting) return false; // only one painting allowed
                // Must have a variant assigned
                if (hasPaintingVariant(stack)) {
                    foundPaintedPainting = true;
                } else {
                    return false; // blank painting — nothing to clear
                }
            } else {
                return false; // unexpected item
            }
        }

        return foundSoap && foundPaintedPainting && nonEmptySlots == 2;
    }

    @Override
    public ItemStack assemble(CraftingContainer container, RegistryAccess registryAccess) {
        // Return a blank painting (no EntityTag)
        return new ItemStack(Items.PAINTING);
    }

    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return width * height >= 2;
    }

    @Override
    public ItemStack getResultItem(RegistryAccess registryAccess) {
        return new ItemStack(Items.PAINTING);
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
        // Default behaviour: consume all inputs (soap is consumed, painting is consumed)
        return NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return OORecipes.SOAP_PAINTING_CLEAR_SERIALIZER.get();
    }

    // ── Helpers ────────────────────────────────────────────────────────

    private static boolean hasPaintingVariant(ItemStack stack) {
        if (!stack.hasTag()) return false;
        var tag = stack.getTag();
        if (!tag.contains("EntityTag")) return false;
        return tag.getCompound("EntityTag").contains("variant");
    }

    // ── Serializer ─────────────────────────────────────────────────────

    public static class Serializer implements RecipeSerializer<SoapPaintingClearRecipe> {

        @Override
        public SoapPaintingClearRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new SoapPaintingClearRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public SoapPaintingClearRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            return new SoapPaintingClearRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, SoapPaintingClearRecipe recipe) {
            // No extra data needed
        }
    }
}
