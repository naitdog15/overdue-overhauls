package com.temog.notminelegacy.overdueoverhauls.recipe;

import com.google.gson.JsonObject;

import com.temog.notminelegacy.overdueoverhauls.events.WaxedItemHandler;
import com.temog.notminelegacy.overdueoverhauls.registry.OORecipes;

import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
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
 * Shapeless crafting recipe: <strong>Honeycomb + enchantable, unenchanted item → Waxed item</strong>.
 * <p>
 * Consumes the honeycomb and marks the item {@link WaxedItemHandler#TAG_WAXED
 * "waxed"} (a tooltip line, and it can no longer be enchanted at the
 * enchanting table — see
 * {@link com.temog.notminelegacy.overdueoverhauls.mixin.common.WaxedItemEnchantGateMixin})
 * until soap removes the wax again ({@link SoapWaxRemoveRecipe}).
 * <p>
 * No Supplementaries dependency — honeycomb is vanilla. The recipe only
 * matches when exactly two items are in the grid: one honeycomb, one item
 * that is currently enchantable (which already implies not enchanted) and
 * not already waxed.
 */
public class HoneycombWaxRecipe extends CustomRecipe {

    public HoneycombWaxRecipe(ResourceLocation id, CraftingBookCategory category) {
        super(id, category);
    }

    @Override
    public boolean matches(CraftingContainer container, Level level) {
        boolean foundComb = false;
        boolean foundTarget = false;
        int nonEmptySlots = 0;

        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.isEmpty()) continue;
            nonEmptySlots++;

            if (stack.is(Items.HONEYCOMB)) {
                if (foundComb) return false; // only one honeycomb
                foundComb = true;
            } else if (stack.isEnchantable() && !WaxedItemHandler.isWaxed(stack)) {
                if (foundTarget) return false; // only one item
                foundTarget = true;
            } else {
                return false; // unexpected/ineligible item
            }
        }

        return foundComb && foundTarget && nonEmptySlots == 2;
    }

    @Override
    public ItemStack assemble(CraftingContainer container, RegistryAccess registryAccess) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && !stack.is(Items.HONEYCOMB)) {
                ItemStack result = stack.copy();
                result.setCount(1);
                CompoundTag tag = result.getOrCreateTag();
                tag.putBoolean(WaxedItemHandler.TAG_WAXED, true);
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
        // Consume both honeycomb and the item
        return NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return OORecipes.HONEYCOMB_WAX_SERIALIZER.get();
    }

    // ── Serializer ─────────────────────────────────────────────────────

    public static class Serializer implements RecipeSerializer<HoneycombWaxRecipe> {

        @Override
        public HoneycombWaxRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new HoneycombWaxRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public HoneycombWaxRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            return new HoneycombWaxRecipe(id, CraftingBookCategory.MISC);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, HoneycombWaxRecipe recipe) {
            // No extra data needed
        }
    }
}
