package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.HorseArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Prevents removal of horse armor with Curse of Binding from container slots.
 *
 * <p>{@link net.minecraft.world.inventory.HorseInventoryMenu} creates the armor
 * slot as an anonymous {@link Slot} subclass whose {@code mayPickup(Player)}
 * always returns {@code true}.  Vanilla's {@code ArmorSlot} in the player
 * inventory overrides this method to block removal of bound items; horse armor
 * slots have no such guard.
 *
 * <p>This mixin injects into the base {@code Slot.mayPickup} and blocks removal
 * whenever the slot holds a {@link HorseArmorItem} with Curse of Binding.
 * Creative-mode players bypass the restriction, matching vanilla behavior.
 */
@Mixin(Slot.class)
public abstract class SlotCurseBindingMixin {

    @Inject(method = "mayPickup", at = @At("HEAD"), cancellable = true)
    private void temog$blockBoundHorseArmorRemoval(Player player,
            CallbackInfoReturnable<Boolean> cir) {
        if (player.isCreative()) return;

        ItemStack item = ((Slot) (Object) this).getItem();
        if (item.isEmpty()) return;
        if (!(item.getItem() instanceof HorseArmorItem)) return;
        if (!EnchantmentHelper.hasBindingCurse(item)) return;

        cir.setReturnValue(false);
    }
}
