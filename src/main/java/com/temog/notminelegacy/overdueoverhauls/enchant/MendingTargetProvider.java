package com.temog.notminelegacy.overdueoverhauls.enchant;

import net.minecraft.world.entity.player.Player;

import java.util.function.Consumer;

/**
 * Stateless extension point for optional modules which own additional Mending equipment.
 *
 * <p>Implementations are retained for the lifetime of the game process and must never capture a
 * player, level, server, entity, or world-scoped cache. The supplied player is valid only during
 * this call, and emitted {@link MendingTarget}s are discarded after the current pickup.
 */
@FunctionalInterface
public interface MendingTargetProvider {

    void collectTargets(Player player, Consumer<MendingTarget> targetSink);
}
