package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartShakeState;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainLinkCache;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Clears client-side minecart state (link cache, shake, HUD) on disconnect,
 * join, respawn / dimension change, and drops a cart's links when it leaves
 * the client level, so no ghost chains survive.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class MinecartClientLifecycle {

    private MinecartClientLifecycle() {}

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clearAll();
    }

    @SubscribeEvent
    public static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        clearAll();
    }

    /** Fires when the local player is replaced (respawn, dimension change). */
    @SubscribeEvent
    public static void onClone(ClientPlayerNetworkEvent.Clone event) {
        clearAll();
    }

    @SubscribeEvent
    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (!event.getLevel().isClientSide()) return;
        if (!(event.getEntity() instanceof AbstractMinecart cart)) return;
        TrainLinkCache.removeEntity(cart.getId());
        TrainPlayback.remove(cart.getId());
        CartPoseSmoother.remove(cart.getId());
    }

    /**
     * Advances the train playback clock once per client tick, after every entity has ticked. A new level (dimension change,
     * new world) clears the playback in {@link #onClone} / {@link #onLoggingIn}, at the moment the player is replaced: clearing
     * here, at the end of the tick, would also wipe keyframes that arrived in the same batch as the respawn packet.
     */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.isPaused()) return;
        TrainPlayback.clientTick(MinecartOverhaulConfig.RENDER_DELAY_TICKS.get());
    }

    private static void clearAll() {
        TrainPlayback.clear();
        CartPoseSmoother.clear();
        TrainLinkCache.clear();
        MinecartShakeState.clear();
        ClientHudState.clear();
    }
}
