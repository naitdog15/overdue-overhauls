package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.events.MinecartCollisionHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Collections;

/**
 * Handles the high-speed crash system:
 * <ol>
 *   <li>Detect sudden velocity drops (ΔV) per tick and shake the cart</li>
 *   <li>Wall crashes: a swept block probe confirms a real wall, then the
 *       passenger is ejected + flung and the whole train breaks in a domino</li>
 *   <li>Cart-cart and heavy-entity impacts reuse the same crash treatment</li>
 * </ol>
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class CrashHandler {

    private static final Logger LOGGER = LogUtils.getLogger();

    // ─── Custom damage type for crash fling death messages ─────────────

    /** ResourceKey for the data-driven {@code overdueoverhauls:minecart_fling} damage type. */
    public static final ResourceKey<DamageType> MINECART_FLING =
            ResourceKey.create(Registries.DAMAGE_TYPE,
                    new ResourceLocation(OverdueOverhauls.MODID, "minecart_fling"));

    /**
     * Build a DamageSource that credits the minecart so death messages read:
     * <ul>
     *   <li>"Player was flung from a Minecart"</li>
     *   <li>"Player was flung from a Minecart by RiderName" (if another rider remains aboard)</li>
     * </ul>
     *
     * @param causing another remaining rider, or {@code null}; never the victim
     */
    private static DamageSource minecartFlingSource(AbstractMinecart cart, Entity causing) {
        return new DamageSource(
                cart.level().registryAccess()
                        .registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(MINECART_FLING),
                cart,   // directEntity  — the minecart
                causing // causingEntity — another rider, or null
        );
    }

    private CrashHandler() {}

    // ─── Transient state ───────────────────────────────────────────────

    /** Last horizontal motion direction (unit vector) per cart, for the wall probe. */
    private static final Map<UUID, MotionDir> LAST_MOTION_DIR = new HashMap<>();

    /** Mutable horizontal unit direction, updated in place so tracking allocates nothing per tick. */
    private static final class MotionDir {
        double x;
        double z;
    }

    /** Distance (blocks) the wall probe sweeps the cart box along its last motion direction. */
    private static final double WALL_PROBE_DISTANCE = 0.2;

    /** A cart of a crashed train waiting for its staggered break. */
    private record PendingBreak(AbstractMinecart cart, long dueTick, float pitchStep, float speedBps) {}

    /** Staggered domino breaks still to run (server thread only). */
    private static final List<PendingBreak> PENDING = new ArrayList<>();

    /** Carts queued in {@link #PENDING}; identity-keyed, they no longer crash, move or accelerate. */
    private static final Set<AbstractMinecart> DOOMED = Collections.newSetFromMap(new IdentityHashMap<>());

    /** Most staggered crash sounds one drained train may play. */
    private static final int MAX_STAGGER_SOUNDS = 6;

    /** {@code true} while {@code c} is queued for a staggered domino break. */
    public static boolean isDoomed(AbstractMinecart c) {
        return !DOOMED.isEmpty() && DOOMED.contains(c);
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        LAST_MOTION_DIR.clear();
        PENDING.clear();
        DOOMED.clear();
        TrainCollisionResolver.clearAll();
        MinecartCollisionHandler.clearTransient();
    }

    /** Break the queued domino carts whose delay has elapsed. */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || PENDING.isEmpty()) return;

        List<PendingBreak> due = null;
        for (Iterator<PendingBreak> it = PENDING.iterator(); it.hasNext(); ) {
            PendingBreak pb = it.next();
            AbstractMinecart cart = pb.cart();
            if (!cart.isAlive() || cart.isRemoved()) {
                it.remove();
                DOOMED.remove(cart);
                continue;
            }
            if (cart.level().getGameTime() >= pb.dueTick()) {
                it.remove();
                if (due == null) due = new ArrayList<>();
                due.add(pb);
            }
        }
        if (due == null) return;

        for (PendingBreak pb : due) {
            AbstractMinecart cart = pb.cart();
            DOOMED.remove(cart);
            if (!cart.isAlive() || cart.isRemoved() || !(cart.level() instanceof ServerLevel level)) continue;
            if (pb.pitchStep() >= 0f) {
                playCrashSound(level, cart.getX(), cart.getY(), cart.getZ(), pb.speedBps(), 0.35f, pb.pitchStep());
            }
            crashBreakCart(cart);
        }
    }

    /**
     * Crash clang scaled by impact speed; above 36 b/s a dull explosion thump rides on top.
     *
     * @param volumeScale 1 for a full crash, lower for the follower carts of a domino
     */
    private static void playCrashSound(ServerLevel level, double x, double y, double z,
                                       double speedBps, float volumeScale) {
        playCrashSound(level, x, y, z, speedBps, volumeScale, 0f);
    }

    private static void playCrashSound(ServerLevel level, double x, double y, double z,
                                       double speedBps, float volumeScale, float pitchDrop) {
        float volume = (float) Math.min(Math.max(0.5 + speedBps / 48.0, 0.5), 1.5) * volumeScale;
        float pitch = (float) Math.min(Math.max(1.3 - speedBps / 80.0, 0.6), 1.3) - pitchDrop;
        level.playSound(null, x, y, z, SoundEvents.ANVIL_LAND, SoundSource.NEUTRAL, volume, Math.max(pitch, 0.5f));
        if (speedBps > 36.0) {
            level.playSound(null, x, y, z, SoundEvents.GENERIC_EXPLODE, SoundSource.NEUTRAL, 0.3f * volumeScale, 1.6f);
        }
    }

    /** Camera-shake every player riding {@code cart}, keyed to the player so it outlives the dismount. */
    private static void shakePlayerPassengers(AbstractMinecart cart, double impactSpeedBps) {
        float intensity = Math.min((float) impactSpeedBps / 30f, 1.5f);
        for (Entity p : cart.getPassengers()) {
            if (p instanceof ServerPlayer sp) MinecartNetwork.sendShakeToPlayer(sp, intensity);
        }
    }

    /** Shake the riders, then eject + fling the first passenger. */
    private static void ejectWithShake(AbstractMinecart cart, double impactSpeedBps) {
        shakePlayerPassengers(cart, impactSpeedBps);
        handlePassengerEject(cart, impactSpeedBps, impactSpeedBps);
    }

    @SubscribeEvent
    public static void onEntityLeave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide()) return;
        if (event.getEntity() instanceof AbstractMinecart) {
            LAST_MOTION_DIR.remove(event.getEntity().getUUID());
        }
    }

    /**
     * {@code true} if this cart has a wall-crash countdown running (a crash is
     * about to fire).  Used by {@link TrainCollisionResolver} so a cart-cart
     * crash does not race a pending wall crash in the same train.
     */
    public static boolean hasPendingBlockCrash(AbstractMinecart cart) {
        return cart.getPersistentData().getInt(BLOCK_CRASH_COUNTDOWN) > 0;
    }

    /**
     * Called every server tick for each loaded minecart, AFTER movement.
     * Compares current speed to last tick's speed to detect crashes.
     * <p>
     * For carts that are part of a train, only the <b>lead cart</b>
     * (front-most in the train order) processes crash detection.
     * Non-lead carts only receive propagated effects from
     * {@link #propagateCrashToTrain}.
     */
    public static void tickCrashDetection(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;
        if (!cart.isAlive()) return; // already destroyed by tickBlockCollisionCrash
        if (isDoomed(cart)) return;

        CompoundTag data = cart.getPersistentData();
        double currentSpeed = TrainManager.getHorizontalSpeed(cart); // blocks/tick
        double prevSpeed = data.getFloat(TrainManager.PREV_SPEED);

        // Parked cart that was already parked last tick: nothing to store, no speed drop to
        // detect (this method keeps no countdowns; those live in tickBlockCollisionCrash).
        if (currentSpeed == 0.0 && prevSpeed == 0.0) return;

        // Store current speed for next tick comparison (also read by the wall crash)
        data.putFloat(TrainManager.PREV_SPEED, (float) currentSpeed);

        // Shake propagation only matters for linked trains.
        if (!TrainManager.hasFrontLink(cart) && !TrainManager.hasBackLink(cart)) {
            return;
        }

        // Compute sudden speed drop BEFORE the train lookup — most ticks have none.
        double deltaV = prevSpeed - currentSpeed; // positive = deceleration
        double deltaVbps = deltaV * 20.0; // blocks/sec
        double prevSpeedBps = prevSpeed * 20.0;

        double threshold = MinecartOverhaulConfig.CRASH_DELTA_V_THRESHOLD.get();

        // Below 20 b/s, carts just "shunt" (stop naturally) — no shake.
        // This is now shake-only; eject + break is in tickBlockCollisionCrash.
        if (deltaVbps < threshold || prevSpeedBps < 20.0) {
            return;
        }

        // ── Train member guard: only the lead cart triggers crashes ──
        // Non-lead carts in a train don't independently crash-detect;
        // their effects come from propagateCrashToTrain() instead.
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        if (train.size() > 1) {
            // Lead = the physically foremost cart; with no cart moving, fall back to list index 0.
            AbstractMinecart first = train.get(0);
            AbstractMinecart last = train.get(train.size() - 1);
            boolean lead = DirectionController.isAtFront(cart, train)
                    || (cart == first && !DirectionController.isAtFront(last, train));
            if (!lead) {
                return; // not the lead cart — skip individual crash detection
            }
        }

        // Slope glue: if any cart in the train is on or near a slope,
        // the ΔV is likely from elevation change, not a real crash.
        if (train.size() > 1 && GravityCoordinator.isTrainOnSlope(train)) {
            return;
        }
        if (GravityCoordinator.isCartOnOrNearSlope(cart)) {
            return;
        }
        onCrash(cart, deltaVbps, prevSpeedBps);
    }

    /**
     * Delta-V crash handler: visual shake for the lead cart and, attenuated,
     * for the carts behind it.  Ejecting and breaking is done by the wall /
     * cart-cart / entity crash paths, not here.
     *
     * @param cart         the minecart that crashed
     * @param deltaVbps    speed drop in blocks/sec
     * @param prevSpeedBps speed before the crash in blocks/sec
     */
    private static void onCrash(AbstractMinecart cart, double deltaVbps, double prevSpeedBps) {
        float shakeIntensity = (float) Math.min(deltaVbps / 20.0, 1.5);
        MinecartNetwork.sendShake(cart, shakeIntensity);

        // Propagate shake to linked carts
        propagateCrashToTrain(cart, deltaVbps, prevSpeedBps);
    }

    /**
     * Eject, fling, and damage the passenger riding this cart.
     * <p>
     * The fling is intentionally dramatic — the passenger is launched in a
     * high arc like a catapult, with speed proportional to the cart's
     * pre-collision velocity. At the configured max speed (36 b/s) the
     * passenger reaches roughly 5–6 blocks upward and ~10 blocks forward.
     */
    private static void handlePassengerEject(AbstractMinecart cart, double deltaVbps, double prevSpeedBps) {
        Entity passenger = cart.getFirstPassenger();
        if (!(passenger instanceof LivingEntity living)) return;

        // Eject the passenger
        living.stopRiding();

        // Another remaining rider may be credited for the fling; never the victim.
        Entity causing = null;
        for (Entity other : cart.getPassengers()) {
            if (other != living) {
                causing = other;
                break;
            }
        }

        // Fling direction = cart's last movement direction
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        Vec3 flingDir;
        MotionDir lastDir = LAST_MOTION_DIR.get(cart.getUUID());
        if (hSpeed > 0.001) {
            flingDir = new Vec3(motion.x / hSpeed, 0, motion.z / hSpeed);
        } else if (lastDir != null) {
            flingDir = new Vec3(lastDir.x, 0, lastDir.z);
        } else {
            // Fallback: use the registered travel direction (immune to collision)
            net.minecraft.core.Direction travelDir = DirectionController.getRegisteredDirection(cart);
            flingDir = new Vec3(travelDir.getStepX(), 0, travelDir.getStepZ());
            double len = flingDir.length();
            if (len > 0.001) {
                flingDir = new Vec3(flingDir.x / len, 0, flingDir.z / len);
            } else {
                // Last-resort fallback: passenger look direction
                float yaw = living.getYRot();
                double rad = Math.toRadians(yaw);
                flingDir = new Vec3(-Math.sin(rad), 0, Math.cos(rad));
            }
        }

        double ejectScale = MinecartOverhaulConfig.EJECT_VELOCITY_SCALE.get();
        double flingSpeed = (prevSpeedBps / 20.0) * ejectScale; // blocks/tick

        // Catapult arc: strong upward launch proportional to speed.
        // At 36 b/s (flingSpeed ~1.44 bpt) → upwardKick ≈ 0.9 → roughly 5 blocks up.
        double upwardKick = Math.min(flingSpeed * 0.6, 1.2);

        // Apply crash damage via custom damage source so we get proper
        // death messages: "[Player] was flung from a Minecart".
        // hurt() FIRST: its knockback would otherwise overwrite the fling arc.
        double dmgScale = MinecartOverhaulConfig.PASSENGER_DAMAGE_SCALE.get();
        double maxDmg = MinecartOverhaulConfig.MAX_PASSENGER_DAMAGE.get();
        // The rider is already unseated, so the vehicle-gated rider multiplier cannot apply: scale here.
        float damage = (float) (Math.min(deltaVbps * dmgScale, maxDmg)
                * MinecartOverhaulConfig.RIDER_DAMAGE_MULTIPLIER.get());

        if (damage > 0) {
            living.hurt(minecartFlingSource(cart, causing), damage);
        }

        living.setDeltaMovement(
                flingDir.x * flingSpeed,
                upwardKick,
                flingDir.z * flingSpeed
        );
        living.hurtMarked = true; // force client sync of the velocity
    }

    /**
     * Destroy the minecart, dropping items and cleaning up links.
     */
    public static void breakCart(AbstractMinecart cart) {
        if (!cart.isAlive()) return;

        // Short break effect: item-break snap and a small puff of anvil fragments
        if (cart.level() instanceof ServerLevel sl) {
            sl.playSound(null, cart.getX(), cart.getY(), cart.getZ(),
                    SoundEvents.ITEM_BREAK, SoundSource.BLOCKS, 0.5f, 1.0f);
            spawnAnvilParticles(cart, 10);
        }

        // Drop chain items if linked
        TrainManager.dropChainsForBrokenCart(cart);

        // Drop the minecart item itself (vanilla handles most drops, but we
        // call destroy to be consistent with vanilla behaviour).
        // The cart's own destroy() drops the appropriate item.
        cart.destroy(cart.damageSources().generic());
    }

    /**
     * When the lead cart in a train crashes, propagate visual shake and
     * passenger eject to follower carts. No HP damage is applied -
     * carts can only be broken by player pickaxe hits or creative mode.
     * <p>
     * Effects attenuate with distance from the crash point.
     */
    private static void propagateCrashToTrain(AbstractMinecart crashedCart, double deltaVbps, double prevSpeedBps) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(crashedCart);

        int crashIndex = indexOfCart(train, crashedCart);
        if (crashIndex < 0) return;

        // Propagate backward from crash point (away from the lead cart, whichever end it is)
        int step = crashIndex > 0 && crashIndex == train.size() - 1 ? -1 : 1;
        for (int i = crashIndex + step; i >= 0 && i < train.size(); i += step) {
            AbstractMinecart behind = train.get(i);
            int distance = Math.abs(i - crashIndex);
            double attenuation = 1.0 / (1.0 + distance); // 1/2, 1/3, 1/4 ...
            double propagatedDeltaV = deltaVbps * attenuation * 0.5;

            if (propagatedDeltaV < MinecartOverhaulConfig.CRASH_DELTA_V_THRESHOLD.get() * 0.5) {
                break; // too weak to matter
            }

            // Visual shake only - no eject (eject is block-crash only)
            float shakeIntensity = (float) Math.min(propagatedDeltaV / 20.0, 1.0);
            MinecartNetwork.sendShake(behind, shakeIntensity);
        }
    }

    /** Index of {@code cart} in {@code train} by reference (UUID fallback), or -1. */
    private static int indexOfCart(List<AbstractMinecart> train, AbstractMinecart cart) {
        for (int i = 0; i < train.size(); i++) {
            if (train.get(i) == cart) return i;
        }
        UUID id = cart.getUUID();
        for (int i = 0; i < train.size(); i++) {
            if (train.get(i).getUUID().equals(id)) return i;
        }
        return -1;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Block obstruction crash  (high-speed → cart destruction)
    // ════════════════════════════════════════════════════════════════════

    /** Countdown ticks until crash fires (0 = not pending). */
    private static final String BLOCK_CRASH_COUNTDOWN = "OO_BlockCrashCountdown";
    /** Speed captured at detection time, preserved across the delay. */
    private static final String BLOCK_CRASH_SPEED     = "OO_BlockCrashSpeed";
    /** Ticks to wait after initial detection so the client position catches
     *  up with the server (at high speed the client interpolation lags). */
    private static final int CRASH_DELAY_TICKS = 2;

    /**
     * Called every server tick for each minecart.  Detects when a cart
     * travelling in the orange/red speed zone of the speed bar hits a
     * solid block that obstructs the track (not a normal rail elevation).
     * <p>
     * If the cart is part of a train the entire train is destroyed in a
     * front-to-back domino sequence starting from the cart that made contact.
     */
    public static void tickBlockCollisionCrash(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;
        if (!cart.isAlive()) {
            LAST_MOTION_DIR.remove(cart.getUUID());
            return;
        }
        if (isDoomed(cart)) return;

        // Track the last horizontal motion direction for the wall probe.  By the time a
        // wall hit is detected vanilla has already zeroed the velocity, so the direction
        // must come from earlier ticks.
        Vec3 mv = cart.getDeltaMovement();
        double mvH = Math.sqrt(mv.x * mv.x + mv.z * mv.z);
        if (mvH > 0.01) {
            UUID id = cart.getUUID();
            MotionDir dir = LAST_MOTION_DIR.get(id);
            if (dir == null) {
                dir = new MotionDir();
                LAST_MOTION_DIR.put(id, dir);
            }
            dir.x = mv.x / mvH;
            dir.z = mv.z / mvH;
        }

        CompoundTag data = cart.getPersistentData();

        // ── Pending countdown: tick down and fire when it reaches 0 ──
        int countdown = data.getInt(BLOCK_CRASH_COUNTDOWN);
        if (countdown > 0) {
            countdown--;
            data.putInt(BLOCK_CRASH_COUNTDOWN, countdown);
            if (countdown == 0) {
                // Re-validate: if the cart moved onto a slope during the
                // delay, this was a false positive from a slope transition.
                if (isNearRailElevation(cart)) {
                    data.remove(BLOCK_CRASH_SPEED);
                    return;
                }
                double storedSpeed = data.getFloat(BLOCK_CRASH_SPEED) * 20.0;
                data.remove(BLOCK_CRASH_SPEED);
                executeCrash(cart, storedSpeed);
            }
            return; // while counting down, skip new detection
        }

        // ── New detection ──
        if (!cart.horizontalCollision) {
            return;
        }

        // Use PREV_SPEED because by the time we run, Minecraft has already
        // zeroed the velocity from the wall collision.
        double prevSpeedBps = data.getFloat(TrainManager.PREV_SPEED) * 20.0;

        if (prevSpeedBps < MinecartOverhaulConfig.BLOCK_CRASH_SPEED_THRESHOLD.get()) {
            return;
        }

        // Block verification: horizontalCollision can be set by entity
        // collisions too (e.g. large mobs kept solid via canCollideWith).
        // Only crash if a block (never an entity) is in the way.
        if (!isWallAhead(cart)) {
            return;
        }

        // Elevation check: ascending rail transitions are not crashes.
        // Use the broad isNearRailElevation (direction-independent) because by
        // this point vanilla may have already zeroed the cart's velocity, making
        // the direction-dependent check unreliable.
        if (isNearRailElevation(cart)) {
            return;
        }

        // Train slope glue: if ANY cart in the train is on or near a slope,
        // the horizontalCollision is likely from the elevation step, not a wall.
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        if (train.size() > 1 && GravityCoordinator.isTrainOnSlope(train)) {
            return;
        }

        // Store the pre-collision speed and start the countdown.
        // The delay lets the client position interpolate to the wall
        // so the crash visually happens at the block, not mid-track.
        data.putFloat(BLOCK_CRASH_SPEED, (float)(prevSpeedBps / 20.0));
        data.putInt(BLOCK_CRASH_COUNTDOWN, CRASH_DELAY_TICKS);

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[OO Crash] Cart {} hit a wall at {} b/s — crash in {} ticks",
                    cart.getId(), String.format("%.1f", prevSpeedBps), CRASH_DELAY_TICKS);
        }
    }

    /**
     * Execute the actual crash after the delay has elapsed.
     */
    private static void executeCrash(AbstractMinecart cart, double prevSpeedBps) {
        if (!cart.isAlive()) return;

        // Crash sound scaled by the impact speed
        if (cart.level() instanceof ServerLevel sl) {
            playCrashSound(sl, cart.getX(), cart.getY(), cart.getZ(), prevSpeedBps, 1.0f);
        }

        // Eject + fling the passenger BEFORE breaking the cart.
        Entity passenger = cart.getFirstPassenger();
        if (passenger instanceof LivingEntity) {
            ejectWithShake(cart, prevSpeedBps);
        }

        // Get train before breaking anything
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);

        if (train.size() <= 1) {
            crashBreakCart(cart);
        } else {
            dominoBreakTrain(cart, train, prevSpeedBps);
        }
    }

    /**
     * Crash treatment for a heavy-entity impact (iron golem, ravager, ...) at
     * or above the large-entity break speed.  At or above the block-crash speed it
     * is identical to a wall crash, applied immediately with {@code cart} as the
     * domino origin: anvil sound, particles, passenger eject/fling and the train
     * domino.  Below that speed only the contact cart is destroyed (sound,
     * particles, chain drops), so a slow golem cannot wipe out a whole train.
     *
     * @param cart     the cart that hit the entity
     * @param speedBps the cart's speed at impact, blocks/sec
     */
    public static void crashFromEntityImpact(AbstractMinecart cart, double speedBps) {
        if (cart.level().isClientSide()) return;
        if (isDoomed(cart)) return;
        if (speedBps < MinecartOverhaulConfig.BLOCK_CRASH_SPEED_THRESHOLD.get()) {
            // Below wall-crash speed a heavy mob only wrecks the cart it touched:
            // no passenger fling and no train domino (matches the old breakCart behaviour).
            if (!cart.isAlive()) return;
            if (cart.level() instanceof ServerLevel sl) {
                playCrashSound(sl, cart.getX(), cart.getY(), cart.getZ(), speedBps, 1.0f);
            }
            shakePlayerPassengers(cart, speedBps);
            crashBreakCart(cart);
            return;
        }
        executeCrash(cart, speedBps);
    }

    private static final Direction[] HORIZONTALS = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};

    /** Direction an ascending rail shape rises toward, or {@code null} for any other shape. */
    private static Direction risingDirection(RailShape shape) {
        return switch (shape) {
            case ASCENDING_NORTH -> Direction.NORTH;
            case ASCENDING_SOUTH -> Direction.SOUTH;
            case ASCENDING_EAST -> Direction.EAST;
            case ASCENDING_WEST -> Direction.WEST;
            default -> null;
        };
    }

    /**
     * Broad, direction-independent check for nearby rail elevation changes.
     * Returns {@code true} if the cart is on an ascending rail, or an ascending
     * rail sits at a cardinal neighbour (Y, Y+1 or Y-1), or one or two blocks
     * below the cart.  A plain (flat) rail at {@code neighbour.above()} only
     * counts when the cart's own rail is ascending and rises toward that neighbour.
     * <p>
     * Used by {@link #tickCrashDetection} and
     * {@link TrainManager#onMinecartTick} to suppress false crash triggers
     * that happen when vanilla sets {@code horizontalCollision} during a
     * normal slope transition.
     */
    public static boolean isNearRailElevation(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        Level level = cart.level();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();

        // Currently on an ascending rail?
        if (RailQueries.isAscending(level.getBlockState(pos))) return true;

        // Direction the cart's own (ascending) rail rises toward, if any.
        Direction rising = null;
        BlockState own = RailQueries.railState(cart);
        if (own != null && RailQueries.isAscending(own) && own.getBlock() instanceof BaseRailBlock orb) {
            rising = risingDirection(own.getValue(orb.getShapeProperty()));
        }

        for (Direction d : HORIZONTALS) {
            // Neighbour at Y+1: only an ascending rail, or any rail when our own
            // rail rises toward this neighbour (ascending transition ahead).
            BlockState upState = level.getBlockState(m.set(pos).move(d).move(Direction.UP));
            if (RailQueries.isAscending(upState)) return true;
            if (rising == d && upState.getBlock() instanceof BaseRailBlock) return true;

            // Neighbour at the same Y.
            if (RailQueries.isAscending(level.getBlockState(m.set(pos).move(d)))) return true;

            // Neighbour at Y-1 (cart snapped to the top of a slope).
            if (RailQueries.isAscending(level.getBlockState(m.set(pos).move(d).move(Direction.DOWN)))) return true;
        }

        // One block below — cart may already be at the top of the ascending rail
        // with blockPosition at Y+1.
        if (RailQueries.isAscending(level.getBlockState(m.set(pos).move(Direction.DOWN)))) return true;

        // Two blocks below — cart at Y+1 on a flat rail, ascending rail is at Y-1.
        return RailQueries.isAscending(level.getBlockState(m.set(pos).move(Direction.DOWN, 2)));
    }

    /**
     * Swept wall probe: moves the cart's box a short step along its last
     * horizontal motion direction and reports whether any <i>block</i>
     * collision shape is hit.  Entities are ignored, so a player or another
     * cart standing in a tunnel is not a wall.
     */
    private static boolean isWallAhead(AbstractMinecart cart) {
        MotionDir last = LAST_MOTION_DIR.get(cart.getUUID());
        double dirX;
        double dirZ;
        if (last != null) {
            dirX = last.x;
            dirZ = last.z;
        } else {
            Vec3 fwd = TrainManager.getCartForwardDir(cart);
            double len = Math.sqrt(fwd.x * fwd.x + fwd.z * fwd.z);
            if (len < 0.001) return false;
            dirX = fwd.x / len;
            dirZ = fwd.z / len;
        }
        AABB box = cart.getBoundingBox().move(dirX * WALL_PROBE_DISTANCE, 0, dirZ * WALL_PROBE_DISTANCE);
        return cart.level().getBlockCollisions(cart, box).iterator().hasNext();
    }

    // ════════════════════════════════════════════════════════════════════
    //  Cart-to-cart high-speed collision crash
    // ════════════════════════════════════════════════════════════════════

    /**
     * Called by {@link TrainCollisionResolver} when two carts collide and
     * their relative approach speed exceeds the crash threshold.
     * <p>
     * The weaker cart (lower collision strength) is destroyed with the
     * full crash treatment: passenger eject + fling, particles, sound,
     * and domino train break.  If the carts have very similar strength,
     * both are destroyed.
     * <p>
     * If either cart is on or near a slope the crash is suppressed — the
     * overlap is likely a benign elevation-transition artifact.
     * <p>
     * For a linked pair (same train) the whole train breaks regardless, so the
     * domino starts at {@code a}; callers pass the cart with the lower train
     * index (nearer the lead) first.
     *
     * @param a              first cart in the collision
     * @param b              second cart in the collision
     * @param closingSpeedBps relative approach speed in blocks/sec (positive)
     * @param strengthA      collision strength of cart A
     * @param strengthB      collision strength of cart B
     * @return {@code true} only if a crash was executed
     */
    public static boolean onCartCollisionCrash(AbstractMinecart a, AbstractMinecart b,
                                             double closingSpeedBps,
                                             double strengthA, double strengthB) {
        if (a.level().isClientSide()) return false;
        if (!a.isAlive() || !b.isAlive()) return false;
        if (isDoomed(a) || isDoomed(b)) return false;

        // Slope glue: suppress if either cart is near an elevation change
        if (isNearRailElevation(a) || isNearRailElevation(b)) return false;
        if (GravityCoordinator.isCartOnOrNearSlope(a)) return false;
        if (GravityCoordinator.isCartOnOrNearSlope(b)) return false;

        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[OO Crash] Cart {} and cart {} collided at {} b/s (strengths {} vs {})",
                    a.getId(), b.getId(), String.format("%.1f", closingSpeedBps),
                    String.format("%.1f", strengthA), String.format("%.1f", strengthB));
        }

        double totalStrength = strengthA + strengthB;
        if (totalStrength < 0.01) totalStrength = 1.0;
        double disparity = Math.abs(strengthA - strengthB) / totalStrength;

        // Crash sound at the midpoint between the two carts
        double midX = (a.getX() + b.getX()) / 2.0;
        double midY = (a.getY() + b.getY()) / 2.0;
        double midZ = (a.getZ() + b.getZ()) / 2.0;
        if (a.level() instanceof ServerLevel sl) {
            playCrashSound(sl, midX, midY, midZ, closingSpeedBps, 1.0f);
        }

        if (TrainCollisionResolver.areLinked(a, b)) {
            // Same train: the whole train breaks, domino origin = a (nearer the lead)
            crashSingleCart(a, closingSpeedBps);
        } else if (disparity < 0.15) {
            // Similar strength — both carts are destroyed
            crashSingleCart(a, closingSpeedBps);
            crashSingleCart(b, closingSpeedBps);
        } else {
            // The weaker cart takes the hit; the stronger cart survives
            // with a visual shake
            AbstractMinecart weaker = strengthA < strengthB ? a : b;
            AbstractMinecart stronger = strengthA < strengthB ? b : a;

            crashSingleCart(weaker, closingSpeedBps);

            // Stronger cart gets a shake and speed reduction
            float shakeIntensity = (float) Math.min(closingSpeedBps / 30.0, 1.2);
            MinecartNetwork.sendShake(stronger, shakeIntensity);

            // Bleed off some speed from the stronger cart
            Vec3 vel = stronger.getDeltaMovement();
            double slowFactor = Math.max(0.3, 1.0 - disparity);
            stronger.setDeltaMovement(vel.x * slowFactor, vel.y, vel.z * slowFactor);
            MotionGovernorFinalizer.markHardDecel(stronger);
        }
        return true;
    }

    /**
     * Crash a single cart: eject + fling passenger, then break the cart
     * (and its entire train if linked).
     */
    private static void crashSingleCart(AbstractMinecart cart, double impactSpeedBps) {
        if (!cart.isAlive()) return;

        // Eject + fling the passenger before breaking (riders get the crash shake first)
        Entity passenger = cart.getFirstPassenger();
        if (passenger instanceof LivingEntity) {
            ejectWithShake(cart, impactSpeedBps);
        }

        // If the cart is part of a train, domino-break the whole train
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        if (train.size() <= 1) {
            crashBreakCart(cart);
        } else {
            dominoBreakTrain(cart, train, impactSpeedBps);
        }
    }

    /**
     * Break a train in dominoes starting from the cart that hit the wall.
     * The contact cart breaks immediately.  Every other cart has its riders
     * ejected now (attenuated by chain distance), is then frozen and marked
     * doomed, and is queued to break {@code min(2 * distance, 10)} ticks later
     * (see {@link #onServerTick}), so the train visibly crumples outward from the
     * contact point: behind it first, then the carts in front of it.
     */
    private static void dominoBreakTrain(AbstractMinecart contactCart, List<AbstractMinecart> train, double prevSpeedBps) {
        // Find index of the contact cart
        int contactIdx = indexOfCart(train, contactCart);
        if (contactIdx < 0) {
            crashBreakCart(contactCart);
            return;
        }

        // Build domino order (as train indices): contact first, then expanding outward
        List<Integer> dominoOrder = new ArrayList<>(train.size());
        dominoOrder.add(contactIdx);

        int behind = contactIdx + 1;
        int ahead  = contactIdx - 1;
        while (behind < train.size() || ahead >= 0) {
            if (behind < train.size()) {
                dominoOrder.add(behind);
                behind++;
            }
            if (ahead >= 0) {
                dominoOrder.add(ahead);
                ahead--;
            }
        }

        int sounds = 0;
        for (int idx : dominoOrder) {
            AbstractMinecart cart = train.get(idx);
            if (!cart.isAlive() || DOOMED.contains(cart)) continue; // dead, or already queued

            // Eject passengers first, while the cart still carries its impact direction
            // (use pre-collision speed attenuated by chain distance from the contact point)
            int dist = Math.abs(idx - contactIdx);
            double attenuation = 1.0 / (1.0 + dist); // contact=1.0, neighbours=0.5, ...
            Entity passenger = cart.getFirstPassenger();
            if (passenger instanceof LivingEntity) {
                ejectWithShake(cart, prevSpeedBps * attenuation);
            }

            if (idx == contactIdx) {
                crashBreakCart(cart);
                continue;
            }

            // Freeze the cart and queue its break.
            Vec3 mv = cart.getDeltaMovement();
            cart.setDeltaMovement(0, mv.y, 0);
            CompoundTag data = cart.getPersistentData();
            data.putFloat(TrainManager.CRUISE_SPEED, 0f);
            data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
            MotionGovernorFinalizer.markHardDecel(cart);

            // Only the first few queued carts clang; the rest (-1) break silently.
            float pitchStep = sounds < MAX_STAGGER_SOUNDS ? 0.04f * sounds : -1f;
            if (pitchStep >= 0f) sounds++;

            DOOMED.add(cart);
            PENDING.add(new PendingBreak(cart,
                    cart.level().getGameTime() + Math.min(2L * dist, 10L),
                    pitchStep, (float) (prevSpeedBps * attenuation)));
        }
    }

    /**
     * Break a single cart with the crash effect: anvil particles, sound,
     * chain drops, and entity destruction.
     */
    private static void crashBreakCart(AbstractMinecart cart) {
        if (!cart.isAlive()) return;

        // Anvil block-break particles covering the cart's bounding box
        spawnAnvilParticles(cart, 40);

        // Drop chain items if linked
        TrainManager.dropChainsForBrokenCart(cart);

        // Destroy the cart entity (vanilla destroy drops the minecart item)
        cart.destroy(cart.damageSources().generic());
    }

    /**
     * Spawn anvil block-break particles across the minecart's bounding box.
     * Uses {@code ParticleTypes.BLOCK} with the anvil block state so the
     * fragments look like shattered metal.
     */
    private static void spawnAnvilParticles(AbstractMinecart cart, int count) {
        if (!(cart.level() instanceof ServerLevel serverLevel)) return;

        BlockState anvilState = Blocks.ANVIL.defaultBlockState();
        BlockParticleOption particle = new BlockParticleOption(ParticleTypes.BLOCK, anvilState);

        AABB box = cart.getBoundingBox();
        double cx = (box.minX + box.maxX) * 0.5;
        double cy = (box.minY + box.maxY) * 0.5;
        double cz = (box.minZ + box.maxZ) * 0.5;
        double xSpread = (box.maxX - box.minX) * 0.5;
        double ySpread = (box.maxY - box.minY) * 0.5;
        double zSpread = (box.maxZ - box.minZ) * 0.5;

        // Burst of particles filling the bounding box
        serverLevel.sendParticles(particle, cx, cy, cz, count,
                xSpread, ySpread, zSpread, 0.05);
    }
}
