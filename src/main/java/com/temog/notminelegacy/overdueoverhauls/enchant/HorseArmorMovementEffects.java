package com.temog.notminelegacy.overdueoverhauls.enchant;

import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;
import com.temog.notminelegacy.overdueoverhauls.horse.HorseArmorEquipmentAccess;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.item.HorseArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;

/**
 * Direct Frost Walker and Soul Speed support for horse armor.
 *
 * <p>Both enchantments are registered for {@link EquipmentSlot#FEET} only, while a
 * horse exposes its barding through {@link EquipmentSlot#CHEST}. Reading the CHEST
 * stack directly avoids the slot-filtered living-entity helper that makes both
 * enchantments invisible on horses.
 */
public final class HorseArmorMovementEffects {

    private HorseArmorMovementEffects() {
    }

    /**
     * <p><b>Check order matters here.</b> This runs from {@code LivingEntity#getBlockSpeedFactor},
     * which {@code Entity#move} calls for <em>every</em> moving entity on <em>every</em> tick — so
     * the overwhelming majority of calls are for something that isn't a horse at all. The cheap
     * {@code instanceof} therefore has to come first; putting the config lookup ahead of it would
     * pay {@link net.minecraftforge.common.ForgeConfigSpec.ConfigValue#get()}'s loaded-state
     * precondition on every entity in the world every tick, purely to answer a question that the
     * type check discards a moment later.
     */
    public static int getLevel(LivingEntity entity, Enchantment enchantment) {
        if (!(entity instanceof Horse horse)) return 0;
        if (!ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get()) return 0;

        ItemStack armor = horse.getItemBySlot(EquipmentSlot.CHEST);
        if (!(armor.getItem() instanceof HorseArmorItem)) return 0;
        return armor.getEnchantmentLevel(enchantment);
    }

    public static void damageForSoulSpeed(Horse horse) {
        ItemStack armor = horse.getItemBySlot(EquipmentSlot.CHEST);
        if (!(armor.getItem() instanceof HorseArmorItem)) return;

        armor.hurtAndBreak(1, horse, brokenHorse -> {
            ((HorseArmorEquipmentAccess) brokenHorse).overdueoverhauls$clearBrokenHorseArmor();
            brokenHorse.broadcastBreakEvent(EquipmentSlot.CHEST);
        });
    }
}
