package com.temog.notminelegacy.overdueoverhauls.minecart.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainCollisionResolver;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainWatcher;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.GravityCoordinator;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.PhaseBProfiler;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.UnpoweredRailBrake;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainMotionStream;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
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

    /** Last observed value of {@code perfDebug}; the profiler resets when it flips on. */
    private static boolean lastPerfDebug = false;

    /** Reusable per-level cart list — cleared each level iteration. */
    private static final List<AbstractMinecart> ALL_CARTS = new ArrayList<>();

    /** Per-dimension tracked OO cart entity IDs. */
    private static final Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, Set<Integer>> TRACKED_OO_CART_IDS = new HashMap<>();

    private MinecartTickHandler() {}

    /**
     * {@code true} for every cart the OO tick pipeline drives: the OO
     * replacement carts plus the custom Blast Furnace cart.
     * {@link MinecartReplacementHandler#isOOMinecart} is intentionally left
     * unchanged because it also gates replacement and interaction.
     */
    public static boolean isOOTicked(AbstractMinecart cart) {
        return MinecartReplacementHandler.isOOMinecart(cart)
                || cart instanceof BlastFurnaceMinecartEntity;
    }

    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        if (!(event.getEntity() instanceof AbstractMinecart cart)) return;
        if (!isOOTicked(cart)) return;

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

        // Eagerly evict per-cart state so the UUID slot is freed immediately
        // rather than waiting for the GC sweeps. Runs for every minecart, not
        // only tracked ones.
        java.util.UUID uuid = cart.getUUID();
        // Cart overload: also clears the holder field on OO carts (a re-added instance,
        // e.g. a mod dimension transfer, must not keep governor history).
        MotionGovernorFinalizer.remove(cart);
        UnpoweredRailBrake.remove(uuid);
        TrainBoostState.remove(uuid);
        // Decides by removal reason (unload keeps links, destruction unlinks).
        TrainManager.onCartRemoved(cart);
    }

    /** Drops every piece of static OO minecart state when the server stops. */
    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        TRACKED_OO_CART_IDS.clear();
        ALL_CARTS.clear();
        lastPerfDebug = false;
        PhaseBProfiler.reset();

        TrainManager.resetAll();
        TrainWatcher.resetAll();
        GravityCoordinator.resetAll();
        com.temog.notminelegacy.overdueoverhauls.minecart.entity.RailWalker.clearAll();

        MotionGovernorFinalizer.clearAll();
        TrainBoostState.clearAll();
        TrainPhysicsManager.clearCache();
        UnpoweredRailBrake.clearAll();
        com.temog.notminelegacy.overdueoverhauls.minecart.physics.PushContacts.clearAll();
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        // Start of tick: drop last tick's per-tick lists so entity-tick-phase
        // readers never see stale data.
        if (event.phase == TickEvent.Phase.START) {
            TrainManager.clearTickCaches();
            GravityCoordinator.clearTickCaches();
            return;
        }
        if (event.phase != TickEvent.Phase.END) return;

        var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;

        // ── Per-tick cache clearing ──────────────────────────────────
        long serverTick = server.getTickCount();
        TrainManager.beginTick(serverTick);
        GravityCoordinator.beginTick(serverTick);

        // ── Profiling setup ──────────────────────────────────────────
        boolean perf = MinecartOverhaulConfig.PERF_DEBUG.get();
        if (perf && !lastPerfDebug) PhaseBProfiler.reset();
        lastPerfDebug = perf;
        if (perf) PhaseBProfiler.beginTick();
        int totalCarts = 0;
        int totalTrains = 0;

        for (ServerLevel level : server.getAllLevels()) {
            Set<Integer> trackedIds = TRACKED_OO_CART_IDS.get(level.dimension());
            if (trackedIds == null || trackedIds.isEmpty()) {
                TrainMotionStream.onLevelIdle(level);
                continue;
            }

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
                        || !isOOTicked(cart)) {
                    trackedIds.remove(entityId);
                    continue;
                }

                // Carts in chunks that are not entity-ticking stay tracked but idle.
                if (!level.isPositionEntityTicking(cart.blockPosition())) continue;

                ALL_CARTS.add(cart);

                // Count leads/solo carts for train count estimate;
                // detect whether any trains exist for batch early-out.
                if (!TrainManager.hasFrontLink(cart)) {
                    trainCountEst++;
                }
                if (!hasTrains && TrainManager.hasBackLink(cart)) {
                    hasTrains = true;
                }
            }

            // Snapshot all inputs before any train member can write Phase-B drive intent.
            List<AbstractMinecart> orderedCarts = TrainManager.prepareTrainForces(ALL_CARTS);
            ALL_CARTS.clear();
            ALL_CARTS.addAll(orderedCarts);
            for (AbstractMinecart cart : orderedCarts) {
                if (!cart.isAlive()) continue;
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

            }

            // Destruction during the loop above (crash handling) leaves dead carts in
            // the list; they must never reach the later passes.
            if (ALL_CARTS.removeIf(c -> !c.isAlive())) {
                trainCountEst = 0;
                hasTrains = false;
                for (AbstractMinecart cart : ALL_CARTS) {
                    if (!TrainManager.hasFrontLink(cart)) {
                        trainCountEst++;
                    }
                    if (!hasTrains && TrainManager.hasBackLink(cart)) {
                        hasTrains = true;
                    }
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
            if (perf) {
                long t0 = System.nanoTime();
                TrainBoostState.updateAll(ALL_CARTS, serverTick);
                PhaseBProfiler.addNanos(PhaseBProfiler.B8_BOOST, System.nanoTime() - t0);
            } else {
                TrainBoostState.updateAll(ALL_CARTS, serverTick);
            }

            // ── Unpowered rail braking: strong deceleration / hold ──
            // Runs before governor so reduced speed is what the governor sees.
            // Skipped when no train is in brake-hold and no position lock is pending release:
            // the per-cart body would only no-op in that case.
            if (TrainBoostState.anyBrakeHold() || UnpoweredRailBrake.hasLocks()) {
                long t0 = perf ? System.nanoTime() : 0L;
                for (AbstractMinecart cart : ALL_CARTS) {
                    if (!cart.isAlive()) continue;
                    UnpoweredRailBrake.tick(cart);
                }
                if (perf) PhaseBProfiler.addNanos(PhaseBProfiler.B9_RAIL_BRAKE, System.nanoTime() - t0);
            }

            // ── Motion Governor Finalizer: single-writer speed/accel clamp ──
            // Runs AFTER all other Phase-B systems have written velocity.
            MotionGovernorFinalizer.beginFinalize();
            long solveStart = perf ? System.nanoTime() : 0L;
            TrainManager.solveTrains(ALL_CARTS);
            if (perf) PhaseBProfiler.addNanos(PhaseBProfiler.B7_GOVERNOR, System.nanoTime() - solveStart);

            // ── Train motion stream: one tick-stamped sample per moving train, after the whole solve ──
            TrainMotionStream.onTickEnd(level, ALL_CARTS, serverTick);

            totalCarts += ALL_CARTS.size();
            totalTrains += trainCountEst;

            // ── Periodic link resync: safety net that re-sends link state for linked
            //    carts, staggered per cart so the whole world never bursts on one tick.
            //    Skipped when the level has no players (nobody to receive it). ──
            if (!level.players().isEmpty()) {
                long t0 = perf ? System.nanoTime() : 0L;
                for (AbstractMinecart cart : ALL_CARTS) {
                    if (!cart.isAlive()) continue;
                    if ((cart.getId() + serverTick) % LINK_RESYNC_INTERVAL != 0) continue;
                    if (TrainManager.hasBackLink(cart) || TrainManager.hasFrontLink(cart)) {
                        MinecartNetwork.sendLinkSync(cart);
                    }
                }
                if (perf) PhaseBProfiler.addNanos(PhaseBProfiler.B10_LINK_SYNC, System.nanoTime() - t0);
            }
        }

        // ── Profiler tick end ────────────────────────────────────────
        if (perf) PhaseBProfiler.endTick(totalCarts, totalTrains);
    }

}
