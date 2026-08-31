package com.temog.notminelegacy.overdueoverhauls.enchant;

import net.minecraft.world.item.ItemStack;

import java.util.Objects;

/**
 * One stack participating in Overdue Overhauls' Mending distribution, together with the
 * owner-specific work that must happen after its durability changes.
 *
 * <p>The callback is deliberately richer than returning a bare {@link ItemStack}. Some equipment
 * owners keep separate synced render state which vanilla does not refresh for durability-only
 * changes. Providers can update that state without leaking their entity type into this module.
 * Targets live only for one pickup pass; a callback may therefore capture that pass's owner even
 * though the statically registered provider itself must be stateless.
 */
public record MendingTarget(ItemStack stack, DamageChangeCallback afterRepair) {

    private static final DamageChangeCallback NO_OP = (oldDamage, newDamage) -> {};

    public MendingTarget {
        Objects.requireNonNull(stack, "stack");
        Objects.requireNonNull(afterRepair, "afterRepair");
    }

    /** Creates a target whose owner has no secondary repair state to synchronize. */
    public static MendingTarget of(ItemStack stack) {
        return new MendingTarget(stack, NO_OP);
    }

    @FunctionalInterface
    public interface DamageChangeCallback {
        void afterRepair(int oldDamage, int newDamage);
    }
}
