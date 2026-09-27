package com.temog.notminelegacy.overdueoverhauls.enchant;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentCategory;

/**
 * Reach — extends both block reach and attack range of a held tool by {@code level} blocks
 * (I = +1, II = +2, III = +3).
 *
 * <p>This class only decides where the enchantment may be sourced (tools, via
 * {@link EnchantmentCategory#DIGGER}, at the table and the anvil). The actual effect lives in
 * {@link com.temog.notminelegacy.overdueoverhauls.events.ReachEnchantHandler}, which adds the
 * reach as attribute modifiers so it stacks with whatever reach the tool already grants.
 *
 * <p>Other modules can widen the targets and mark enchantments as exclusive through
 * {@link ReachEnchantHooks}; on its own the enchantment is tool-only.
 *
 * <p>Costs follow Fortune's curve on purpose — a rare, mid-tier utility enchantment — and are the
 * knobs to touch if it turns out too easy or too hard to find.
 */
public class ReachEnchantment extends Enchantment {

    public static final int MAX_LEVEL = 3;

    public ReachEnchantment() {
        super(Rarity.RARE, EnchantmentCategory.DIGGER, new EquipmentSlot[]{EquipmentSlot.MAINHAND});
    }

    @Override
    public int getMaxLevel() {
        return MAX_LEVEL;
    }

    @Override
    public int getMinCost(int level) {
        return 15 + (level - 1) * 9;
    }

    @Override
    public int getMaxCost(int level) {
        return this.getMinCost(level) + 50;
    }

    /**
     * {@code canEnchant} (anvil) routes through here too. Delegates to the category check first —
     * horse/wolf armor is decided inside {@code super} by ArmorEnchantRegistry exactly as before —
     * and only then asks the extra targets other modules registered.
     */
    @Override
    public boolean canApplyAtEnchantingTable(ItemStack stack) {
        return super.canApplyAtEnchantingTable(stack) || ReachEnchantHooks.isExtraTarget(stack.getItem());
    }

    @Override
    protected boolean checkCompatibility(Enchantment other) {
        return super.checkCompatibility(other) && !ReachEnchantHooks.isExclusive(other);
    }
}
