package com.temog.notminelegacy.overdueoverhauls.minecart.events;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.RailQueries;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.EntityMountEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Handles minecart collision with living entities (mob ramming).
 * <p>
 * <b>Mob ramming:</b> Each tick, fast-moving minecarts scan for living
 * entities in their path. Entities are damaged and knocked sideways based
 * on the cart's velocity. The cart slows slightly per hit but does NOT
 * break from mob collisions.
 * <ul>
 *   <li>below the ram threshold ({@code RAM_SPEED_THRESHOLD_BPS}): no damage
 *       (vanilla push), cart stops but does not break</li>
 *   <li>at or above it: damage + knockback, cart slows slightly</li>
 * </ul>
 * Only entities ahead of the cart (inside its swept box, in the direction of
 * motion) are hit; bystanders beside the track are ignored.
 * <p>
 * If a player is riding the minecart that rams a victim to death, the
 * rider receives kill credit via a custom {@code minecart_ram} damage type.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class MinecartCollisionHandler {

    private MinecartCollisionHandler() {}

    // ─── Large entity classification ───────────────────────────────────

    /**
     * Entities that are immune to minecart ram damage/knockback.
     * Instead of being hurt, these entities stop the cart, and break it at or
     * above {@code LARGE_ENTITY_BREAK_SPEED_BPS}. Includes bosses, massive mobs, and mobs too large for
     * boats/carts.
     */
    private static final Set<EntityType<?>> LARGE_ENTITIES = Set.of(
            EntityType.ENDER_DRAGON,
            EntityType.WITHER,
            EntityType.WARDEN,
            EntityType.GHAST,
            EntityType.RAVAGER,
            EntityType.IRON_GOLEM,
            EntityType.HOGLIN,
            EntityType.ZOGLIN,
            EntityType.ELDER_GUARDIAN
    );

    /**
     * Returns {@code true} if the entity is classified as "large" — immune
     * to minecart ramming and capable of breaking a cart on collision.
     */
    public static boolean isLargeEntity(Entity entity) {
        return LARGE_ENTITIES.contains(entity.getType());
    }

    // ─── Custom damage type for death messages ─────────────────────────

    /** ResourceKey for the data-driven {@code overdueoverhauls:minecart_ram} damage type. */
    public static final ResourceKey<DamageType> MINECART_RAM =
            ResourceKey.create(Registries.DAMAGE_TYPE,
                    new ResourceLocation(OverdueOverhauls.MODID, "minecart_ram"));

    /**
     * Build a DamageSource that credits the minecart (directEntity) and
     * its rider (causingEntity) so death messages read:
     * <ul>
     *   <li>No rider: "Player was rammed by a Minecart"</li>
     *   <li>Rider:    "Player was rammed by RiderName in a Minecart"</li>
     * </ul>
     */
    private static DamageSource minecartRamSource(AbstractMinecart cart, Entity rider) {
        return new DamageSource(
                cart.level().registryAccess()
                        .registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(MINECART_RAM),
                cart,   // directEntity  — the minecart itself
                rider   // causingEntity — player riding (null if empty)
        );
    }

    // ─── Mob ramming system (called from MinecartTickHandler) ──────────

    /** Base knockback strength at the ram threshold. */
    private static final double BASE_KNOCKBACK = 0.6;

    /** Additional knockback per b/s above threshold. */
    private static final double KNOCKBACK_PER_BPS = 0.04;

    /** Lateral half-reach of the cart path: cart half-width + a victim's centre-to-edge slack. */
    private static final double PATH_HALF_WIDTH = 0.49 + 0.35;

    /** Per-cart ram speed loss already taken this tick: cart id -> {gameTime, lostFraction}. */
    private static final Map<Integer, double[]> RAM_SPEED_LOSS = new HashMap<>();

    /** Drop transient ram state (called on server stop). */
    public static void clearTransient() {
        RAM_SPEED_LOSS.clear();
        RAM_SCAN_STATE.clear();
        lastScanPrune = Long.MIN_VALUE;
    }

    /**
     * Take one ram hit's speed loss off {@code cart}, but never more than
     * {@code RAM_MAX_SPEED_LOSS_PER_TICK} in total within one game tick, across every
     * scan that runs in that tick.
     */
    private static void applyRamSpeedLoss(AbstractMinecart cart) {
        long now = cart.level().getGameTime();
        if (RAM_SPEED_LOSS.size() > 256) {
            RAM_SPEED_LOSS.values().removeIf(e -> (long) e[0] != now);
        }
        double[] entry = RAM_SPEED_LOSS.computeIfAbsent(cart.getId(), k -> new double[]{now, 0.0});
        if ((long) entry[0] != now) {
            entry[0] = now;
            entry[1] = 0.0;
        }
        double loss = Math.min(MinecartOverhaulConfig.RAM_SPEED_LOSS_PER_HIT.get(),
                MinecartOverhaulConfig.RAM_MAX_SPEED_LOSS_PER_TICK.get() - entry[1]);
        if (loss <= 0.0) return;
        entry[1] += loss;

        Vec3 cur = cart.getDeltaMovement();
        double factor = 1.0 - loss;
        cart.setDeltaMovement(cur.x * factor, cur.y, cur.z * factor);
        MotionGovernorFinalizer.markHardDecel(cart);
    }

    /**
     * {@code true} if {@code victim} stands in the cart's lane: its centre is within
     * cart half-width + 0.35 of the line the cart travels along (its motion, or the rail
     * axis when it is nearly stationary), or inside the cart's own footprint.  Used to
     * stop large entities merely beside the track from stopping or breaking the cart.
     */
    public static boolean isOnCartPath(AbstractMinecart cart, Entity victim) {
        double vx = victim.getX();
        double vz = victim.getZ();

        AABB box = cart.getBoundingBox();
        if (vx >= box.minX && vx <= box.maxX && vz >= box.minZ && vz <= box.maxZ) return true;

        // On a curve the straight line through the cart misjudges the inside corner as off path:
        // anything within the curve's reach counts as in the cart's way.
        net.minecraft.world.level.block.state.BlockState railState = RailQueries.railState(cart);
        if (railState != null && railState.getBlock() instanceof net.minecraft.world.level.block.BaseRailBlock rail) {
            switch (railState.getValue(rail.getShapeProperty())) {
                case SOUTH_EAST, SOUTH_WEST, NORTH_WEST, NORTH_EAST -> {
                    return true;
                }
                default -> { }
            }
        }

        Vec3 dir = TrainManager.getCartForwardDir(cart); // motion direction, else rail axis
        double len = Math.sqrt(dir.x * dir.x + dir.z * dir.z);
        if (len < 0.001) return true; // no direction known: keep the old behaviour
        double dx = dir.x / len;
        double dz = dir.z / len;

        // Perpendicular distance from the victim centre to the line through the cart centre.
        double lateral = Math.abs((vx - cart.getX()) * dz - (vz - cart.getZ()) * dx);
        return lateral <= PATH_HALF_WIDTH;
    }

    /** Horizontal inflation of the scan box (blocks). */
    private static final double SCAN_INFLATE = 0.1;

    /** Legacy persistent-data keys from older saves; removed when first seen, no longer written. */
    private static final String KEY_SCAN_TICK = "OO_RamScanTick";
    private static final String KEY_SCAN_X = "OO_RamScanX";
    private static final String KEY_SCAN_Z = "OO_RamScanZ";

    /** Previous ram-scan position and tick of one cart (transient, never saved). */
    private static final class ScanState {
        ResourceKey<Level> dimension;
        int tickCount;
        long gameTime;
        double x;
        double z;
    }

    /** Per-cart previous-scan state keyed by entity id (ids are unique per server session). */
    private static final Int2ObjectOpenHashMap<ScanState> RAM_SCAN_STATE = new Int2ObjectOpenHashMap<>();

    /** Scan clock value of the last stale-entry prune of {@link #RAM_SCAN_STATE}; {@link Long#MIN_VALUE} = never pruned. */
    private static long lastScanPrune = Long.MIN_VALUE;

    /** Entries not refreshed for this many scan-clock ticks are useless (recency window is 3 ticks of tickCount). */
    private static final long SCAN_STATE_STALE_TICKS = 40L;

    /** Interval between prunes of stale scan state, scan-clock ticks. */
    private static final long SCAN_PRUNE_INTERVAL = 1200L;

    /**
     * One monotonic clock for every dimension, used to stamp scan entries and time prunes: the server
     * tick counter (shared by all levels), so entries from different dimensions are never compared
     * against differing per-level times.
     */
    private static long scanClock(AbstractMinecart cart) {
        MinecraftServer server = cart.level().getServer();
        return server != null ? server.getTickCount() : cart.level().getGameTime();
    }

    /**
     * Drop scan entries for carts that stopped scanning (unloaded, slowed, removed).
     * Public so the pocket tests can prove the prune runs.
     */
    public static void pruneScanState(long now) {
        // Never pruned yet (the sentinel): run now.  Subtracting from Long.MIN_VALUE would overflow
        // negative and keep the prune from ever firing.
        boolean never = lastScanPrune == Long.MIN_VALUE;
        long since = never ? 0L : now - lastScanPrune;
        if (never || now < lastScanPrune || since >= SCAN_PRUNE_INTERVAL
                || (RAM_SCAN_STATE.size() > 512 && since >= SCAN_STATE_STALE_TICKS)) {
            lastScanPrune = now;
            RAM_SCAN_STATE.values().removeIf(s -> now - s.gameTime > SCAN_STATE_STALE_TICKS || now < s.gameTime);
        }
    }

    /** Number of carts with live ram-scan state (pocket tests). */
    public static int scanStateSize() {
        return RAM_SCAN_STATE.size();
    }

    /** Longest swept interval (blocks) trusted; larger gaps (teleports) fall back to this tick's path. */
    private static final double MAX_SWEEP_BLOCKS = 6.0;

    /** Cart-independent victim filter, hoisted so no lambda is built per scan. */
    private static final Predicate<LivingEntity> RAM_CANDIDATE =
            e -> e.isAlive() && !e.isSpectator() && !e.isInvulnerable()
                    && !(e.getVehicle() instanceof AbstractMinecart);

    /**
     * Tick-based mob collision handler. Called every server tick for each
     * loaded minecart via {@link MinecartTickHandler}.
     * <p>
     * Scans for living entities inside the cart's box swept along its motion
     * and ahead of it. Fast carts damage + knockback mobs; slow carts use
     * vanilla push.
     */
    public static void tickMobCollision(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        // Early out: below the ram threshold nothing is rammed (and stationary carts can't ram).
        // Done before the throttle so slow carts never reach the scan.
        double ramThresholdBps = MinecartOverhaulConfig.RAM_SPEED_THRESHOLD_BPS.get();
        if (hSpeed < 0.01 || hSpeed * 20.0 < ramThresholdBps) return;

        // Throttle the per-cart entity AABB scan to every other tick. 50 ms of
        // ram-detection latency is imperceptible and this halves the only
        // unthrottled per-cart entity scan, which matters on large rail networks where
        // every vanilla cart is auto-converted to an OO cart.  The swept box below
        // covers the whole interval since the previous scan, so nothing is skipped.
        if ((cart.tickCount & 1) != 0) return;

        double speedBps = hSpeed * 20.0;

        // Start of the swept interval: the position at the previous scan when that
        // scan is recent (continuous coverage across the throttle), otherwise the
        // position at the start of this tick's movement.
        long now = scanClock(cart);
        ResourceKey<Level> dimension = cart.level().dimension();
        pruneScanState(now);
        double fromX = cart.xo;
        double fromZ = cart.zo;
        ScanState scan = RAM_SCAN_STATE.get(cart.getId());
        if (scan == null) {
            scan = new ScanState();
            RAM_SCAN_STATE.put(cart.getId(), scan);
            // Older saves carried the previous scan in persistent data; drop it.
            CompoundTag data = cart.getPersistentData();
            if (data.contains(KEY_SCAN_TICK)) {
                data.remove(KEY_SCAN_TICK);
                data.remove(KEY_SCAN_X);
                data.remove(KEY_SCAN_Z);
            }
        } else if (scan.dimension == dimension
                && cart.tickCount - scan.tickCount <= 3
                && cart.tickCount >= scan.tickCount) {
            double px = scan.x;
            double pz = scan.z;
            double dx = px - cart.getX();
            double dz = pz - cart.getZ();
            if (dx * dx + dz * dz <= MAX_SWEEP_BLOCKS * MAX_SWEEP_BLOCKS) {
                fromX = px;
                fromZ = pz;
            }
        }
        scan.dimension = dimension;
        scan.tickCount = cart.tickCount;
        scan.gameTime = now;
        scan.x = cart.getX();
        scan.z = cart.getZ();

        // Scan box: the cart's current AABB, slightly inflated, extended back over
        // the path actually travelled since the interval start.
        AABB scanBox = cart.getBoundingBox()
                .inflate(SCAN_INFLATE, 0.0, SCAN_INFLATE)
                .expandTowards(fromX - cart.getX(), 0.0, fromZ - cart.getZ());
        scanBox = com.temog.notminelegacy.overdueoverhauls.minecart.entity.RailWalker.sweptBounds(cart, scanBox);
        List<LivingEntity> entities = cart.level().getEntitiesOfClass(
                LivingEntity.class, scanBox, RAM_CANDIDATE);

        if (entities.isEmpty()) return;

        // Riders of this train (the ridden cart(s)) — never rammed, and they protect
        // their pets/allies.  Built lazily: only when a candidate exists.
        List<Entity> riders = new ArrayList<>();
        for (AbstractMinecart c : TrainManager.getTrainCarts(cart)) {
            riders.addAll(c.getPassengers());
        }
        for (Entity p : cart.getPassengers()) {
            if (!riders.contains(p)) riders.add(p);
        }
        Entity causingRider = cart.getFirstPassenger();
        if (causingRider == null && !riders.isEmpty()) causingRider = riders.get(0);

        MinecraftServer server = cart.level().getServer();
        boolean pvpAllowed = server == null || server.isPvpAllowed();
        boolean ramDamagesPlayers = MinecartOverhaulConfig.RAM_DAMAGES_PLAYERS.get();

        for (LivingEntity victim : entities) {
            // Only entities ahead of where the swept interval started (the box
            // already limits victims to the path travelled); bystanders the cart
            // never reached, or that sit behind the start, are ignored.
            double relX = victim.getX() - fromX;
            double relZ = victim.getZ() - fromZ;
            if (relX * motion.x + relZ * motion.z <= 0) continue;

            if (cart.hasPassenger(victim) || victim.isPassengerOfSameVehicle(cart)) continue;
            if (riders.contains(victim)) continue;
            if (isRiderAlly(victim, riders)) continue;

            if (victim instanceof Player) {
                if (!ramDamagesPlayers) continue;
                if (causingRider instanceof Player && !pvpAllowed) continue;
            }

            // ── Large entity: immune to ram — solid stop, or the cart breaks ──
            if (isLargeEntity(victim)) {
                if (!isOnCartPath(cart, victim)) continue; // beside the track: not in the way
                if (speedBps >= MinecartOverhaulConfig.LARGE_ENTITY_BREAK_SPEED_BPS.get()) {
                    CrashHandler.crashFromEntityImpact(cart, speedBps);
                } else {
                    cart.setDeltaMovement(Vec3.ZERO);
                    MotionGovernorFinalizer.markHardDecel(cart);
                }
                return; // cart stopped or destroyed, stop processing
            }

            // ── High speed: ram the mob ──

            // Damage scales with speed above threshold
            double excessBps = speedBps - ramThresholdBps;
            double rawDamage = MinecartOverhaulConfig.RAM_BASE_DAMAGE.get()
                    + MinecartOverhaulConfig.RAM_DAMAGE_PER_BPS.get() * excessBps;
            double maxDamage = MinecartOverhaulConfig.RAM_MAX_DAMAGE.get();
            if (maxDamage > 0) rawDamage = Math.min(rawDamage, maxDamage);
            if (victim instanceof Player) {
                double maxPlayerDamage = MinecartOverhaulConfig.RAM_MAX_PLAYER_DAMAGE.get();
                if (maxPlayerDamage > 0) rawDamage = Math.min(rawDamage, maxPlayerDamage);
            }
            float damage = (float) rawDamage;

            // Apply damage with custom death message source; a blocked hit (invulnerability
            // frames, shield, immunity) knocks nothing back and costs the cart no speed.
            DamageSource src = minecartRamSource(cart, causingRider);
            if (!victim.hurt(src, damage)) continue;

            // Knockback mostly sideways off the track, with a little push along the motion.
            double fwdX = motion.x / hSpeed;
            double fwdZ = motion.z / hSpeed;
            double latX = -fwdZ; // cross(motionDir, up)
            double latZ = fwdX;
            double side = (victim.getX() - cart.getX()) * latX + (victim.getZ() - cart.getZ()) * latZ;
            double sign = Math.abs(side) < 0.05 ? ((victim.getId() & 1) == 0 ? 1.0 : -1.0) : Math.signum(side);
            double kx = latX * sign + fwdX * 0.3;
            double kz = latZ * sign + fwdZ * 0.3;
            double kLen = Math.sqrt(kx * kx + kz * kz);
            kx /= kLen;
            kz /= kLen;

            double knockStrength = BASE_KNOCKBACK + excessBps * KNOCKBACK_PER_BPS;
            victim.knockback(knockStrength * MinecartOverhaulConfig.RAM_KNOCKBACK_SCALE.get(), -kx, -kz);
            victim.hurtMarked = true; // sync velocity to client

            // Impact feedback
            if (victim.level() instanceof ServerLevel sl) {
                SoundEvent hit = speedBps > ramThresholdBps * 2.0
                        ? SoundEvents.PLAYER_ATTACK_STRONG : SoundEvents.PLAYER_ATTACK_KNOCKBACK;
                sl.playSound(null, victim.getX(), victim.getY(), victim.getZ(),
                        hit, SoundSource.NEUTRAL, 1.0f, 0.9f);
                sl.sendParticles(ParticleTypes.CRIT, victim.getX(), victim.getEyeY(), victim.getZ(),
                        4, 0.2, 0.2, 0.2, 0.1);
            }
            MinecartNetwork.sendShake(cart, Math.min(damage / 20f, 0.6f));

            // Slight speed loss on the cart per mob hit (capped per tick)
            applyRamSpeedLoss(cart);
        }
    }

    /** {@code true} if {@code victim} is a pet owned by, or allied to, any of the riders. */
    private static boolean isRiderAlly(LivingEntity victim, List<Entity> riders) {
        for (Entity rider : riders) {
            if (victim instanceof TamableAnimal pet && rider instanceof LivingEntity livingRider
                    && pet.isOwnedBy(livingRider)) {
                return true;
            }
            if (victim.isAlliedTo(rider)) return true;
        }
        return false;
    }

    // ─── Mount speed gate ──────────────────────────────────────────────

    /**
     * Prevents living entities from boarding a minecart that is moving
     * at or above the ram threshold. At that speed the ram event takes
     * priority — entities should be knocked away, not sucked in.
     */
    @SubscribeEvent
    public static void onEntityMount(EntityMountEvent event) {
        if (!event.isMounting()) return;
        if (event.getLevel().isClientSide()) return;

        Entity vehicle = event.getEntityBeingMounted();
        if (!(vehicle instanceof AbstractMinecart cart)) return;

        Entity rider = event.getEntityMounting();
        // Players can always mount (interact) — the speed check is for mobs only
        if (rider instanceof Player) return;

        double speedBps = TrainManager.getSpeedBps(cart);
        if (speedBps >= MinecartOverhaulConfig.RAM_SPEED_THRESHOLD_BPS.get()) {
            event.setCanceled(true);
        }
    }

    // ─── Vehicle rider damage resistance ───────────────────────────────

    /**
     * Scales incoming damage for living entities currently riding a minecart
     * (or a boat, when {@code RIDER_RESISTANCE_INCLUDES_BOATS} is on) by
     * {@code RIDER_DAMAGE_MULTIPLIER}. The vehicle hull absorbs part of the
     * impact.  Damage that bypasses invulnerability (/kill, void) and
     * starvation / drowning is never reduced.
     */
    @SubscribeEvent
    public static void onLivingHurt(LivingHurtEvent event) {
        DamageSource source = event.getSource();
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)
                || source.is(DamageTypes.STARVE)
                || source.is(DamageTypes.DROWN)) {
            return;
        }

        LivingEntity entity = event.getEntity();
        Entity vehicle = entity.getVehicle();
        boolean resisted = vehicle instanceof AbstractMinecart
                || (vehicle instanceof Boat && MinecartOverhaulConfig.RIDER_RESISTANCE_INCLUDES_BOATS.get());
        if (resisted) {
            double multiplier = MinecartOverhaulConfig.RIDER_DAMAGE_MULTIPLIER.get();
            event.setAmount((float) (event.getAmount() * multiplier));
        }
    }
}
