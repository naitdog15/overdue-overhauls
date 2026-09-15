package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.recipe.EchoTrimSmithingRecipe;
import com.temog.notminelegacy.overdueoverhauls.recipe.GlowTrimSmithingRecipe;
import com.temog.notminelegacy.overdueoverhauls.recipe.HoneycombWaxRecipe;
import com.temog.notminelegacy.overdueoverhauls.recipe.SoapEnchantCleanseRecipe;
import com.temog.notminelegacy.overdueoverhauls.recipe.SoapPaintingClearRecipe;
import com.temog.notminelegacy.overdueoverhauls.recipe.SoapTrimClearRecipe;
import com.temog.notminelegacy.overdueoverhauls.recipe.SoapWaxRemoveRecipe;

import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

public final class OORecipes {

    public static final DeferredRegister<RecipeSerializer<?>> RECIPE_SERIALIZERS =
            DeferredRegister.create(ForgeRegistries.RECIPE_SERIALIZERS, OverdueOverhauls.MODID);

    /** Serializer for the "glow ink sac on trimmed armor" smithing recipe. */
    public static final RegistryObject<RecipeSerializer<GlowTrimSmithingRecipe>>
            GLOW_TRIM_SMITHING_SERIALIZER = RECIPE_SERIALIZERS.register(
                    "glow_trim_smithing",
                    GlowTrimSmithingRecipe.Serializer::new);

    /** Serializer for the "echo shard on trimmed armor" smithing recipe. */
    public static final RegistryObject<RecipeSerializer<EchoTrimSmithingRecipe>>
            ECHO_TRIM_SMITHING_SERIALIZER = RECIPE_SERIALIZERS.register(
                    "echo_trim_smithing",
                    EchoTrimSmithingRecipe.Serializer::new);

    /** Serializer for the "soap + painted painting → blank painting" recipe. */
    public static final RegistryObject<RecipeSerializer<SoapPaintingClearRecipe>>
            SOAP_PAINTING_CLEAR_SERIALIZER = RECIPE_SERIALIZERS.register(
                    "soap_painting_clear",
                    SoapPaintingClearRecipe.Serializer::new);

    /** Serializer for the "soap + trimmed armor → armor without trim" recipe. */
    public static final RegistryObject<RecipeSerializer<SoapTrimClearRecipe>>
            SOAP_TRIM_CLEAR_SERIALIZER = RECIPE_SERIALIZERS.register(
                    "soap_trim_clear",
                    SoapTrimClearRecipe.Serializer::new);

    /** Serializer for the "soap + enchanted item → item without enchantments" recipe. */
    public static final RegistryObject<RecipeSerializer<SoapEnchantCleanseRecipe>>
            SOAP_ENCHANT_CLEANSE_SERIALIZER = RECIPE_SERIALIZERS.register(
                    "soap_enchant_cleanse",
                    SoapEnchantCleanseRecipe.Serializer::new);

    /** Serializer for the "honeycomb + enchantable item → waxed item" recipe. */
    public static final RegistryObject<RecipeSerializer<HoneycombWaxRecipe>>
            HONEYCOMB_WAX_SERIALIZER = RECIPE_SERIALIZERS.register(
                    "honeycomb_item_wax",
                    HoneycombWaxRecipe.Serializer::new);

    /** Serializer for the "soap + waxed item → item with wax removed" recipe. */
    public static final RegistryObject<RecipeSerializer<SoapWaxRemoveRecipe>>
            SOAP_WAX_REMOVE_SERIALIZER = RECIPE_SERIALIZERS.register(
                    "soap_item_unwax",
                    SoapWaxRemoveRecipe.Serializer::new);

    public static void register(IEventBus bus) {
        RECIPE_SERIALIZERS.register(bus);
    }

    private OORecipes() {}
}
