package com.temog.notminelegacy.overdueoverhauls.scale;

/**
 * Duck interface mixed onto {@code net.minecraft.world.entity.Entity} by {@code EntityScaleMixin}, so
 * every entity -- living or not -- carries a render scale and a hitbox scale. Reach it only through
 * {@link OOScale}.
 */
public interface OOScaleAccess {

    /** Visual scale multiplier, 1.0 = unchanged. */
    float oo$getRender();

    /** Hitbox scale multiplier, 1.0 = unchanged. */
    float oo$getHitbox();

    /** Server side: stores both values (persisted + synced) and refreshes the hitbox. */
    void oo$apply(float render, float hitbox);
}
