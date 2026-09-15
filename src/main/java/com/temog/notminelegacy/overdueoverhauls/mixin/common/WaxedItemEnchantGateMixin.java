package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.temog.notminelegacy.overdueoverhauls.events.WaxedItemHandler;

import net.minecraft.world.item.ItemStack;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Blocks the enchanting table from offering enchantments on a waxed item.
 *
 * <p>Targets {@link ItemStack#isEnchantable()} — the same check
 * {@code EnchantmentMenu.slotsChanged} uses to decide whether to generate any
 * enchantment options at all — rather than {@code Item#isEnchantable(ItemStack)}.
 * {@link HorseArmorItemEnchantMixin} and {@link WolfArmorItemEnchantMixin} both
 * inject at the HEAD of that Item-level method with {@code cancellable = true};
 * a cancelling HEAD injector skips every injector woven after it at the same
 * point, so a third competing injector there would race with those two.
 * Sitting one level up on {@link ItemStack} avoids the race entirely — waxed
 * always wins, regardless of what the item-level mixins decide underneath.
 */
@Mixin(ItemStack.class)
public abstract class WaxedItemEnchantGateMixin {

    @Inject(method = "isEnchantable", at = @At("HEAD"), cancellable = true)
    private void temog$blockWaxedEnchant(CallbackInfoReturnable<Boolean> cir) {
        if (WaxedItemHandler.isWaxed((ItemStack) (Object) this)) {
            cir.setReturnValue(false);
        }
    }
}
