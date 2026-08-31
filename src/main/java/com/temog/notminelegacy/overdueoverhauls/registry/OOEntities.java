package com.temog.notminelegacy.overdueoverhauls.registry;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartItem;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOChestMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOCommandBlockMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOHopperMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOSpawnerMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOTNTMinecart;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.minecraft.world.entity.vehicle.MinecartCommandBlock;
import net.minecraft.world.entity.vehicle.MinecartHopper;
import net.minecraft.world.entity.vehicle.MinecartSpawner;
import net.minecraft.world.entity.vehicle.MinecartTNT;
import net.minecraft.world.item.Item;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

/**
 * Entity type registrations for Overdue Overhauls.
 */
public final class OOEntities {

    private OOEntities() {}

    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, OverdueOverhauls.MODID);

    // Also register the spawn item here for convenience
    public static final DeferredRegister<Item> ENTITY_ITEMS =
            DeferredRegister.create(ForgeRegistries.ITEMS, OverdueOverhauls.MODID);

    // ─── OO Rideable Minecart (replaces vanilla Minecart) ──────────────

    public static final RegistryObject<EntityType<OORideableMinecart>> OO_RIDEABLE_MINECART =
            ENTITY_TYPES.register("rideable_minecart", () ->
                    EntityType.Builder.<OORideableMinecart>of(OORideableMinecart::new, net.minecraft.world.entity.MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:rideable_minecart")
            );

    // ─── Blast Furnace Minecart ────────────────────────────────────────

    public static final RegistryObject<EntityType<BlastFurnaceMinecartEntity>> BLAST_FURNACE_MINECART =
            ENTITY_TYPES.register("blast_furnace_minecart", () ->
                    EntityType.Builder.<BlastFurnaceMinecartEntity>of(BlastFurnaceMinecartEntity::new, MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:blast_furnace_minecart")
            );

    public static final RegistryObject<Item> BLAST_FURNACE_MINECART_ITEM =
            ENTITY_ITEMS.register("blast_furnace_minecart", () ->
                    new BlastFurnaceMinecartItem(new Item.Properties().stacksTo(1))
            );

    // ─── OO Chest Minecart (replaces vanilla MinecartChest) ────────────

    public static final RegistryObject<EntityType<OOChestMinecart>> OO_CHEST_MINECART =
            ENTITY_TYPES.register("chest_minecart", () ->
                    EntityType.Builder.<OOChestMinecart>of(OOChestMinecart::new, MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:chest_minecart")
            );

    // ─── OO Hopper Minecart (replaces vanilla MinecartHopper) ──────────

    public static final RegistryObject<EntityType<OOHopperMinecart>> OO_HOPPER_MINECART =
            ENTITY_TYPES.register("hopper_minecart", () ->
                    EntityType.Builder.<OOHopperMinecart>of(OOHopperMinecart::new, MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:hopper_minecart")
            );

    // ─── OO TNT Minecart (replaces vanilla MinecartTNT) ────────────────

    public static final RegistryObject<EntityType<OOTNTMinecart>> OO_TNT_MINECART =
            ENTITY_TYPES.register("tnt_minecart", () ->
                    EntityType.Builder.<OOTNTMinecart>of(OOTNTMinecart::new, MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:tnt_minecart")
            );

    // ─── OO Command Block Minecart (replaces vanilla MinecartCommandBlock)

    public static final RegistryObject<EntityType<OOCommandBlockMinecart>> OO_COMMAND_BLOCK_MINECART =
            ENTITY_TYPES.register("command_block_minecart", () ->
                    EntityType.Builder.<OOCommandBlockMinecart>of(OOCommandBlockMinecart::new, MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:command_block_minecart")
            );

    // ─── OO Spawner Minecart (replaces vanilla MinecartSpawner) ────────

    public static final RegistryObject<EntityType<OOSpawnerMinecart>> OO_SPAWNER_MINECART =
            ENTITY_TYPES.register("spawner_minecart", () ->
                    EntityType.Builder.<OOSpawnerMinecart>of(OOSpawnerMinecart::new, MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:spawner_minecart")
            );

    // ─── OO Furnace Minecart (replaces vanilla MinecartFurnace) ────────

    public static final RegistryObject<EntityType<OOFurnaceMinecart>> OO_FURNACE_MINECART =
            ENTITY_TYPES.register("furnace_minecart", () ->
                    EntityType.Builder.<OOFurnaceMinecart>of(OOFurnaceMinecart::new, MobCategory.MISC)
                            .sized(0.98F, 0.7F)
                            .clientTrackingRange(8)
                            .updateInterval(3)
                            .setShouldReceiveVelocityUpdates(true)
                            .build("overdueoverhauls:furnace_minecart")
            );

    // ────────────────────────────────────────────────────────────────────

    public static void register(IEventBus bus) {
        ENTITY_TYPES.register(bus);
        ENTITY_ITEMS.register(bus);
    }
}
