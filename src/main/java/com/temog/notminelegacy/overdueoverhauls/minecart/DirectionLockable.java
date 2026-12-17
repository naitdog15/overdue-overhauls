package com.temog.notminelegacy.overdueoverhauls.minecart;

/**
 * Implemented by engine carts (Blast Furnace, Furnace) whose travel
 * direction can be locked by a wrench interaction.
 * <p>
 * The lock lasts until it is removed with sneak + wrench or the cart is
 * destroyed. The lock prevents reversal, not turning: while locked,
 * {@link DirectionController#updateRegisteredDirection} still follows the
 * cart's motion around curves, but refuses a change to exactly the opposite
 * of the registered direction, and {@link DirectionController#getStartDirection}
 * always starts the cart in its registered direction.
 */
public interface DirectionLockable {

    boolean isDirectionLocked();

    void setDirectionLocked(boolean locked);
}
