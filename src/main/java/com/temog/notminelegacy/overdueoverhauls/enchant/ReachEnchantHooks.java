package com.temog.notminelegacy.overdueoverhauls.enchant;

import com.mojang.logging.LogUtils;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;
import net.minecraftforge.registries.ForgeRegistries;

import org.slf4j.Logger;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

/**
 * Extension points for {@link ReachEnchantment}, fed by Forge InterModComms so that no other
 * module ever imports this class and this module never imports theirs (cross-mod bridges live in
 * buildingbridges; OO stays ignorant of the mods they bridge). Two methods are understood, both
 * addressed to {@code overdueoverhauls} and sent during {@code InterModEnqueueEvent}:
 *
 * <ul>
 *   <li>{@value #IMC_EXTRA_TARGET} — payload a {@code Predicate<Item>}. Items it accepts may
 *       carry Reach in addition to the tools the enchantment's own category allows. Sourcing only
 *       (table, anvil, books); what Reach then does on that item is the sender's business.</li>
 *   <li>{@value #IMC_EXCLUSIVE_ENCHANT} — payload a {@code ResourceLocation}. That enchantment
 *       cannot share a stack with Reach.</li>
 * </ul>
 *
 * <p>Nothing here is read until gameplay, so an empty hook set (no bridge installed) leaves Reach
 * exactly the tool-only enchantment it is on its own.
 */
public final class ReachEnchantHooks {

    public static final String IMC_EXTRA_TARGET = "reach_extra_target";
    public static final String IMC_EXCLUSIVE_ENCHANT = "reach_exclusive_enchant";

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final List<Predicate<Item>> EXTRA_TARGETS = new CopyOnWriteArrayList<>();
    private static final Set<ResourceLocation> EXCLUSIVE = ConcurrentHashMap.newKeySet();

    private ReachEnchantHooks() {}

    /** Registered on the mod event bus in {@code OverdueOverhauls}. */
    @SuppressWarnings("unchecked")
    public static void onInterModProcess(InterModProcessEvent event) {
        event.getIMCStream(IMC_EXTRA_TARGET::equals).forEach(message -> {
            Object payload = message.messageSupplier().get();
            if (payload instanceof Predicate<?> predicate) {
                EXTRA_TARGETS.add((Predicate<Item>) predicate);
                LOGGER.debug("[OverdueOverhauls] Reach extra target accepted from {}", message.senderModId());
            } else {
                LOGGER.warn("[OverdueOverhauls] Ignoring {} from {}: payload is not a Predicate",
                        IMC_EXTRA_TARGET, message.senderModId());
            }
        });
        event.getIMCStream(IMC_EXCLUSIVE_ENCHANT::equals).forEach(message -> {
            Object payload = message.messageSupplier().get();
            if (payload instanceof ResourceLocation id) {
                EXCLUSIVE.add(id);
                LOGGER.debug("[OverdueOverhauls] Reach now excludes {} (from {})", id, message.senderModId());
            } else {
                LOGGER.warn("[OverdueOverhauls] Ignoring {} from {}: payload is not a ResourceLocation",
                        IMC_EXCLUSIVE_ENCHANT, message.senderModId());
            }
        });
    }

    /** True when a sender has declared {@code item} a valid Reach target beyond the tool category. */
    public static boolean isExtraTarget(Item item) {
        for (Predicate<Item> target : EXTRA_TARGETS) {
            if (target.test(item)) return true;
        }
        return false;
    }

    /** True when {@code other} was declared unable to share a stack with Reach. */
    public static boolean isExclusive(Enchantment other) {
        if (EXCLUSIVE.isEmpty()) return false;
        ResourceLocation id = ForgeRegistries.ENCHANTMENTS.getKey(other);
        return id != null && EXCLUSIVE.contains(id);
    }
}
