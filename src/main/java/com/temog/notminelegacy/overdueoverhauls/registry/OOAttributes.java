package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;

import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.RangedAttribute;
import net.minecraftforge.event.entity.EntityAttributeModificationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * The {@code overdueoverhauls:scale} attribute -- 1.20.1's stand-in for 1.20.5's
 * {@code generic.scale}. Default 1.0, range 0.0625 to 16.0, synced to clients, and added to every
 * living entity type at registration so no per-mob opt-in is needed.
 */
public final class OOAttributes {

    private OOAttributes() {}

    public static final DeferredRegister<Attribute> ATTRIBUTES =
            DeferredRegister.create(ForgeRegistries.ATTRIBUTES, OverdueOverhauls.MODID);

    public static final RegistryObject<Attribute> SCALE = ATTRIBUTES.register("scale",
            () -> new RangedAttribute("attribute.name.overdueoverhauls.scale", 1.0D, 0.0625D, 16.0D)
                    .setSyncable(true));

    public static void register(IEventBus modEventBus) {
        ATTRIBUTES.register(modEventBus);
        modEventBus.addListener(OOAttributes::onAttributeModification);
    }

    private static void onAttributeModification(EntityAttributeModificationEvent event) {
        event.getTypes().forEach(type -> {
            if (!event.has(type, SCALE.get())) {
                event.add(type, SCALE.get());
            }
        });
    }
}
