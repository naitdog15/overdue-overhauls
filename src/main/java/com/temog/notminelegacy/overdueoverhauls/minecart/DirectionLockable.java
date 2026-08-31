package com.temog.notminelegacy.overdueoverhauls.minecart;

/**
 * Implemented by engine carts (Blast Furnace, Furnace) whose travel
 * direction can be permanently locked by a wrench interaction.
 * <p>
 * While locked, {@link DirectionController#updateRegisteredDirection}
 * will not overwrite the registered direction from motion — it stays
 * at whatever the wrench last set until the cart is destroyed.
 */
public interface DirectionLockable {

    boolean isDirectionLocked();

    void setDirectionLocked(boolean locked);
}
