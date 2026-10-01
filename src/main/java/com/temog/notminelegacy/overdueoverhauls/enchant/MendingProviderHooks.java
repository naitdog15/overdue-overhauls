package com.temog.notminelegacy.overdueoverhauls.enchant;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.config.ArmorEnchantConfig;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.event.lifecycle.InterModProcessEvent;

import org.slf4j.Logger;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/**
 * Lets another mod add pet armor to OO's Mending pass over InterModComms, with no class dependency in
 * either direction -- the same arrangement {@link ReachEnchantHooks} uses for Reach.
 *
 * <p><b>Contract.</b> Send IMC method {@link #IMC_PROVIDER} to {@code overdueoverhauls} with a
 * supplier of a {@link Map.Entry} whose key is the provider's namespaced id (a {@code String}, e.g.
 * {@code "buildingbridges:shiba_armor"}) and whose value is a
 * {@code BiConsumer<Map.Entry<Player, Double>, BiConsumer<ItemStack, BiConsumer<Integer, Integer>>>}:
 * <ul>
 *   <li>first argument: an entry of the player collecting the XP and the search radius in force (OO's
 *       own {@code wolf_armor.mendingSearchRadius}, so every pet-armor provider shares one knob);</li>
 *   <li>second argument: a sink the provider calls once per damaged piece of armor, with the stack and
 *       a callback taking {@code (oldDamage, newDamage)} that runs after that stack is repaired (use
 *       it to refresh any synced render state; pass a no-op if there is none).</li>
 * </ul>
 * Only JDK and vanilla types appear in the payload, which is what keeps both modules free of each
 * other's classes. The provider is retained for the process lifetime, so it must not capture a
 * player, level, server or entity. It is reached through the same gates as every other provider:
 * only while OO's Mending pass is already running for a player with equipped Mending.
 *
 * <p>Messages are read once at {@code InterModProcessEvent}; anything malformed is logged and
 * ignored, never thrown.
 */
public final class MendingProviderHooks {

    public static final String IMC_PROVIDER = "mending_target_provider";

    private static final Logger LOGGER = LogUtils.getLogger();

    private MendingProviderHooks() {}

    /** Registered on the mod event bus in {@code OverdueOverhauls}. */
    public static void onInterModProcess(InterModProcessEvent event) {
        event.getIMCStream(IMC_PROVIDER::equals).forEach(message -> {
            try {
                accept(message.messageSupplier().get(), message.senderModId());
            } catch (RuntimeException e) {
                LOGGER.warn("[OverdueOverhauls] Ignoring {} from {}: {}", IMC_PROVIDER, message.senderModId(), e.toString());
            }
        });
    }

    @SuppressWarnings("unchecked")
    private static void accept(Object payload, String sender) {
        if (!(payload instanceof Map.Entry<?, ?> entry)
                || !(entry.getKey() instanceof String id)
                || !(entry.getValue() instanceof BiConsumer<?, ?> raw)) {
            LOGGER.warn("[OverdueOverhauls] Ignoring {} from {}: payload is not (String id, BiConsumer provider)",
                    IMC_PROVIDER, sender);
            return;
        }
        BiConsumer<Map.Entry<Player, Double>, BiConsumer<ItemStack, BiConsumer<Integer, Integer>>> provider =
                (BiConsumer<Map.Entry<Player, Double>, BiConsumer<ItemStack, BiConsumer<Integer, Integer>>>) raw;

        // A foreign provider runs on the XP-pickup path, so nothing it does may escape: a wrongly typed
        // provider (generics are erased, the instanceof above cannot see them), a null stack, or a
        // throwing repair callback is logged once per provider and skipped, and the pickup carries on.
        AtomicBoolean warned = new AtomicBoolean();
        MendingDistributor.registerTargetProvider(id, (player, targetSink) -> {
            try {
                provider.accept(
                        Map.entry(player, ArmorEnchantConfig.WOLF_MENDING_SEARCH_RADIUS.get()),
                        (stack, afterRepair) -> {
                            if (stack == null) {
                                return;
                            }
                            targetSink.accept(new MendingTarget(stack, (oldDamage, newDamage) -> {
                                try {
                                    if (afterRepair != null) {
                                        afterRepair.accept(oldDamage, newDamage);
                                    }
                                } catch (RuntimeException e) {
                                    warnOnce(warned, id, sender, e);
                                }
                            }));
                        });
            } catch (RuntimeException e) {
                warnOnce(warned, id, sender, e);
            }
        });
        LOGGER.debug("[OverdueOverhauls] Mending provider {} accepted from {}", id, sender);
    }

    private static void warnOnce(AtomicBoolean warned, String id, String sender, RuntimeException e) {
        if (warned.compareAndSet(false, true)) {
            LOGGER.warn("[OverdueOverhauls] Mending provider {} from {} failed and is being skipped when it does ({}); "
                    + "further failures from it are not logged", id, sender, e.toString());
        }
    }
}
