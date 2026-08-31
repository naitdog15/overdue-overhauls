package com.temog.notminelegacy.overdueoverhauls.recipe;

import com.google.gson.JsonObject;

import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;
import com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler;
import com.temog.notminelegacy.overdueoverhauls.registry.OORecipes;

import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.armortrim.ArmorTrim;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Shapeless crafting recipe: <strong>Soap + Trimmed Armor → Armor (no trim)</strong>.
 * <p>
 * Consumes the soap item and strips the armor's {@code "Trim"} and
 * {@code "GlowingTrim"} NBT tags, returning the same armor piece without
 * any trim applied.
 * <p>
 * The recipe only matches when:
 * <ul>
 *   <li>Supplementaries is loaded (providing the soap item)</li>
 *   <li>Exactly two items are in the grid: one soap, one trimmed armor piece</li>
 * </ul>
 */
public class SoapTrimClearRecipe extends CustomRecipe {

    public SoapTrimClearRecipe(ResourceLocation id, CraftingBookCategory category) {
        super(id, category);
    }

    @Override
    public boolean matches(CraftingContainer container, Level level) {
        if (!SupplementariesCompat.isLoaded()) return false;

        boolean foundSoap = false;
        boolean foundTrimmedArmor = false;
        int nonEmptySlots = 0;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            nonEmptySlots++;

            if (SupplementariesCompat.isSoap(stack)) {
                if (foundSoap) return false; // only one soap
                foundSoap = true;
            } else if (stack.getItem() instanceof ArmorItem) {
                if (foundTrimmedArmor) return false; // only one armor piece
                // Must have a trim applied
                if (ArmorTrim.getTrim(level.registryAccess(), stack).isPresent()) {
                    foundTrimmedArmor = true;
                } else {
                    return false; // no trim — nothing to clear
                }
            } else {
                return false; // unexpected item
            }
        }

        return foundSoap && foundTrimmedArmor && nonEmptySlots == 2;
    }

    @Override
    public ItemStack assemble(CraftingContainer container, RegistryAccess registryAccess) {
        // Find the armor piece and copy it
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.getItem() instanceof ArmorItem) {
                ItemStack result = stack.copy();
                result.setCount(1);
                // Strip the trim tag
                if (result.hasTag()) {
                    result.getTag().remove(ArmorTrim.TAG_TRIM_ID);
                    result.getTag().remove(GlowInkSacHandler.TAG_GLOWING_TRIM);
                    // Clean up empty tag compound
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
        return ItemStack.EMPTY; // dynamic output — depends on input armor
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
        // Consume both soap and armor
        return NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return OORecipes.SOAP_TRIM_CLEAR_SERIALIZER.get();
    }

    // ── Serializer ─────────────────────────────────────────────────────

    public static class Serializer implements RecipeSerializer<SoapTrimClearRecipe> {

        @Override
        public SoapTrimClearRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new SoapTrimClearRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public SoapTrimClearRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            return new SoapTrimClearRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, SoapTrimClearRecipe recipe) {
            // No extra data needed
        }
    }
}
