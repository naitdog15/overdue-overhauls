package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.blackgear.vanillabackport.common.level.items.WolfArmorItem;
import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;
import com.temog.notminelegacy.overdueoverhauls.enchant.ArmorEnchantRegistry;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Allows wolf armor to accept enchantments at the enchanting table.
 *
 * <p>A plain method merged into {@link WolfArmorItem}'s bytecode provides a concrete
 * override of {@link net.minecraftforge.common.extensions.IForgeItem#canApplyAtEnchantingTable},
 * taking precedence over the interface default for instances of this class.
 *
 * <p>A class mixin is used instead of an interface mixin because {@code @Inject} is not
 * supported in interface mixins by Mixin 0.8.5.
 *
 * <p>Only applied when VanillaBackport is present (guarded by
 * {@link com.temog.notminelegacy.overdueoverhauls.mixin.OverdueOverhaulsMixinPlugin}).
 *
 * <p>This mixin holds <b>zero</b> policy — every deny/allow/category/canEnchant decision lives in
 * {@link ArmorEnchantRegistry}. It also keeps covering the anvil for free, since
 * {@code AnvilMenu.createResult} and the enchanting table both funnel through
 * {@code Enchantment#canEnchant} → this same override point.
 */
@Mixin(value = WolfArmorItem.class, remap = false)
public class WolfArmorTableEnchantMixin {

    public boolean canApplyAtEnchantingTable(ItemStack stack, Enchantment enchantment) {
        // MUST be checked first, before the registry is ever touched — see
        // ArmorEnchantRegistry.isReentrantCanEnchantCheck()'s javadoc for the recursion this
        // breaks (REQUIRE_CAN_ENCHANT's deliberate enchantment.canEnchant(stack) call re-enters
        // this exact method via Forge's IForgeItemStack hook).
        if (ArmorEnchantRegistry.isReentrantCanEnchantCheck()) {
            return enchantment.category.canEnchant(stack.getItem());
        }
        if (!ArmorEnchantConfig.WOLF_ARMOR_ENCHANTING_ENABLED.get()) {
            return enchantment.category.canEnchant(stack.getItem());
        }
        return ArmorEnchantRegistry.isAllowed(ArmorEnchantRegistry.ArmorKind.WOLF, enchantment, stack);
    }
}
