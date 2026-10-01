package com.temog.notminelegacy.overdueoverhauls.scale;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * A server player is replaced by a fresh entity on death-respawn and on dimension change, and vanilla
 * copies only its persisted game state across -- not the top-level Forge persistent data the entity
 * scale lives in. Without this, {@code /scale} on a player would silently reset the next time they
 * changed dimension. The scale deliberately survives death too: it is an admin-applied appearance,
 * not game progress, so it behaves like a persisted attribute rather than a status effect.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ScalePlayerEvents {

    private ScalePlayerEvents() {}

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        Player original = event.getOriginal();
        Player clone = event.getEntity();
        if (clone.level().isClientSide) {
            return;
        }
        CompoundTag stored = original.getPersistentData().getCompound(OOScale.NBT_KEY);
        float render = stored.contains(OOScale.NBT_RENDER) ? OOScale.clamp(stored.getFloat(OOScale.NBT_RENDER)) : 1.0F;
        float hitbox = stored.contains(OOScale.NBT_HITBOX) ? OOScale.clamp(stored.getFloat(OOScale.NBT_HITBOX)) : 1.0F;
        if (render != 1.0F || hitbox != 1.0F) {
            OOScale.set(clone, render, hitbox);
        }
    }
}
