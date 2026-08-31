package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Handles the high-speed crash system:
 * <ol>
 *   <li>Detect sudden velocity drops (ΔV) per tick</li>
 *   <li>Visual shake (via network packet)</li>
 *   <li>Cart durability damage</li>
 *   <li>Passenger eject + fling + damage when above safety speed</li>
 *   <li>Cart breaking when health reaches zero</li>
 * </ol>
 */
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
     *   <li>"Player was flung from a Minecart by RiderName" (if another player was piloting)</li>
     * </ul>
     */
    private static DamageSource minecartFlingSource(AbstractMinecart cart) {
        Entity rider = cart.getFirstPassenger();
        return new DamageSource(
                cart.level().registryAccess()
                        .registryOrThrow(Registries.DAMAGE_TYPE)
                        .getHolderOrThrow(MINECART_FLING),
                cart,   // directEntity  — the minecart
                rider   // causingEntity — player riding (null if empty)
        );
    }

    private CrashHandler() {}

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

        CompoundTag data = cart.getPersistentData();
        double currentSpeed = TrainManager.getHorizontalSpeed(cart); // blocks/tick
        double prevSpeed = data.getFloat(TrainManager.PREV_SPEED);

        // Store current speed for next tick comparison
        data.putFloat(TrainManager.PREV_SPEED, (float) currentSpeed);

        // ── Train member guard: only the lead cart triggers crashes ──
        // Non-lead carts in a train don't independently crash-detect;
        // their effects come from propagateCrashToTrain() instead.
        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        if (train.size() > 1) {
            AbstractMinecart lead = train.get(0);
            if (!lead.getUUID().equals(cart.getUUID())) {
                return; // not the lead cart — skip individual crash detection
            }
        }

        // Compute sudden speed drop
        double deltaV = prevSpeed - currentSpeed; // positive = deceleration
        double deltaVbps = deltaV * 20.0; // blocks/sec
        double prevSpeedBps = prevSpeed * 20.0;

        double threshold = MinecartOverhaulConfig.CRASH_DELTA_V_THRESHOLD.get();

        // Below 20 b/s, carts just "shunt" (stop naturally) — no shake.
        // This is now shake-only; eject + break is in tickBlockCollisionCrash.
        if (deltaVbps >= threshold && prevSpeedBps >= 20.0) {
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
    }

    /**
     * Main crash handler. Applies shake and passenger consequences.
     * <p>
     * Carts are NO LONGER destroyed by crashes - only player pickaxe hits or
     * creative-mode can break them. Crashes still cause visual shake and
     * passenger eject/damage above the safety threshold.
     *
     * @param cart         the minecart that crashed
     * @param deltaVbps    speed drop in blocks/sec
     * @param prevSpeedBps speed before the crash in blocks/sec
     */
    private static void onCrash(AbstractMinecart cart, double deltaVbps, double prevSpeedBps) {
        // Visual shake only — passenger eject + cart destruction are handled
        // exclusively by tickBlockCollisionCrash() when the cart physically
        // hits a wall block.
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

        // Fling direction = cart's last movement direction
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        Vec3 flingDir;
        if (hSpeed > 0.001) {
            flingDir = new Vec3(motion.x / hSpeed, 0, motion.z / hSpeed);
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

        living.setDeltaMovement(
                flingDir.x * flingSpeed,
                upwardKick,
                flingDir.z * flingSpeed
        );
        living.hurtMarked = true; // force client sync of the velocity

        // Apply crash damage via custom damage source so we get proper
        // death messages: "[Player] was flung from a Minecart"
        double dmgScale = MinecartOverhaulConfig.PASSENGER_DAMAGE_SCALE.get();
        double maxDmg = MinecartOverhaulConfig.MAX_PASSENGER_DAMAGE.get();
        float damage = (float) Math.min(deltaVbps * dmgScale, maxDmg);

        if (damage > 0) {
            living.hurt(minecartFlingSource(cart), damage);
        }
    }

    /**
     * Destroy the minecart, dropping items and cleaning up links.
     */
    public static void breakCart(AbstractMinecart cart) {
        if (!cart.isAlive()) return;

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

        int crashIndex = -1;
        for (int i = 0; i < train.size(); i++) {
            if (train.get(i).getUUID().equals(crashedCart.getUUID())) {
                crashIndex = i;
                break;
            }
        }
        if (crashIndex < 0) return;

        // Propagate backward from crash point
        for (int i = crashIndex + 1; i < train.size(); i++) {
            AbstractMinecart behind = train.get(i);
            int distance = i - crashIndex;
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
        if (!cart.isAlive()) return;

        CompoundTag data = cart.getPersistentData();
        double threshold = MinecartOverhaulConfig.BLOCK_CRASH_SPEED_THRESHOLD.get();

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

        if (prevSpeedBps < threshold) {
            return;
        }

        // Block verification: horizontalCollision can be set by entity
        // collisions too (e.g. large mobs kept solid via canCollideWith).
        // Only crash if there's an actual solid block adjacent to the cart.
        if (!hasAdjacentSolidBlock(cart)) {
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

        LOGGER.info("[OO Crash] Cart {} hit a wall at {} b/s — crash in {} ticks",
                cart.getId(), String.format("%.1f", prevSpeedBps), CRASH_DELAY_TICKS);
    }

    /**
     * Execute the actual crash after the delay has elapsed.
     */
    private static void executeCrash(AbstractMinecart cart, double prevSpeedBps) {
        if (!cart.isAlive()) return;

        // Crash sound — anvil place (single metallic clang)
        cart.level().playSound(null, cart.getX(), cart.getY(), cart.getZ(),
                SoundEvents.ANVIL_PLACE, SoundSource.BLOCKS, 0.6f, 1.5f);

        // Eject + fling the passenger BEFORE breaking the cart.
        Entity passenger = cart.getFirstPassenger();
        if (passenger instanceof LivingEntity) {
            handlePassengerEject(cart, prevSpeedBps, prevSpeedBps);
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
     * Determines if the block the cart collided with is simply a normal
     * rail elevation (ascending rail going up one block).
     * <p>
     * Checks the block ahead at Y and Y+1 for rail blocks.
     */
    private static boolean isNormalRailElevation(AbstractMinecart cart) {
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        // Use travel direction to look ahead
        Vec3 dir;
        if (hSpeed > 0.01) {
            dir = new Vec3(motion.x / hSpeed, 0, motion.z / hSpeed);
        } else {
            dir = TrainManager.getCartForwardDir(cart);
        }

        BlockPos cartPos = cart.blockPosition();
        // Check the block 1 ahead at same level and 1 above
        BlockPos ahead     = cartPos.offset((int) Math.round(dir.x), 0, (int) Math.round(dir.z));
        BlockPos aheadUp   = ahead.above();

        BlockState stateAhead   = cart.level().getBlockState(ahead);
        BlockState stateAheadUp = cart.level().getBlockState(aheadUp);

        // If the block ahead+up is a rail, this is a normal ascending transition
        if (stateAheadUp.getBlock() instanceof BaseRailBlock) {
            return true;
        }

        // Also check if we're currently on an ascending rail shape
        BlockState currentRail = cart.level().getBlockState(cartPos);
        if (currentRail.getBlock() instanceof BaseRailBlock railBlock) {
            RailShape shape = currentRail.getValue(railBlock.getShapeProperty());
            if (isAscendingShape(shape)) {
                // On an ascending rail; if the block at ahead's Y+1 is air or a
                // rail, this is a slope — not a crash.
                if (stateAheadUp.isAir() || stateAheadUp.getBlock() instanceof BaseRailBlock) {
                    return true;
                }
            }
        }

        return false;
    }

    private static boolean isAscendingShape(RailShape shape) {
        return shape == RailShape.ASCENDING_NORTH
            || shape == RailShape.ASCENDING_SOUTH
            || shape == RailShape.ASCENDING_EAST
            || shape == RailShape.ASCENDING_WEST;
    }

    /**
     * Broad, direction-independent check for nearby rail elevation changes.
     * Returns {@code true} if the cart is on an ascending rail OR any of the
     * four cardinal neighbours (at Y or Y+1) contains a rail.
     * <p>
     * Used by {@link #tickCrashDetection} and
     * {@link TrainManager#onMinecartTick} to suppress false crash triggers
     * that happen when vanilla sets {@code horizontalCollision} during a
     * normal slope transition.
     */
    public static boolean isNearRailElevation(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        net.minecraft.world.level.Level level = cart.level();

        // Currently on an ascending rail?
        BlockState current = level.getBlockState(pos);
        if (current.getBlock() instanceof BaseRailBlock rb) {
            RailShape shape = current.getValue(rb.getShapeProperty());
            if (isAscendingShape(shape)) return true;
        }

        // Any cardinal neighbour at Y+1 has a rail? (ascending transition ahead)
        // Also check neighbour at same Y for ascending rails.
        // Also check neighbour at Y-1 for ascending rails (diagonal: cart
        // snapped to the top of a slope has the ascending rail at
        // neighbor.below(), which was previously a blind spot).
        for (BlockPos neighbor : new BlockPos[]{
                pos.north(), pos.south(), pos.east(), pos.west()}) {
            BlockState upState = level.getBlockState(neighbor.above());
            if (upState.getBlock() instanceof BaseRailBlock) return true;

            BlockState atNeighbor = level.getBlockState(neighbor);
            if (atNeighbor.getBlock() instanceof BaseRailBlock nrb) {
                RailShape s = atNeighbor.getValue(nrb.getShapeProperty());
                if (isAscendingShape(s)) return true;
            }

            BlockState belowNeighbor = level.getBlockState(neighbor.below());
            if (belowNeighbor.getBlock() instanceof BaseRailBlock bnrb) {
                RailShape s = belowNeighbor.getValue(bnrb.getShapeProperty());
                if (isAscendingShape(s)) return true;
            }
        }

        // Also check one block below — cart may already be at the top
        // of the ascending rail with blockPosition at Y+1
        BlockState below = level.getBlockState(pos.below());
        if (below.getBlock() instanceof BaseRailBlock brb) {
            RailShape s = below.getValue(brb.getShapeProperty());
            if (isAscendingShape(s)) return true;
        }

        // Two blocks below — cart at Y+1 on a flat rail, ascending rail
        // is at Y-1 (support block between them)
        BlockState below2 = level.getBlockState(pos.below().below());
        if (below2.getBlock() instanceof BaseRailBlock b2rb) {
            RailShape s = below2.getValue(b2rb.getShapeProperty());
            if (isAscendingShape(s)) return true;
        }

        return false;
    }

    /**
     * Returns {@code true} if there is at least one solid, non-rail block
     * adjacent to the cart at rail height (Y or Y+1).  Used to distinguish
     * genuine block collisions from entity-only collisions that also set
     * {@code horizontalCollision}.
     */
    private static boolean hasAdjacentSolidBlock(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        net.minecraft.world.level.Level level = cart.level();

        for (BlockPos neighbor : new BlockPos[]{
                pos.north(), pos.south(), pos.east(), pos.west()}) {
            // Check at rail height
            BlockState state = level.getBlockState(neighbor);
            if (isSolidObstruction(state, level, neighbor)) return true;

            // Check one block above (head-height obstructions)
            BlockPos up = neighbor.above();
            BlockState stateUp = level.getBlockState(up);
            if (isSolidObstruction(stateUp, level, up)) return true;
        }
        return false;
    }

    /** A block counts as a solid obstruction if it has a non-empty collision shape and is not a rail. */
    private static boolean isSolidObstruction(BlockState state, net.minecraft.world.level.Level level, BlockPos pos) {
        if (state.isAir()) return false;
        if (state.getBlock() instanceof BaseRailBlock) return false;
        return !state.getCollisionShape(level, pos).isEmpty();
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
     *
     * @param a              first cart in the collision
     * @param b              second cart in the collision
     * @param closingSpeedBps relative approach speed in blocks/sec (positive)
     * @param strengthA      collision strength of cart A
     * @param strengthB      collision strength of cart B
     */
    public static void onCartCollisionCrash(AbstractMinecart a, AbstractMinecart b,
                                             double closingSpeedBps,
                                             double strengthA, double strengthB) {
        if (a.level().isClientSide()) return;
        if (!a.isAlive() || !b.isAlive()) return;

        // Slope glue: suppress if either cart is near an elevation change
        if (isNearRailElevation(a) || isNearRailElevation(b)) return;
        if (GravityCoordinator.isCartOnOrNearSlope(a)) return;
        if (GravityCoordinator.isCartOnOrNearSlope(b)) return;

        LOGGER.info("[OO Crash] Cart {} and cart {} collided at {} b/s (strengths {} vs {})",
                a.getId(), b.getId(), String.format("%.1f", closingSpeedBps),
                String.format("%.1f", strengthA), String.format("%.1f", strengthB));

        double totalStrength = strengthA + strengthB;
        if (totalStrength < 0.01) totalStrength = 1.0;
        double disparity = Math.abs(strengthA - strengthB) / totalStrength;

        // Crash sound at the midpoint between the two carts
        double midX = (a.getX() + b.getX()) / 2.0;
        double midY = (a.getY() + b.getY()) / 2.0;
        double midZ = (a.getZ() + b.getZ()) / 2.0;
        a.level().playSound(null, midX, midY, midZ,
                SoundEvents.ANVIL_PLACE, SoundSource.BLOCKS, 0.8f, 0.8f);

        if (disparity < 0.15) {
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
        }
    }

    /**
     * Crash a single cart: eject + fling passenger, then break the cart
     * (and its entire train if linked).
     */
    private static void crashSingleCart(AbstractMinecart cart, double impactSpeedBps) {
        if (!cart.isAlive()) return;

        // Eject + fling the passenger before breaking
        Entity passenger = cart.getFirstPassenger();
        if (passenger instanceof LivingEntity) {
            handlePassengerEject(cart, impactSpeedBps, impactSpeedBps);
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
     * Order: the contact cart first, then the carts behind it (away from
     * the wall), then the carts in front (toward the wall). This gives the
     * visual effect of the train crumpling from the contact point.
     */
    private static void dominoBreakTrain(AbstractMinecart contactCart, List<AbstractMinecart> train, double prevSpeedBps) {
        // Find index of the contact cart
        int contactIdx = -1;
        for (int i = 0; i < train.size(); i++) {
            if (train.get(i).getUUID().equals(contactCart.getUUID())) {
                contactIdx = i;
                break;
            }
        }
        if (contactIdx < 0) {
            crashBreakCart(contactCart);
            return;
        }

        // Build domino order: contact first, then expanding outward
        List<AbstractMinecart> dominoOrder = new ArrayList<>();
        dominoOrder.add(train.get(contactIdx));

        int behind = contactIdx + 1;
        int ahead  = contactIdx - 1;
        while (behind < train.size() || ahead >= 0) {
            if (behind < train.size()) {
                dominoOrder.add(train.get(behind));
                behind++;
            }
            if (ahead >= 0) {
                dominoOrder.add(train.get(ahead));
                ahead--;
            }
        }

        // Break each cart with a staggered server-side delay via a scheduled task.
        // We can't literally delay in the tick, so we break them all immediately
        // but eject passengers from later carts and play staggered sounds.
        // The actual visual "domino" comes from the particle spreading outward.
        for (int i = 0; i < dominoOrder.size(); i++) {
            AbstractMinecart cart = dominoOrder.get(i);
            if (!cart.isAlive()) continue;

            // Eject passengers before breaking (use pre-collision speed
            // attenuated by distance from the contact point)
            Entity passenger = cart.getFirstPassenger();
            if (passenger instanceof LivingEntity) {
                double attenuation = 1.0 / (1.0 + i); // contact=1.0, next=0.5, etc.
                handlePassengerEject(cart, prevSpeedBps * attenuation, prevSpeedBps * attenuation);
            }

            crashBreakCart(cart);
        }
    }

    /**
     * Break a single cart with the crash effect: anvil particles, sound,
     * chain drops, and entity destruction.
     */
    private static void crashBreakCart(AbstractMinecart cart) {
        if (!cart.isAlive()) return;

        // Anvil block-break particles covering the cart's bounding box
        spawnAnvilParticles(cart);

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
    private static void spawnAnvilParticles(AbstractMinecart cart) {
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
        serverLevel.sendParticles(particle, cx, cy, cz, 40,
                xSpread, ySpread, zSpread, 0.05);
    }
}
