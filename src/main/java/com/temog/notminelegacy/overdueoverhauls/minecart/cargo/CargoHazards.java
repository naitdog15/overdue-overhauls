package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * A lava hold hurts what rides in it, as a lava cauldron hurts what stands in it. Vanilla's own
 * {@link Entity#lavaHurt()} does the work every tick (it sets fire and damages, throttled by the entity's hurt
 * cooldown, and fire-immune mobs and fire resistance are unaffected by vanilla's own checks).
 */
public final class CargoHazards {

    private CargoHazards() {}

    private static boolean lavaDamageOn() {
        try {
            return MinecartOverhaulConfig.CARGO_LAVA_DAMAGE.get();
        } catch (IllegalStateException notLoaded) {
            return true;
        }
    }

    /** Server tick. */
    public static void tick(OORideableMinecart cart) {
        if (cart.level().isClientSide || !CargoRules.enabled() || !lavaDamageOn()) return;
        if (cart.getCargo().kind() != CargoKind.LAVA) return;
        for (Entity passenger : cart.getPassengers()) {
            if (passenger instanceof LivingEntity living && living.isAlive()) living.lavaHurt();
        }
    }
}
