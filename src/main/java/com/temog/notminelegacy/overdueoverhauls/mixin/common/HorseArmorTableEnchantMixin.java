package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;
import com.temog.notminelegacy.overdueoverhauls.enchant.ArmorEnchantRegistry;
import net.minecraft.world.item.HorseArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Allows horse armor to accept enchantments at the enchanting table.
 *
 * <p>A plain method merged into {@link HorseArmorItem}'s bytecode provides a concrete
 * override of {@link net.minecraftforge.common.extensions.IForgeItem#canApplyAtEnchantingTable},
 * taking precedence over the interface default for instances of this class.
 *
 * <p>A class mixin is used instead of an interface mixin because {@code @Inject} is not
 * supported in interface mixins by Mixin 0.8.5.
 *
 * <p>This mixin holds <b>zero</b> policy — every deny/allow/category/canEnchant decision lives in
 * {@link ArmorEnchantRegistry}. It also keeps covering the anvil for free, since
 * {@code AnvilMenu.createResult} and the enchanting table both funnel through
 * {@code Enchantment#canEnchant} → this same override point.
 */
@Mixin(HorseArmorItem.class)
public class HorseArmorTableEnchantMixin {

    public boolean canApplyAtEnchantingTable(ItemStack stack, Enchantment enchantment) {
        // MUST be checked first, before the registry is ever touched. See
        // ArmorEnchantRegistry.isReentrantCanEnchantCheck()'s javadoc for the exact recursion this
        // breaks: the registry's REQUIRE_CAN_ENCHANT step deliberately calls
        // enchantment.canEnchant(stack), whose default implementation re-enters this very method
        // via Forge's IForgeItemStack hook. Answering with the raw category check here — instead
        // of calling back into ArmorEnchantRegistry.isAllowed(...) — is what stops that from
        // becoming a StackOverflowError.
        if (ArmorEnchantRegistry.isReentrantCanEnchantCheck()) {
            return enchantment.category.canEnchant(stack.getItem());
        }
        if (!ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get()) {
            return enchantment.category.canEnchant(stack.getItem());
        }
        return ArmorEnchantRegistry.isAllowed(ArmorEnchantRegistry.ArmorKind.HORSE, enchantment, stack);
    }
}
