package com.temog.notminelegacy.overdueoverhauls.minecart.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainCollisionResolver;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainWatcher;
import com.temog.notminelegacy.overdueoverhauls.minecart.GravityCoordinator;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.PhaseBProfiler;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.UnpoweredRailBrake;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Server-side tick handler that drives the per-cart train management,
 * acceleration, and crash detection on every server tick.
 * <p>
 * We only iterate OO-owned carts that are tracked by join/leave events,
 * avoiding full-world entity scans while keeping logic modular in
 * {@link TrainManager} and {@link CrashHandler}.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MinecartTickHandler {

    /** Ticks between forced link re-syncs to all clients. */
    private static final int LINK_RESYNC_INTERVAL = 40; // 2 seconds
    private static int resyncCounter = 0;

    /** Reusable per-level cart list — cleared each level iteration. */
    private static final List<AbstractMinecart> ALL_CARTS = new ArrayList<>();

    /** Per-dimension tracked OO cart entity IDs. */
    private static final Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, Set<Integer>> TRACKED_OO_CART_IDS = new HashMap<>();

    private MinecartTickHandler() {}

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!(event.getEntity() instanceof AbstractMinecart cart)) return;
        if (!MinecartReplacementHandler.isOOMinecart(cart)) return;

        TRACKED_OO_CART_IDS
                .computeIfAbsent(level.dimension(), key -> new HashSet<>())
                .add(cart.getId());
    }

    @SubscribeEvent
    public static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!(event.getEntity() instanceof AbstractMinecart cart)) return;

        Set<Integer> ids = TRACKED_OO_CART_IDS.get(level.dimension());
        if (ids != null) {
            ids.remove(cart.getId());
            if (ids.isEmpty()) {
                TRACKED_OO_CART_IDS.remove(level.dimension());
            }
        }

        // Eagerly evict governor state so the UUID slot is freed immediately
        // rather than waiting for the 200-tick GC sweep.
        MotionGovernorFinalizer.remove(cart.getUUID());
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;

        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;

        // ── Per-tick cache clearing ──────────────────────────────────
        long serverTick = server.getTickCount();
        TrainManager.beginTick(serverTick);
        GravityCoordinator.beginTick(serverTick);

        // ── Profiling setup ──────────────────────────────────────────
        boolean perf = MinecartOverhaulConfig.PERF_DEBUG.get();
        if (perf) PhaseBProfiler.beginTick();
        int totalCarts = 0;
        int totalTrains = 0;

        resyncCounter++;
        boolean doLinkResync = (resyncCounter % LINK_RESYNC_INTERVAL == 0);

        for (ServerLevel level : server.getAllLevels()) {
            Set<Integer> trackedIds = TRACKED_OO_CART_IDS.get(level.dimension());
            if (trackedIds == null || trackedIds.isEmpty()) continue;

            ALL_CARTS.clear();
            int trainCountEst = 0;
            boolean hasTrains = false;

            // Snapshot: per-cart ticking below (crash detection in particular) can
            // destroy a cart, which synchronously fires EntityLeaveLevelEvent and
            // mutates trackedIds mid-loop. Iterating a live Set iterator over that
            // same mutation throws ConcurrentModificationException, so we iterate
            // a copy and apply removals directly to the backing Set instead.
            for (int entityId : trackedIds.toArray(new Integer[0])) {
                Entity entity = level.getEntity(entityId);
                if (!(entity instanceof AbstractMinecart cart)
                        || !cart.isAlive()
                        || !MinecartReplacementHandler.isOOMinecart(cart)) {
                    trackedIds.remove(entityId);
                    continue;
                }

                if (perf) {
                    long t0 = System.nanoTime();
                    TrainManager.onMinecartTick(cart);
                    PhaseBProfiler.addNanos(PhaseBProfiler.B1_TRAIN_MANAGER, System.nanoTime() - t0);

                    t0 = System.nanoTime();
                    MinecartCollisionHandler.tickMobCollision(cart);
                    PhaseBProfiler.addNanos(PhaseBProfiler.B2_MOB_COLLISION, System.nanoTime() - t0);

                    t0 = System.nanoTime();
                    CrashHandler.tickBlockCollisionCrash(cart);
                    PhaseBProfiler.addNanos(PhaseBProfiler.B3_BLOCK_CRASH, System.nanoTime() - t0);

                    t0 = System.nanoTime();
                    CrashHandler.tickCrashDetection(cart);
                    PhaseBProfiler.addNanos(PhaseBProfiler.B4_CRASH_DETECT, System.nanoTime() - t0);
                } else {
                    TrainManager.onMinecartTick(cart);
                    MinecartCollisionHandler.tickMobCollision(cart);
                    CrashHandler.tickBlockCollisionCrash(cart);
                    CrashHandler.tickCrashDetection(cart);
                }

                ALL_CARTS.add(cart);

                // Count leads/solo carts for train count estimate;
                // detect whether any trains exist for batch early-out.
                if (TrainManager.getFrontLink(cart) == null) {
                    trainCountEst++;
                }
                if (!hasTrains && TrainManager.getBackLink(cart) != null) {
                    hasTrains = true;
                }
            }

            // ── Cart-to-cart collision resolution (before TrainWatcher) ──
            // Skip entirely when all carts are solo (no trains exist).
            if (hasTrains) {
                if (perf) {
                    long t0 = System.nanoTime();
                    TrainCollisionResolver.resolveAllTrains(ALL_CARTS);
                    PhaseBProfiler.addNanos(PhaseBProfiler.B5_COLLISION_RESOLVE, System.nanoTime() - t0);
                } else {
                    TrainCollisionResolver.resolveAllTrains(ALL_CARTS);
                }
            }

            // ── TrainWatcher: enforce global train invariants ──
            // Skip entirely when all carts are solo (no trains exist).
            if (hasTrains) {
                if (perf) {
                    long t0 = System.nanoTime();
                    TrainWatcher.watchTrains(ALL_CARTS);
                    PhaseBProfiler.addNanos(PhaseBProfiler.B6_TRAIN_WATCHER, System.nanoTime() - t0);
                } else {
                    TrainWatcher.watchTrains(ALL_CARTS);
                }
            }

            // ── Boost state update: streak tracking + brake hold detection ──
            // Runs after TrainWatcher so train structure is final this tick.
            TrainBoostState.updateAll(ALL_CARTS, serverTick);

            // ── Unpowered rail braking: strong deceleration / hold ──
            // Runs before governor so reduced speed is what the governor sees.
            for (AbstractMinecart cart : ALL_CARTS) {
                UnpoweredRailBrake.tick(cart);
            }

            // ── Motion Governor Finalizer: single-writer speed/accel clamp ──
            // Runs AFTER all other Phase-B systems have written velocity.
            MotionGovernorFinalizer.beginFinalize();
            if (perf) {
                for (AbstractMinecart cart : ALL_CARTS) {
                    long t0 = System.nanoTime();
                    MotionGovernorFinalizer.finalize(cart);
                    PhaseBProfiler.addNanos(PhaseBProfiler.B7_GOVERNOR, System.nanoTime() - t0);
                }
            } else {
                for (AbstractMinecart cart : ALL_CARTS) {
                    MotionGovernorFinalizer.finalize(cart);
                }
            }

            totalCarts += ALL_CARTS.size();
            totalTrains += trainCountEst;

            // ── Periodic link resync: re-send link state for every linked cart
            //    to keep client-side cache in sync with server truth. ──
            if (doLinkResync) {
                for (AbstractMinecart cart : ALL_CARTS) {
                    if (TrainManager.getBackLink(cart) != null
                            || TrainManager.getFrontLink(cart) != null) {
                        MinecartNetwork.sendLinkSync(cart);
                    }
                }
            }
        }

        // ── Profiler tick end ────────────────────────────────────────
        if (perf) PhaseBProfiler.endTick(totalCarts, totalTrains);
    }

}
