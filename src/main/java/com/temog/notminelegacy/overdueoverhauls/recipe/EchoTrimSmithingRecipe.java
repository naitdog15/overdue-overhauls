package com.temog.notminelegacy.overdueoverhauls.recipe;

import com.google.gson.JsonObject;

import com.temog.notminelegacy.overdueoverhauls.EchoTrimData;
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
 * Smithing table recipe: applies the "Echoing" tag to trimmed armor.
 *
 * <p>Slot layout:
 * <ul>
 *   <li>Template (0): empty</li>
 *   <li>Base (1): trimmed armor that is NOT already echoing</li>
 *   <li>Addition (2): Echo Shard</li>
 * </ul>
 *
 * <p>Output: same armor with {@code "Echoing": true}.
 */
public class EchoTrimSmithingRecipe implements SmithingRecipe {

    private final ResourceLocation id;

    public EchoTrimSmithingRecipe(ResourceLocation id) {
        this.id = id;
    }

    // ── Recipe logic ───────────────────────────────────────────────────

    @Override
    public boolean matches(Container container, Level level) {
        ItemStack template = container.getItem(0);
        ItemStack base     = container.getItem(1);
        ItemStack addition = container.getItem(2);

        if (!template.isEmpty()) return false;
        if (!addition.is(Items.ECHO_SHARD)) return false;
        if (!(base.getItem() instanceof ArmorItem)) return false;
        // Must have a trim already applied
        if (ArmorTrim.getTrim(level.registryAccess(), base).isEmpty()) return false;
        // Must not already be echoing (no double-apply)
        return !EchoTrimData.isEchoing(base);
    }

    @Override
    public ItemStack assemble(Container container, RegistryAccess registryAccess) {
        ItemStack result = container.getItem(1).copy();
        result.setCount(1);
        EchoTrimData.setEchoing(result, true);
        return result;
    }

    @Override
    public ItemStack getResultItem(RegistryAccess registryAccess) {
        return ItemStack.EMPTY;
    }

    // ── SmithingRecipe slot predicates ─────────────────────────────────

    @Override
    public boolean isTemplateIngredient(ItemStack stack) {
        return stack.isEmpty();
    }

    @Override
    public boolean isBaseIngredient(ItemStack stack) {
        return stack.getItem() instanceof ArmorItem;
    }

    @Override
    public boolean isAdditionIngredient(ItemStack stack) {
        return stack.is(Items.ECHO_SHARD);
    }

    // ── Boilerplate ────────────────────────────────────────────────────

    @Override
    public ResourceLocation getId() {
        return id;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return OORecipes.ECHO_TRIM_SMITHING_SERIALIZER.get();
    }

    // ── Serializer ─────────────────────────────────────────────────────

    public static class Serializer implements RecipeSerializer<EchoTrimSmithingRecipe> {

        @Override
        public EchoTrimSmithingRecipe fromJson(ResourceLocation id, JsonObject json) {
            return new EchoTrimSmithingRecipe(id);
        }

        @Override
        public EchoTrimSmithingRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            return new EchoTrimSmithingRecipe(id);
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, EchoTrimSmithingRecipe recipe) {
        }
    }
}
