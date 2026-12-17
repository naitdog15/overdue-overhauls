package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;

/**
 * Rebuilds the config-driven "default" physics profile whenever the minecart
 * common config is loaded or reloaded, then drops the cached train params.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class PhysicsConfigSync {

    private static final Logger LOGGER = LogUtils.getLogger();

    private PhysicsConfigSync() {}

    @SubscribeEvent
    public static void onLoading(ModConfigEvent.Loading event) {
        // Initial load happens before any server tick can read the registry.
        if (event.getConfig().getSpec() != MinecartOverhaulConfig.SPEC) return;
        rebuild();
    }

    @SubscribeEvent
    public static void onReloading(ModConfigEvent.Reloading event) {
        if (event.getConfig().getSpec() != MinecartOverhaulConfig.SPEC) return;
        // Reload callbacks can fire on the config file-watcher thread, while the server
        // tick reads/writes the profile registry and the params cache. Hand the rebuild
        // to the server thread so it never races a tick.
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            server.execute(PhysicsConfigSync::rebuild);
        } else {
            rebuild();
        }
    }

    private static void rebuild() {
        try {
            TrainPhysicsRegistry.rebuildDefaultFromConfig();
            TrainPhysicsManager.clearCache();
        } catch (IllegalStateException e) {
            LOGGER.warn("[OO Physics] Could not rebuild default profile from config: {}", e.toString());
        }
    }
}
