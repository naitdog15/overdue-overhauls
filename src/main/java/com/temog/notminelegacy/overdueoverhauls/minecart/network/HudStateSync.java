package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TensionFeedback;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainWatcher;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainTension;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.events.MinecartReplacementHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.SpeedLimitService;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityMountEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side sender of {@link MinecartNetwork.HudStatePacket}: the authoritative speed cap,
 * crash threshold, boost / brake-hold flags and engine fuel for the minecart a player rides.
 * <p>
 * Runs every {@value #CHECK_INTERVAL} ticks and only sends when the values changed since the
 * last packet to that player, or as a keep-alive every {@value #KEEPALIVE_INTERVAL} ticks.
 * A player who mounts a served cart is sent its state on the next server tick instead of
 * waiting for the next poll.
 * Common-side class: never references client classes.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class HudStateSync {

    private static final int CHECK_INTERVAL = 5;
    private static final int KEEPALIVE_INTERVAL = 40;

    private record Snapshot(float capBps, float crashBps, boolean boosted, boolean brakeHold,
                            float engineFuelFrac, boolean hasTension, float vHoldBps, byte limitKind, float maxStrain) {}

    private static final class Sent {
        final int cartId;
        final Snapshot snapshot;
        final int tick;

        Sent(int cartId, Snapshot snapshot, int tick) {
            this.cartId = cartId;
            this.snapshot = snapshot;
            this.tick = tick;
        }
    }

    /** Last state sent to each player (server thread only). */
    private static final Map<UUID, Sent> LAST_SENT = new HashMap<>();

    /** Players who just mounted a served cart and get an immediate send (server thread only). */
    private static final Set<UUID> PENDING_MOUNT = new HashSet<>();

    private HudStateSync() {}

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        int tick = server.getTickCount();

        // Fresh mounts: send right away (drained every tick, not only on the poll below).
        // The mount event fires before the player is actually seated, so this runs a tick
        // phase later, when getVehicle() is the new cart (or still not, if the mount failed).
        if (!PENDING_MOUNT.isEmpty()) {
            for (UUID id : PENDING_MOUNT) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null && player.getVehicle() instanceof AbstractMinecart cart
                        && isServed(cart)) {
                    send(player, cart, tick);
                }
            }
            PENDING_MOUNT.clear();
        }

        if (tick % CHECK_INTERVAL != 0) return;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!(player.getVehicle() instanceof AbstractMinecart cart) || !isServed(cart)) {
                // Not on one of our carts: forget so the next ride sends immediately. Nothing
                // is sent here; the client ignores HUD state whose cart id is not the ridden one.
                LAST_SENT.remove(player.getUUID());
                continue;
            }

            Snapshot now = snapshot(cart);
            Sent last = LAST_SENT.get(player.getUUID());
            // A different cart id always forces a send (cart change between polls).
            if (last != null && last.cartId == cart.getId() && last.snapshot.equals(now)
                    && tick - last.tick < KEEPALIVE_INTERVAL) {
                continue;
            }
            send(player, cart, tick, now);
        }
    }

    private static boolean isServed(Entity entity) {
        return entity instanceof AbstractMinecart cart
                && (MinecartReplacementHandler.isOOMinecart(cart)
                        || cart instanceof BlastFurnaceMinecartEntity);
    }

    private static void send(ServerPlayer player, AbstractMinecart cart, int tick) {
        send(player, cart, tick, snapshot(cart));
    }

    private static void send(ServerPlayer player, AbstractMinecart cart, int tick, Snapshot now) {
        LAST_SENT.put(player.getUUID(), new Sent(cart.getId(), now, tick));
        MinecartNetwork.CHANNEL.send(
                net.minecraftforge.network.PacketDistributor.PLAYER.with(() -> player),
                new MinecartNetwork.HudStatePacket(cart.getId(), now.capBps, now.crashBps,
                        now.boosted, now.brakeHold, now.engineFuelFrac,
                        now.hasTension, now.vHoldBps, now.limitKind, now.maxStrain));
    }

    /** True once a HUD state has been sent to this player and not yet forgotten (test seam). */
    public static boolean hasSentState(UUID player) {
        return LAST_SENT.containsKey(player);
    }

    /**
     * The client clears its HUD state the moment the player dismounts, but the poll above only
     * runs every {@value #CHECK_INTERVAL} ticks: a dismount + remount between polls would leave
     * LAST_SENT intact and suppress the resend. Drop the record on any mount or dismount.
     */
    @SubscribeEvent
    public static void onEntityMount(EntityMountEvent event) {
        if (event.getEntityMounting() instanceof ServerPlayer player) {
            LAST_SENT.remove(player.getUUID());
            if (event.isMounting() && isServed(event.getEntityBeingMounted())) {
                PENDING_MOUNT.add(player.getUUID());
            } else {
                PENDING_MOUNT.remove(player.getUUID());
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        LAST_SENT.remove(event.getEntity().getUUID());
        PENDING_MOUNT.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        LAST_SENT.clear();
        PENDING_MOUNT.clear();
    }

    private static Snapshot snapshot(AbstractMinecart cart) {
        float cap = (float) SpeedLimitService.getCapBps(cart);
        float crash = MinecartOverhaulConfig.BLOCK_CRASH_SPEED_THRESHOLD.get().floatValue();
        boolean boosted = TrainBoostState.isBoosted(cart);
        boolean brakeHold = TrainBoostState.isBrakeHold(cart);
        float engineFuel = engineFuelFrac(cart);
        if (TensionFeedback.active()) {
            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            if (train.size() >= 2) {
                return tensionSnapshot(cart, train, cap, crash, boosted, brakeHold, engineFuel);
            }
        }
        return new Snapshot(cap, crash, boosted, brakeHold, engineFuel, false, -1f, (byte) 0, 0f);
    }

    /**
     * Tension extension of the HUD state: the hold speed (the notch), the limit kind of the current solve and the
     * most strained link. Hold speed is quantised to 0.5 b/s and strain to 1/16 so a steady train sends nothing new.
     */
    private static Snapshot tensionSnapshot(AbstractMinecart cart, List<AbstractMinecart> train, float cap, float crash,
                                            boolean boosted, boolean brakeHold, float engineFuel) {
        double hBps = Math.sqrt(cart.getDeltaMovement().x * cart.getDeltaMovement().x
                + cart.getDeltaMovement().z * cart.getDeltaMovement().z) * 20.0;
        TrainTension.Solution sol = TrainTension.peekDriveResult(train);
        if (sol == null) sol = TrainTension.solveTrain(train, TrainManager.findController(cart), hBps);
        float vHold = (float) Math.round(TrainTension.vHold(sol, cap) * 2.0) / 2f;
        TrainTension.Result r = Math.abs(sol.v - hBps) < 1.0e-9 ? sol.result : sol.at(hBps);
        double worst = 0.0;
        for (int i = 0; i + 1 < train.size(); i++) worst = Math.max(worst, TrainWatcher.getStrain(train.get(i).getUUID()));
        float maxStrain = Math.min(2f, Math.round(worst * 16.0) / 16f);
        return new Snapshot(cap, crash, boosted, brakeHold, engineFuel, true, vHold, (byte) r.limitKind.ordinal(), maxStrain);
    }

    /**
     * Fuel 0..1 of the engine that matters for the train containing {@code anyCartInTrain}
     * (quantised to 1/100), or -1 if the train has no engine.
     * <p>
     * Choice: the fuel bar shows the engine that is actually driving the train, i.e. the one
     * {@link TrainManager#findController} elects (a fueled engine always outranks a rider, so
     * when an engine controls, its fuel is the one burning down). When no engine is the
     * controller (single cart, idle train, rider-driven) the highest fraction among all engines
     * is shown, so the strip reads 0 only when every engine is empty.
     */
    public static float engineFuelFrac(AbstractMinecart anyCartInTrain) {
        AbstractMinecart controller = TrainManager.findController(anyCartInTrain);
        if (controller != null) {
            float frac = fuelFraction(controller);
            if (frac >= 0f) return quantise(frac);
        }
        float best = -1f;
        for (AbstractMinecart c : TrainManager.getTrainCarts(anyCartInTrain)) {
            best = Math.max(best, fuelFraction(c));
        }
        return best < 0f ? -1f : quantise(best);
    }

    /** Fuel 0..1 of an engine cart, or -1 when the cart is not an engine. */
    private static float fuelFraction(AbstractMinecart c) {
        float frac;
        if (c instanceof BlastFurnaceMinecartEntity bf) {
            frac = (float) bf.getFuel() / Math.max(bf.getMaxFuelDisplay(), 1);
        } else {
            return -1f;
        }
        return Math.max(0f, Math.min(1f, frac));
    }

    private static float quantise(float frac) {
        return Math.round(frac * 100f) / 100f;
    }
}
