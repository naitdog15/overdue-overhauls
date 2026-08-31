package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Sound event registrations for Overdue Overhauls.
 */
public final class OOSounds {

    private OOSounds() {}

    public static final DeferredRegister<SoundEvent> SOUND_EVENTS =
            DeferredRegister.create(ForgeRegistries.SOUND_EVENTS, OverdueOverhauls.MODID);

    /** Minecart braking screech — plays intermittently while brake is held. */
    public static final RegistryObject<SoundEvent> MINECART_BRAKE = reg("minecart.braking");

    private static RegistryObject<SoundEvent> reg(String name) {
        return SOUND_EVENTS.register(name,
                () -> SoundEvent.createVariableRangeEvent(
                        ResourceLocation.fromNamespaceAndPath(OverdueOverhauls.MODID, name)));
    }

    public static void register(IEventBus modEventBus) {
        SOUND_EVENTS.register(modEventBus);
    }
}
