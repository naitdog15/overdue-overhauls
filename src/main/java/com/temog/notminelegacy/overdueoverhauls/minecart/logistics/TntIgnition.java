package com.temog.notminelegacy.overdueoverhauls.minecart.logistics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOHopperMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOTNTMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * A fire charge or flint and steel in a hopper cart primes an unprimed TNT cart coupled directly
 * behind it (by the hopper's travel vector), once that TNT cart has been its neighbour for {@link #GRACE_TICKS}.
 */
public final class TntIgnition {

    private TntIgnition() {}

    /** Ticks a neighbour set must stay unchanged before priming is allowed (3 s). */
    static final long GRACE_TICKS = 60L;

    public static boolean isIgniter(ItemStack stack) {
        return stack.is(Items.FIRE_CHARGE) || stack.is(Items.FLINT_AND_STEEL);
    }

    /**
     * Tries to prime {@code tnt} with the igniter in {@code h}'s {@code slot}. Consumes the igniter
     * only after the cart is confirmed primed. Never moves the item.
     *
     * @return true when the cart was primed (this counts as the attempt's push)
     */
    static boolean tryPrime(OOHopperMinecart h, int slot, OOTNTMinecart tnt, long now) {
        if (!MinecartOverhaulConfig.LOGISTICS_TNT_PRIMING.get()) return false;
        ItemStack stack = h.getItem(slot);
        if (stack.isEmpty() || !isIgniter(stack)) return false;
        if (tnt.isPrimed() || !tnt.isAlive() || tnt.isRemoved()) return false;
        if (now - h.getNeighboursStableSince() < GRACE_TICKS) return false;

        tnt.activateMinecart(tnt.getBlockX(), tnt.getBlockY(), tnt.getBlockZ(), true);
        if (!tnt.isPrimed()) return false;

        if (stack.is(Items.FIRE_CHARGE)) {
            h.removeItem(slot, 1);
        } else {
            if (stack.hurt(1, h.level().getRandom(), null)) {
                stack.shrink(1);
            }
            h.setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
            h.setChanged();
        }
        return true;
    }
}
