package com.temog.notminelegacy.overdueoverhauls.recipe;

import com.google.gson.JsonObject;

import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;
import com.temog.notminelegacy.overdueoverhauls.events.WaxedItemHandler;
import com.temog.notminelegacy.overdueoverhauls.registry.OORecipes;

import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Shapeless crafting recipe: <strong>Soap + Waxed Item → Item (wax removed)</strong>.
 * <p>
 * Consumes the soap and clears {@link WaxedItemHandler#TAG_WAXED}, restoring
 * the item to its original (enchantable-again) state. Mirror of
 * {@link HoneycombWaxRecipe}.
 * <p>
 * The recipe only matches when Supplementaries is loaded and exactly two
 * items are in the grid: one soap, one waxed item.
 */
public class SoapWaxRemoveRecipe extends CustomRecipe {

    public SoapWaxRemoveRecipe(ResourceLocation id, CraftingBookCategory category) {
        super(id, category);
    }

    @Override
    public boolean matches(CraftingContainer container, Level level) {
        if (!SupplementariesCompat.isLoaded()) return false;

        boolean foundSoap = false;
        boolean foundWaxed = false;
        int nonEmptySlots = 0;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            nonEmptySlots++;

            if (SupplementariesCompat.isSoap(stack)) {
                if (foundSoap) return false; // only one soap
                foundSoap = true;
            } else if (WaxedItemHandler.isWaxed(stack)) {
                if (foundWaxed) return false; // only one item
                foundWaxed = true;
            } else {
                return false; // unexpected/unwaxed item
            }
        }

        return foundSoap && foundWaxed && nonEmptySlots == 2;
    }

    @Override
    public ItemStack assemble(CraftingContainer container, RegistryAccess registryAccess) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && WaxedItemHandler.isWaxed(stack)) {
                ItemStack result = stack.copy();
                result.setCount(1);
                if (result.hasTag()) {
                    result.getTag().remove(WaxedItemHandler.TAG_WAXED);
                    if (result.getTag().isEmpty()) {
                        result.setTag(null);
                    }
                }
                return result;
            }
        }
        return ItemStack.EMPTY;
    }

    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return width * height >= 2;
    }

    @Override
    public ItemStack getResultItem(RegistryAccess registryAccess) {
        return ItemStack.EMPTY; // dynamic output — depends on input item
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
        // Consume both soap and the item
        return NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return OORecipes.SOAP_WAX_REMOVE_SERIALIZER.get();
    }

    // ── Serializer ─────────────────────────────────────────────────────

    public static class Serializer implements RecipeSerializer<SoapWaxRemoveRecipe> {

        @Override
        public SoapWaxRemoveRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new SoapWaxRemoveRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public SoapWaxRemoveRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            return new SoapWaxRemoveRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, SoapWaxRemoveRecipe recipe) {
            // No extra data needed
        }
    }
}
