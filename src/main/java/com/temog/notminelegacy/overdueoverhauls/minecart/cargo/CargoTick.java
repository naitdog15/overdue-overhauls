package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;

/**
 * The single per-tick server entry for cargo behaviour. Called from {@link OORideableMinecart#tick()} on the server
 * only, for a living, non-removed cart. Each cargo package adds one call here, in this order: intake,
 * precipitation, lava, pending drip, gauge. Cargo carts never move items on their own; only a hopper cart does
 * (see TrainLogistics).
 */
public final class CargoTick {

    private CargoTick() {}

    public static void tick(OORideableMinecart cart) {
        if (!CargoRules.enabled()) return;
        CargoIntake.tick(cart);
        CargoPrecipitation.tick(cart);
        CargoHazards.tick(cart);
        CargoDripstone.tickPending(cart);
        // Later packages add their calls here.
    }
}
