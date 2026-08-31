package com.temog.notminelegacy.overdueoverhauls.horse;

import net.minecraft.world.SimpleContainer;

import javax.annotation.Nullable;

/**
 * State exposed by {@code ChestedHorseContainerMixin} (mixed into vanilla
 * {@code AbstractChestedHorse}) to the rest of Building Bridges / OverdueOverhauls:
 * which kind of container a donkey/mule is currently wearing, and — for a shulker
 * box — its own independent inventory.
 *
 * <p>{@link #CONTAINER_NONE} covers both "no chest" and "a normal/variant wooden
 * chest", which are already distinguished by vanilla's own {@code hasChest()};
 * this only needs to add the two container kinds vanilla has no concept of.
 */
public interface ChestedHorseContainerAccess {

    int CONTAINER_NONE = 0;
    int CONTAINER_ENDER_CHEST = 1;
    int CONTAINER_SHULKER_BOX = 2;

    int overdueoverhauls$getContainerType();

    void overdueoverhauls$setContainerType(int type);

    /** -1 for the undyed shulker box, else {@code DyeColor#getId()}. */
    int overdueoverhauls$getShulkerColor();

    void overdueoverhauls$setShulkerColor(int color);

    /** Null until a shulker box is equipped (or after it's removed/swapped away). */
    @Nullable
    SimpleContainer overdueoverhauls$getShulkerInventory();

    /** Lazily creates the 27-slot shulker inventory if it doesn't exist yet. */
    SimpleContainer overdueoverhauls$getOrCreateShulkerInventory();

    void overdueoverhauls$clearShulkerInventory();
}
