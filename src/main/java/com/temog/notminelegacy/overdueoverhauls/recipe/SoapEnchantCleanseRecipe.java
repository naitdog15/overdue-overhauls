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
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Shapeless crafting recipe: <strong>Soap + Enchanted Item → Item (no enchantments)</strong>.
 * <p>
 * Consumes the soap item and strips the item's {@code "Enchantments"} NBT tag,
 * returning the same item stripped of every enchantment. Enchanted books are
 * untouched — they store enchantments under a different tag
 * ({@code "StoredEnchantments"}), and {@link ItemStack#isEnchanted()} never
 * matches them, so this recipe simply never fires for a book.
 * <p>
 * The recipe only matches when:
 * <ul>
 *   <li>Supplementaries is loaded (providing the soap item)</li>
 *   <li>Exactly two items are in the grid: one soap, one enchanted item</li>
 * </ul>
 */
public class SoapEnchantCleanseRecipe extends CustomRecipe {

    public SoapEnchantCleanseRecipe(ResourceLocation id, CraftingBookCategory category) {
        super(id, category);
    }

    @Override
    public boolean matches(CraftingContainer container, Level level) {
        if (!SupplementariesCompat.isLoaded()) return false;

        boolean foundSoap = false;
        boolean foundEnchanted = false;
        int nonEmptySlots = 0;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            nonEmptySlots++;

            if (SupplementariesCompat.isSoap(stack)) {
                if (foundSoap) return false; // only one soap
                foundSoap = true;
            } else if (stack.isEnchanted()) {
                if (foundEnchanted) return false; // only one item
                foundEnchanted = true;
            } else {
                return false; // unexpected/unenchanted item
            }
        }

        return foundSoap && foundEnchanted && nonEmptySlots == 2;
    }

    @Override
    public ItemStack assemble(CraftingContainer container, RegistryAccess registryAccess) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && stack.isEnchanted()) {
                ItemStack result = stack.copy();
                result.setCount(1);
                if (result.hasTag()) {
                    result.getTag().remove("Enchantments");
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
        return OORecipes.SOAP_ENCHANT_CLEANSE_SERIALIZER.get();
    }

    // ── Serializer ─────────────────────────────────────────────────────

    public static class Serializer implements RecipeSerializer<SoapEnchantCleanseRecipe> {

        @Override
        public SoapEnchantCleanseRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new SoapEnchantCleanseRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public SoapEnchantCleanseRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            return new SoapEnchantCleanseRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, SoapEnchantCleanseRecipe recipe) {
            // No extra data needed
        }
    }
}
