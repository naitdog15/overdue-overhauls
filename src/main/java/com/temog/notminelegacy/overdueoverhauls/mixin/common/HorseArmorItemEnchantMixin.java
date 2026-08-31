package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;
import net.minecraft.world.item.HorseArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Makes all {@link HorseArmorItem} variants enchantable and gives them durability.
 *
 * <p>Targets {@link Item} (the declaring class) rather than {@link HorseArmorItem} so
 * that Mixin can resolve these inherited methods without a generated refmap.
 * Each injector guards with {@code instanceof HorseArmorItem} so non-armor items
 * are unaffected.
 */
@Mixin(Item.class)
public abstract class HorseArmorItemEnchantMixin {

    @Inject(method = "isEnchantable", at = @At("HEAD"), cancellable = true)
    private void temog$makeEnchantable(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof HorseArmorItem)) return;
        if (ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get())
            cir.setReturnValue(true);
    }

    @Inject(method = "canBeDepleted", at = @At("HEAD"), cancellable = true)
    private void temog$canBeDepleted(CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof HorseArmorItem)) return;
        if (ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get())
            cir.setReturnValue(true);
    }

    @Inject(method = "getMaxDamage", at = @At("HEAD"), cancellable = true)
    private void temog$getMaxDamage(CallbackInfoReturnable<Integer> cir) {
        if (!((Object) this instanceof HorseArmorItem self)) return;
        if (!ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get()) return;
        cir.setReturnValue(ArmorEnchantConfig.horseMaxDamage(self.getProtection()));
    }

    @Inject(method = "getEnchantmentValue", at = @At("HEAD"), cancellable = true)
    private void temog$enchantmentValue(CallbackInfoReturnable<Integer> cir) {
        if (!((Object) this instanceof HorseArmorItem self)) return;
        if (!ArmorEnchantConfig.HORSE_ARMOR_ENCHANTING_ENABLED.get()) return;
        cir.setReturnValue(ArmorEnchantConfig.horseEnchantability(self.getProtection()));
    }

}
