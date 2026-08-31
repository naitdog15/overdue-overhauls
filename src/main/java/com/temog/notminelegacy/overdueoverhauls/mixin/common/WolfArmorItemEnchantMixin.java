package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.blackgear.vanillabackport.common.level.items.WolfArmorItem;
import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Makes VanillaBackport's {@link WolfArmorItem} enchantable, mirroring
 * vanilla 1.21 behaviour.
 *
 * <p>Targets {@link Item} (the declaring class) rather than {@link WolfArmorItem} so
 * Mixin can resolve these inherited methods without a refmap.  An {@code instanceof}
 * guard limits each injector to wolf armor only.
 *
 * <p>Only applied when VanillaBackport is present (guarded by
 * {@link com.temog.notminelegacy.overdueoverhauls.mixin.OverdueOverhaulsMixinPlugin}).
 * The guard ensures {@link WolfArmorItem} is never referenced when VB is absent.
 */
@Mixin(Item.class)
public abstract class WolfArmorItemEnchantMixin {

    @Inject(method = "isEnchantable", at = @At("HEAD"), cancellable = true)
    private void temog$makeEnchantable(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (!((Object) this instanceof WolfArmorItem)) return;
        if (ArmorEnchantConfig.WOLF_ARMOR_ENCHANTING_ENABLED.get())
            cir.setReturnValue(true);
    }

    @Inject(method = "getEnchantmentValue", at = @At("HEAD"), cancellable = true)
    private void temog$enchantmentValue(CallbackInfoReturnable<Integer> cir) {
        if (!((Object) this instanceof WolfArmorItem)) return;
        if (!ArmorEnchantConfig.WOLF_ARMOR_ENCHANTING_ENABLED.get()) return;
        cir.setReturnValue(ArmorEnchantConfig.WOLF_ARMOR_ENCHANTABILITY.get());
    }
}
