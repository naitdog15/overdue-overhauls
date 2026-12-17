package com.temog.notminelegacy.overdueoverhauls.minecart.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOChestMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOCommandBlockMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOHopperMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOSpawnerMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOTNTMinecart;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.minecraft.world.entity.vehicle.MinecartCommandBlock;
import net.minecraft.world.entity.vehicle.MinecartHopper;
import net.minecraft.world.entity.vehicle.MinecartFurnace;
import net.minecraft.world.entity.vehicle.MinecartSpawner;
import net.minecraft.world.entity.vehicle.MinecartTNT;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Intercepts vanilla minecart entities joining the world and replaces
 * them with the appropriate OO equivalent that has uncapped speed.
 * <p>
 * This fires for:
 * <ul>
 *   <li>Players placing any vanilla minecart item</li>
 *   <li>Vanilla minecarts loaded from saved chunks</li>
 *   <li>Commands or other mods that spawn vanilla minecarts</li>
 * </ul>
 * Already-converted carts (instanceof OO types) are ignored.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MinecartReplacementHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger("OO_Replace");

    /**
     * {@code true} while a server-side {@link EntityJoinLevelEvent} is being
     * dispatched (set at HIGHEST priority, cleared at LOWEST). Adding an entity
     * to the level from inside that dispatch is unsafe, so
     * {@link #ensureOOMinecart} queues instead of spawning immediately.
     */
    private static boolean inJoinDispatch = false;

    private MinecartReplacementHandler() {}

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void onEntityJoinLevelEnd(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        inJoinDispatch = false;
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        inJoinDispatch = true;
        if (!(event.getEntity() instanceof AbstractMinecart vanilla)) return;

        AbstractMinecart oo = createReplacement(vanilla);
        if (oo == null) return;

        // Cancel the vanilla entity from joining
        event.setCanceled(true);

        // Copy entity state: position, motion, rotation, NBT (health, links, etc.)
        CompoundTag tag = new CompoundTag();
        vanilla.saveWithoutId(tag);
        tag.remove("id");
        oo.load(tag);

        oo.setPos(vanilla.position());
        oo.setDeltaMovement(vanilla.getDeltaMovement());
        oo.setYRot(vanilla.getYRot());
        oo.setXRot(vanilla.getXRot());

        // Spawn on next tick to avoid concurrent modification issues
        if (event.getLevel() instanceof ServerLevel sl) {
            // Riders would be orphaned when the join is cancelled; carry them over like the ensure path.
            List<Entity> passengers = new ArrayList<>(vanilla.getPassengers());
            vanilla.ejectPassengers();
            enqueueReplacementSpawn(sl, vanilla, oo, "join", passengers);
        }
    }

    /**
     * Returns {@code true} if the cart is one of OO's custom minecart entities.
     */
    public static boolean isOOMinecart(AbstractMinecart cart) {
        return cart instanceof OORideableMinecart
                || cart instanceof OOChestMinecart
                || cart instanceof OOHopperMinecart
                || cart instanceof OOTNTMinecart
                || cart instanceof OOCommandBlockMinecart
                || cart instanceof OOSpawnerMinecart
                || cart instanceof OOFurnaceMinecart;
    }

    /**
     * Returns {@code true} if the cart is a vanilla minecart variant that
     * should be converted to the OO equivalent.
     */
    public static boolean isReplaceableVanillaMinecart(AbstractMinecart cart) {
        if (isOOMinecart(cart)) return false;

        if (cart.getType() == EntityType.MINECART && cart instanceof Minecart) return true;
        if (cart.getType() == EntityType.CHEST_MINECART && cart instanceof MinecartChest) return true;
        if (cart.getType() == EntityType.HOPPER_MINECART && cart instanceof MinecartHopper) return true;
        if (cart.getType() == EntityType.TNT_MINECART && cart instanceof MinecartTNT) return true;
        if (cart.getType() == EntityType.COMMAND_BLOCK_MINECART && cart instanceof MinecartCommandBlock) return true;
        if (cart.getType() == EntityType.SPAWNER_MINECART && cart instanceof MinecartSpawner) return true;
        if (cart.getType() == EntityType.FURNACE_MINECART && cart instanceof MinecartFurnace) return true;

        return false;
    }

    /**
     * Ensures a minecart is OO-owned on the server.
     * <p>
     * If {@code cart} is already OO this returns {@code true} and does nothing.
     * If it is a supported vanilla cart, the replacement is added immediately
     * (or queued when called from within an {@link EntityJoinLevelEvent}) and
     * this returns {@code true}. Passengers are re-mounted on the replacement.
     * Returns {@code false} for unsupported/non-server cases.
     */
    public static boolean ensureOOMinecart(AbstractMinecart cart) {
        if (isOOMinecart(cart)) return true;
        if (!(cart.level() instanceof ServerLevel sl)) return false;

        AbstractMinecart oo = createReplacement(cart);
        if (oo == null) return false;

        CompoundTag tag = new CompoundTag();
        cart.saveWithoutId(tag);
        tag.remove("id");
        oo.load(tag);

        oo.setPos(cart.position());
        oo.setDeltaMovement(cart.getDeltaMovement());
        oo.setYRot(cart.getYRot());
        oo.setXRot(cart.getXRot());

        // discard() dismounts every rider; remember them so they can be re-mounted.
        List<Entity> passengers = new ArrayList<>(cart.getPassengers());

        // The vanilla container cart drops its contents when discarded; the replacement now owns the copy.
        if (cart instanceof Container container) container.clearContent();
        cart.discard();
        if (inJoinDispatch) {
            enqueueReplacementSpawn(sl, cart, oo, "ensure", passengers);
        } else {
            spawnReplacement(sl, cart, oo, "ensure", passengers);
        }
        return true;
    }

    private static void enqueueReplacementSpawn(ServerLevel level,
                                                AbstractMinecart original,
                                                AbstractMinecart replacement,
                                                String reason,
                                                List<Entity> passengers) {
        level.getServer().execute(() -> spawnReplacement(level, original, replacement, reason, passengers));
    }

    /**
     * Adds the replacement to the level. If the add is refused, nothing is
     * lost: the cart's drop item and any container contents are spawned at
     * its position instead. Links survive the gap because {@code load(tag)}
     * keeps the UUID and the train code retains unresolved links.
     */
    private static void spawnReplacement(ServerLevel level,
                                         AbstractMinecart original,
                                         AbstractMinecart replacement,
                                         String reason,
                                         List<Entity> passengers) {
        boolean added = level.addFreshEntity(replacement);
        if (!added) {
            // A replacement delivered twice: the equivalent cart is already in the world,
            // so nothing is lost. Never matches the stale original (same UUID, not alive/OO).
            Entity existing = level.getEntity(replacement.getUUID());
            if (existing != null && existing != original && existing.isAlive()
                    && existing instanceof AbstractMinecart am && isOOMinecart(am)
                    && existing.getType() == replacement.getType()) {
                LOGGER.warn("[OO] Replacement {} (uuid {}) was refused but an equivalent cart is already admitted [{}]; nothing dropped",
                        replacement.getType().toShortString(), replacement.getUUID(), reason);
                return;
            }
            LOGGER.warn("[OO] Failed to add replacement {} (uuid {}) at ({}, {}, {}) [{}]; dropping its item and contents",
                    replacement.getType().toShortString(),
                    replacement.getUUID(),
                    String.format("%.1f", replacement.getX()),
                    String.format("%.1f", replacement.getY()),
                    String.format("%.1f", replacement.getZ()),
                    reason);
            dropReplacementLoot(level, replacement);
            return;
        }

        for (Entity passenger : passengers) {
            if (passenger.isAlive() && !passenger.isPassenger()) {
                passenger.startRiding(replacement, true);
            }
        }

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[OO] Replaced vanilla {} at ({}, {}, {}) [{}]",
                    original.getType().toShortString(),
                    String.format("%.1f", replacement.getX()),
                    String.format("%.1f", replacement.getY()),
                    String.format("%.1f", replacement.getZ()),
                    reason);
        }
    }

    /** Spawns the cart's item form and container contents so a failed spawn loses nothing. */
    public static void dropReplacementLoot(ServerLevel level, AbstractMinecart replacement) {
        ItemStack stack = replacement.getPickResult();
        if (stack != null && !stack.isEmpty()) {
            if (replacement.hasCustomName()) {
                stack.setHoverName(replacement.getCustomName());
            }
            replacement.spawnAtLocation(stack);
        }
        if (replacement instanceof Container container) {
            Containers.dropContents(level, replacement.blockPosition(), container);
        }
        if (replacement instanceof OOFurnaceMinecart f) {
            f.flushPendingRefund();
            f.releaseStoredXp();
        }
    }

    /**
     * Creates the OO replacement for a vanilla minecart, or {@code null}
     * if the cart is already an OO type or not a recognized vanilla type.
     */
    @Nullable
    private static AbstractMinecart createReplacement(AbstractMinecart vanilla) {
        var level = vanilla.level();

        // Rideable
        if (vanilla.getType() == EntityType.MINECART
                && !(vanilla instanceof OORideableMinecart)) {
            return new OORideableMinecart(OOEntities.OO_RIDEABLE_MINECART.get(), level);
        }
        // Chest
        if (vanilla.getType() == EntityType.CHEST_MINECART
                && !(vanilla instanceof OOChestMinecart)) {
            return new OOChestMinecart(OOEntities.OO_CHEST_MINECART.get(), level);
        }
        // Hopper
        if (vanilla.getType() == EntityType.HOPPER_MINECART
                && !(vanilla instanceof OOHopperMinecart)) {
            return new OOHopperMinecart(OOEntities.OO_HOPPER_MINECART.get(), level);
        }
        // TNT
        if (vanilla.getType() == EntityType.TNT_MINECART
                && !(vanilla instanceof OOTNTMinecart)) {
            return new OOTNTMinecart(OOEntities.OO_TNT_MINECART.get(), level);
        }
        // Command Block
        if (vanilla.getType() == EntityType.COMMAND_BLOCK_MINECART
                && !(vanilla instanceof OOCommandBlockMinecart)) {
            return new OOCommandBlockMinecart(OOEntities.OO_COMMAND_BLOCK_MINECART.get(), level);
        }
        // Spawner
        if (vanilla.getType() == EntityType.SPAWNER_MINECART
                && !(vanilla instanceof OOSpawnerMinecart)) {
            return new OOSpawnerMinecart(OOEntities.OO_SPAWNER_MINECART.get(), level);
        }
        // Furnace
        if (vanilla.getType() == EntityType.FURNACE_MINECART
                && !(vanilla instanceof OOFurnaceMinecart)) {
            return new OOFurnaceMinecart(OOEntities.OO_FURNACE_MINECART.get(), level);
        }
        return null;
    }
}
