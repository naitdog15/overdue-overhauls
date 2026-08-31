package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.SpeedLimitService;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsParams;
import com.temog.notminelegacy.overdueoverhauls.registry.OOSounds;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Central manager for the train / chaining system and minecart speed state.
 * <p>
 * Operates on data stored in each minecart's {@code getPersistentData()} CompoundTag.
 * All NBT keys are prefixed with {@code "OO_"} to avoid conflicts.
 * <p>
 * <h3>Data keys stored per AbstractMinecart:</h3>
 * <ul>
 *   <li>{@code OO_FrontLink}    — UUID of the cart ahead (serialised as two longs)</li>
 *   <li>{@code OO_BackLink}     — UUID of the cart behind</li>
 *   <li>{@code OO_CruiseSpeed}  — float, target cruise speed in blocks/tick</li>
 *   <li>{@code OO_CruiseActive} — boolean, whether cruise control is engaged</li>
 *   <li>{@code OO_IsAccel}      — boolean, W key held</li>
 *   <li>{@code OO_IsDecel}      — boolean, S key held</li>
 *   <li>{@code OO_CartHealth}   — float, remaining cart HP</li>
 *   <li>{@code OO_PrevSpeed}    — float, last tick's horizontal speed (blocks/tick) for ΔV crash detection</li>
 *   <li>{@code OO_TravelDir}   — int, registered travel direction as Direction.get2DDataValue (0=S, 1=W, 2=N, 3=E)</li>
 * </ul>
 */
public final class TrainManager {

    private static final Logger LOGGER = LogUtils.getLogger();

    // ─── NBT key constants ─────────────────────────────────────────────

    public static final String FRONT_LINK      = "OO_FrontLink";
    public static final String BACK_LINK       = "OO_BackLink";
    public static final String CRUISE_SPEED    = "OO_CruiseSpeed";
    public static final String CRUISE_ACTIVE   = "OO_CruiseActive";
    public static final String IS_ACCEL        = "OO_IsAccel";
    public static final String IS_DECEL        = "OO_IsDecel";
    /** How many consecutive ticks the brake has been held (for progressive braking). */
    public static final String BRAKE_TICKS     = "OO_BrakeTicks";
    public static final String CART_HEALTH     = "OO_CartHealth";
    public static final String PREV_SPEED      = "OO_PrevSpeed";
    public static final String HEALTH_INIT     = "OO_HealthInit";
    /** Encoded block position of the last powered rail that gave a speed boost. */
    public static final String LAST_BOOST_POS  = "OO_LastBoostPos";
    /** Previous tick X position for actual displacement tracking. */
    private static final String PREV_POS_X     = "OO_PrevPosX";
    /** Previous tick Z position for actual displacement tracking. */
    private static final String PREV_POS_Z     = "OO_PrevPosZ";
    /** Whether the S key (backward / soft reverse) is being held. */
    public static final String IS_BACKWARD     = "OO_IsBackward";
    private static final String WAS_REVERSING   = "OO_WasReversing";
    /** Consecutive ticks this cart has been off-rail (for derail chain break). */
    private static final String DERAIL_TICKS    = "OO_DerailTicks";

    /** Ticks a cart must be continuously off-rail before chains break. */
    private static final int DERAIL_GRACE_TICKS = 5;

    // ── Per-tick train-list cache ──────────────────────────────────────
    // Key = any cart UUID in the train, value = the full ordered train list.
    // All carts in the same train point to the same List instance.
    // Cleared at the start of each server tick and on any link change.
    private static final Map<UUID, List<AbstractMinecart>> TRAIN_CACHE = new HashMap<>();
    private static long trainCacheTick = Long.MIN_VALUE;

    private TrainManager() {}

    // ════════════════════════════════════════════════════════════════════
    //  Per-tick cache management
    // ════════════════════════════════════════════════════════════════════

    /**
     * Clear per-tick caches. Call once at the start of each server tick
     * before any per-cart processing.
     */
    public static void beginTick(long serverTick) {
        if (serverTick != trainCacheTick) {
            TRAIN_CACHE.clear();
            trainCacheTick = serverTick;
        }
    }

    /** Invalidate the train-list cache (call when links change). */
    static void invalidateTrainCache() {
        TRAIN_CACHE.clear();
    }

    // ════════════════════════════════════════════════════════════════════
    //  Health helpers
    // ════════════════════════════════════════════════════════════════════

    /** Ensure the cart has a health value initialised. */
    public static void ensureHealth(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        if (!data.getBoolean(HEALTH_INIT)) {
            data.putFloat(CART_HEALTH, (float) MinecartOverhaulConfig.CART_MAX_HEALTH.get().doubleValue());
            data.putBoolean(HEALTH_INIT, true);
        }
    }

    public static float getHealth(AbstractMinecart cart) {
        ensureHealth(cart);
        return cart.getPersistentData().getFloat(CART_HEALTH);
    }

    public static void setHealth(AbstractMinecart cart, float hp) {
        cart.getPersistentData().putFloat(CART_HEALTH, hp);
    }

    // ════════════════════════════════════════════════════════════════════
    // ════════════════════════════════════════════════════════════════════
    //  Link helpers
    // ════════════════════════════════════════════════════════════════════

    @Nullable
    public static UUID getFrontLink(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        return data.hasUUID(FRONT_LINK) ? data.getUUID(FRONT_LINK) : null;
    }

    @Nullable
    public static UUID getBackLink(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        return data.hasUUID(BACK_LINK) ? data.getUUID(BACK_LINK) : null;
    }

    public static void setFrontLink(AbstractMinecart cart, @Nullable UUID uuid) {
        CompoundTag data = cart.getPersistentData();
        if (uuid != null) {
            data.putUUID(FRONT_LINK, uuid);
        } else {
            data.remove(FRONT_LINK + "Most");
            data.remove(FRONT_LINK + "Least");
            data.remove(FRONT_LINK); // belt-and-suspenders
        }
    }

    public static void setBackLink(AbstractMinecart cart, @Nullable UUID uuid) {
        CompoundTag data = cart.getPersistentData();
        if (uuid != null) {
            data.putUUID(BACK_LINK, uuid);
        } else {
            data.remove(BACK_LINK + "Most");
            data.remove(BACK_LINK + "Least");
            data.remove(BACK_LINK); // belt-and-suspenders
        }
    }

    /** Resolve a UUID to a loaded minecart entity, or null. */
    @Nullable
    public static AbstractMinecart resolve(Level level, UUID uuid) {
        if (level instanceof ServerLevel sl) {
            Entity e = sl.getEntity(uuid);
            return e instanceof AbstractMinecart m ? m : null;
        }
        return null;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Linking / unlinking
    // ════════════════════════════════════════════════════════════════════

    /**
     * Attempt to link {@code front} → {@code back} (front pulls back).
     *
     * @return true if linking succeeded
     */
    public static boolean link(AbstractMinecart front, AbstractMinecart back) {
        if (front == back) return false;
        if (front.level() != back.level()) return false;

        // Cannot link carts that are off the rails
        if (!isOnRail(front) || !isOnRail(back)) return false;

        // Already linked in this direction?
        if (Objects.equals(getBackLink(front), back.getUUID())) return false;
        if (Objects.equals(getFrontLink(back), front.getUUID())) return false;

        // Already linked in the REVERSE direction? Prevent circular links.
        if (Objects.equals(getFrontLink(front), back.getUUID())) return false;
        if (Objects.equals(getBackLink(back), front.getUUID())) return false;

        // Check train length
        int trainLen = getTrainLength(front) + getTrainLength(back);
        if (trainLen > MinecartOverhaulConfig.MAX_TRAIN_LENGTH.get()) return false;

        // front's back slot must be free; back's front slot must be free
        if (getBackLink(front) != null || getFrontLink(back) != null) return false;

        setBackLink(front, back.getUUID());
        setFrontLink(back, front.getUUID());
        invalidateTrainCache();
        return true;
    }

    /**
     * Unlink the connection between {@code cart} and the cart behind it.
     *
     * @return true if something was unlinked
     */
    public static boolean unlinkBack(AbstractMinecart cart) {
        UUID backUUID = getBackLink(cart);
        if (backUUID == null) return false;

        AbstractMinecart back = resolve(cart.level(), backUUID);
        setBackLink(cart, null);
        if (back != null) {
            setFrontLink(back, null);
        }
        invalidateTrainCache();
        return true;
    }

    /**
     * Unlink the connection between {@code cart} and the cart in front of it.
     *
     * @return true if something was unlinked
     */
    public static boolean unlinkFront(AbstractMinecart cart) {
        UUID frontUUID = getFrontLink(cart);
        if (frontUUID == null) return false;

        AbstractMinecart front = resolve(cart.level(), frontUUID);
        setFrontLink(cart, null);
        if (front != null) {
            setBackLink(front, null);
        }
        invalidateTrainCache();
        return true;
    }

    /** Fully unlink a cart from all neighbours (both directions). Returns number of chains freed. */
    public static int unlinkAll(AbstractMinecart cart) {
        int freed = 0;
        if (unlinkFront(cart)) freed++;
        if (unlinkBack(cart)) freed++;
        return freed;
    }

    /** Drop chain items for every link that was on this cart. */
    public static void dropChainsForBrokenCart(AbstractMinecart cart) {
        if (!MinecartOverhaulConfig.RETURN_CHAIN_ON_BREAK.get()) return;
        int chains = unlinkAll(cart);
        for (int i = 0; i < chains; i++) {
            cart.spawnAtLocation(new ItemStack(Items.CHAIN));
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  Train traversal
    // ════════════════════════════════════════════════════════════════════

    /** Walk to the front-most cart of this train. */
    @Nullable
    public static AbstractMinecart getLeadCart(AbstractMinecart cart) {
        Set<UUID> visited = new HashSet<>();
        AbstractMinecart current = cart;
        while (current != null) {
            if (!visited.add(current.getUUID())) break; // cycle guard
            UUID frontUUID = getFrontLink(current);
            if (frontUUID == null) return current;
            AbstractMinecart next = resolve(current.level(), frontUUID);
            if (next == null) {
                // Front link is stale — clean it up
                setFrontLink(current, null);
                return current;
            }
            current = next;
        }
        return cart;
    }

    /** Build an ordered list of all carts in this train, from front to back. */
    public static List<AbstractMinecart> getTrainCarts(AbstractMinecart anyCartInTrain) {
        // Check per-tick cache
        UUID queryId = anyCartInTrain.getUUID();
        List<AbstractMinecart> cached = TRAIN_CACHE.get(queryId);
        if (cached != null) return cached;

        AbstractMinecart lead = getLeadCart(anyCartInTrain);
        if (lead == null) return List.of(anyCartInTrain);

        List<AbstractMinecart> train = new ArrayList<>();
        Set<UUID> visited = new HashSet<>();
        AbstractMinecart current = lead;
        while (current != null && visited.add(current.getUUID())) {
            train.add(current);
            UUID backUUID = getBackLink(current);
            if (backUUID == null) break;
            AbstractMinecart next = resolve(current.level(), backUUID);
            if (next == null) {
                // Stale back link — clean up
                setBackLink(current, null);
                break;
            }
            current = next;
        }

        // Cache for every cart in the train so subsequent lookups are O(1)
        for (AbstractMinecart c : train) {
            TRAIN_CACHE.put(c.getUUID(), train);
        }

        return train;
    }

    /** Count carts reachable from this cart (in both directions). */
    public static int getTrainLength(AbstractMinecart cart) {
        return getTrainCarts(cart).size();
    }

    // ════════════════════════════════════════════════════════════════════
    //  Acceleration / cruise input (called from network packet)
    // ════════════════════════════════════════════════════════════════════

    public static void setAccelInput(AbstractMinecart cart, boolean accel, boolean brake, boolean backward) {
        CompoundTag data = cart.getPersistentData();
        data.putBoolean(IS_ACCEL, accel);
        data.putBoolean(IS_DECEL, brake);
        data.putBoolean(IS_BACKWARD, backward);
        // Reset brake ticks when brake is released
        if (!brake) {
            data.putInt(BRAKE_TICKS, 0);
        }
    }

    // ════════════════════════════════════════════════════════════════════
    //  Per-tick logic  (called from MinecartTickHandler on server)
    // ════════════════════════════════════════════════════════════════════

    /**
     * Main per-tick update for a single minecart. Called once per server tick
     * for every loaded minecart.
     */
    public static void onMinecartTick(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;

        // ── Block collision: dead stop ──────────────────────────────────
        // If Entity.move() resolved a horizontal collision (wall at end of
        // track, block in the path, etc.) and the cart's post-collision
        // speed is near-zero, the cart hit a wall head-on.
        // Zero velocity and cruise, but PRESERVE prev-speed so that
        // CrashHandler.tickBlockCollisionCrash() can read the pre-collision
        // speed and decide whether to break the cart.
        //
        // SKIP if the cart is near an ascending rail — slope transitions
        // cause momentary horizontalCollision that resolves next tick.
        // In that case, restore velocity from cruise so the cart doesn't
        // rebound or stall.
        if (cart.horizontalCollision) {
            // Check both the individual cart AND the full train for slope context.
            boolean onSlope = CrashHandler.isNearRailElevation(cart);
            if (!onSlope) {
                List<AbstractMinecart> colTrain = getTrainCarts(cart);
                if (colTrain.size() > 1) {
                    onSlope = GravityCoordinator.isTrainOnSlope(colTrain);
                }
            }

            if (onSlope) {
                // Slope transition: vanilla's move() zeroed/reversed velocity.
                // Restore it from cruise in the REGISTERED travel direction
                // (immune to collision damage) with a small speed penalty.
                CompoundTag slopeData = cart.getPersistentData();
                float cruiseSpd = slopeData.getFloat(CRUISE_SPEED);
                if (cruiseSpd > 0.001f) {
                    net.minecraft.core.Direction travelDir = DirectionController.getRegisteredDirection(cart);
                    Vec3 dir = new Vec3(travelDir.getStepX(), 0, travelDir.getStepZ());
                    double restored = cruiseSpd * 0.92; // slight slope penalty
                    cart.setDeltaMovement(dir.x * restored, cart.getDeltaMovement().y, dir.z * restored);
                }
            } else {
                double postCollisionSpeed = getHorizontalSpeed(cart);
                if (postCollisionSpeed < 0.1) { // < 2 b/s → effectively blocked
                    cart.setDeltaMovement(0, cart.getDeltaMovement().y, 0);
                    CompoundTag bcd = cart.getPersistentData();
                    bcd.putFloat(CRUISE_SPEED, 0f);
                    bcd.putBoolean(CRUISE_ACTIVE, false);
                    // PREV_SPEED intentionally left intact for CrashHandler
                }
            }
        }

        // ── Off-track derail: heavy friction + wobble when not on rails ──
        // When a cart leaves the track it should quickly lose control and
        // decelerate, not coast forever at cruise speed.
        // Also skip if near a rail elevation — during ascending transitions
        // the cart can momentarily appear off-rail.
        if (!isOnRail(cart) && !CrashHandler.isNearRailElevation(cart)) {
            CompoundTag offData = cart.getPersistentData();
            // Kill cruise so the cart doesn't keep accelerating
            offData.putFloat(CRUISE_SPEED, 0f);
            offData.putBoolean(CRUISE_ACTIVE, false);

            Vec3 vel = cart.getDeltaMovement();
            double hs = Math.sqrt(vel.x * vel.x + vel.z * vel.z);
            if (hs > 0.01) {
                // Heavy friction: 0.85× per tick ≈ halves speed every ~4 ticks
                double friction = 0.85;
                // Random wobble: tiny perpendicular nudge to simulate losing control
                double wobbleStrength = Math.min(hs * 0.08, 0.06);
                // Perpendicular to motion direction
                double nx = -vel.z / hs; // perpendicular x
                double nz =  vel.x / hs; // perpendicular z
                double wobble = (cart.level().random.nextDouble() - 0.5) * 2.0 * wobbleStrength;

                cart.setDeltaMovement(
                        vel.x * friction + nx * wobble,
                        vel.y,
                        vel.z * friction + nz * wobble
                );
            }

            // ── Derail chain break: if off-rail for DERAIL_GRACE_TICKS, sever all chains ──
            boolean isLinked = getFrontLink(cart) != null || getBackLink(cart) != null;
            if (isLinked) {
                int derailTicks = offData.getInt(DERAIL_TICKS) + 1;
                offData.putInt(DERAIL_TICKS, derailTicks);
                if (derailTicks >= DERAIL_GRACE_TICKS) {
                    LOGGER.info("[OO Chain] Cart {} derailed for {}t — breaking all chains",
                            cart.getId(), derailTicks);
                    dropChainsForBrokenCart(cart);
                    cart.level().playSound(null, cart.blockPosition(),
                            net.minecraft.sounds.SoundEvents.CHAIN_BREAK,
                            SoundSource.BLOCKS, 1.0f, 1.0f);
                    com.temog.notminelegacy.overdueoverhauls.minecart.network.MinecartNetwork.sendLinkSync(cart);
                    offData.remove(DERAIL_TICKS);
                }
            }
        } else {
            // Back on rail — reset derail counter
            CompoundTag onData = cart.getPersistentData();
            if (onData.contains(DERAIL_TICKS)) {
                onData.remove(DERAIL_TICKS);
            }
        }

        ensureHealth(cart);
        updateLinks(cart);
        applyPoweredRailBoost(cart);

        // Gravity: physics-based slope forces via GravityCoordinator
        // (replaces the old flat-constant DirectionController.applySlopeForce)
        {
            List<AbstractMinecart> slopeTrain = getTrainCarts(cart);
            GravityCoordinator.GravityResult gravity =
                    GravityCoordinator.computeGravity(cart, slopeTrain);
            GravityCoordinator.applyGravity(cart, gravity);
        }

        DirectionController.updateRegisteredDirection(cart);

        // Clear stale input when no passenger.
        // When a player dismounts, their last key state lingers in NBT.
        // Clear it so the cart is recognised as driverless immediately.
        if (!cart.isVehicle()) {
            CompoundTag clr = cart.getPersistentData();
            clr.putBoolean(IS_ACCEL, false);
            clr.putBoolean(IS_DECEL, false);
            clr.putBoolean(IS_BACKWARD, false);
            clr.putBoolean(WAS_REVERSING, false);
            clr.putInt(BRAKE_TICKS, 0);
        }

        // ── Train immobility: freeze idle linked carts ──
        boolean inTrain = getFrontLink(cart) != null || getBackLink(cart) != null;
        if (inTrain && isTrainIdle(cart)) {
            // Kill all horizontal movement and cruise — the train has no driver.
            // Clearing cruise ensures re-acceleration starts fresh from kickstart.
            Vec3 m = cart.getDeltaMovement();
            if (Math.abs(m.x) > 0.0001 || Math.abs(m.z) > 0.0001) {
                cart.setDeltaMovement(0, m.y, 0);
            }
            CompoundTag idleData = cart.getPersistentData();
            idleData.putFloat(CRUISE_SPEED, 0f);
            idleData.putBoolean(CRUISE_ACTIVE, false);
            return; // skip acceleration, following, speed logging
        }

        // Only the controller cart does acceleration + following for the whole train.
        AbstractMinecart controller = findController(cart);
        if (controller != null && controller.getUUID().equals(cart.getUUID())) {
            updateAcceleration(cart);
            updateTrainFollowing(cart);
        } else if (controller == null) {
            // Solo cart (not in a train) — can accelerate independently
            if (!inTrain) {
                updateAcceleration(cart);
            }
        }

        // ── Train speed sync ─────────────────────────────────────────────
        // Caps every cart in the train to the effective max speed.
        // Uses gentle clamping instead of ejecting passengers.
        if (inTrain) {
            enforceTrainSpeedSync(cart);
        }

        // Driverless friction: solo undriven carts gradually slow down.
        // Skip carts in a train — following handles their velocity.
        if (!cart.isVehicle() && !inTrain) {
            Vec3 frm = cart.getDeltaMovement();
            double fhs = Math.sqrt(frm.x * frm.x + frm.z * frm.z);
            if (fhs > 0.003) {
                cart.setDeltaMovement(frm.x * 0.95, frm.y, frm.z * 0.95);
            } else if (fhs > 0.0001) {
                cart.setDeltaMovement(0, frm.y, 0);
            }
        }

        // ── Speed verification logging (every 2 seconds = 40 ticks) ──
        // Tracks ACTUAL position displacement, not just deltaMovement
        // (deltaMovement can be misleading if vanilla clamps the physical move).
        CompoundTag posData = cart.getPersistentData();
        if (cart.isVehicle()) {
            if (cart.tickCount % 40 == 0) {
                double prevX = posData.getDouble(PREV_POS_X);
                double prevZ = posData.getDouble(PREV_POS_Z);
                double dx = cart.getX() - prevX;
                double dz = cart.getZ() - prevZ;
                double displacementBps = Math.sqrt(dx * dx + dz * dz) / 40.0 * 20.0;
                double deltaMoveBps = getSpeedBps(cart);
                float cruiseSpd = posData.getFloat(CRUISE_SPEED);
                if (displacementBps > 0.5 || cruiseSpd > 0.001f) {
                    LOGGER.debug("[OO Speed] Cart {} | moved={} b/s | deltaM={} b/s | cruise={} b/s | vel={}",
                            cart.getId(),
                            String.format("%.2f", displacementBps),
                            String.format("%.2f", deltaMoveBps),
                            String.format("%.2f", cruiseSpd * 20.0),
                            String.format("(%.4f, %.4f)",
                                    cart.getDeltaMovement().x,
                                    cart.getDeltaMovement().z));
                }
                posData.putDouble(PREV_POS_X, cart.getX());
                posData.putDouble(PREV_POS_Z, cart.getZ());
            }
        }
    }

    /**
     * Find the single controller cart in this train.
     * Priority order:
     * <ol>
     *   <li>Fueled BlastFurnaceMinecartEntity (the heavier engine always wins)</li>
     *   <li>A cart with an active passenger using accel/decel input</li>
     *   <li>If tied (2 engines or 2 riders), random pick seeded on lead-cart UUID</li>
     * </ol>
     * Returns null if no driver exists (train is idle).
     * Returns null if this cart is not part of a train (no links).
     */
    @Nullable
    public static AbstractMinecart findController(AbstractMinecart anyCart) {
        List<AbstractMinecart> train = getTrainCarts(anyCart);
        if (train.size() <= 1) return null;

        // Priority 1: fueled blast-furnace engine(s)
        List<AbstractMinecart> engines = new ArrayList<>();
        for (AbstractMinecart c : train) {
            if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity bf
                    && bf.isFueled()) {
                engines.add(c);
            }
            if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart fm
                    && fm.isPushFueled()) {
                engines.add(c);
            }
        }
        if (engines.size() == 1) return engines.get(0);
        if (engines.size() > 1) {
            // Tie-break: seeded random from lead cart UUID
            AbstractMinecart lead = train.get(0);
            long seed = lead.getUUID().getLeastSignificantBits();
            return engines.get((int) (Math.abs(seed) % engines.size()));
        }

        // Priority 2: active rider input (end carts only — middle carts cannot drive)
        List<AbstractMinecart> riders = new ArrayList<>();
        for (AbstractMinecart c : train) {
            if (!isEndCart(c, train)) continue;
            CompoundTag data = c.getPersistentData();
            if (data.getBoolean(IS_ACCEL) || data.getBoolean(IS_DECEL) || data.getBoolean(IS_BACKWARD)) {
                riders.add(c);
            }
        }
        if (riders.size() == 1) return riders.get(0);
        if (riders.size() > 1) {
            AbstractMinecart lead = train.get(0);
            long seed = lead.getUUID().getLeastSignificantBits();
            return riders.get((int) (Math.abs(seed) % riders.size()));
        }

        // Priority 3: passive AFK cruise (player released keys but cruise still active)
        // Only end carts qualify.  This keeps the train moving after W is released.
        List<AbstractMinecart> cruisers = new ArrayList<>();
        for (AbstractMinecart c : train) {
            if (!isEndCart(c, train)) continue;
            CompoundTag data = c.getPersistentData();
            if (data.getBoolean(CRUISE_ACTIVE) && data.getFloat(CRUISE_SPEED) > 0.001f
                    && c.isVehicle()) {
                cruisers.add(c);
            }
        }
        if (cruisers.size() == 1) return cruisers.get(0);
        if (cruisers.size() > 1) {
            AbstractMinecart lead = train.get(0);
            long seed = lead.getUUID().getLeastSignificantBits();
            return cruisers.get((int) (Math.abs(seed) % cruisers.size()));
        }

        // No driver - train is idle
        return null;
    }

    /**
     * Returns true if the given cart is part of a linked train that has no
     * active driver - no fueled engine and no rider providing input.
     */
    public static boolean isTrainIdle(AbstractMinecart cart) {
        boolean inTrain = getFrontLink(cart) != null || getBackLink(cart) != null;
        if (!inTrain) return false;
        return findController(cart) == null;
    }

    /**
     * Returns true if the cart is at either end of the train
     * (front-most or back-most cart in the chain).
     * End carts have only one link (front OR back), not both.
     * For trains of 1-2 carts, every cart is an end cart.
     */
    private static boolean isEndCart(AbstractMinecart cart, List<AbstractMinecart> train) {
        if (train.size() <= 2) return true;
        return cart.getUUID().equals(train.get(0).getUUID())
            || cart.getUUID().equals(train.get(train.size() - 1).getUUID());
    }

    // ── Train speed governor ───────────────────────────────────────────

    /**
     * Soft speed governor for the entire train.  Instead of ejecting
     * passengers on overspeed, gently clamps each cart's horizontal
     * velocity to the effective max.
     * <p>
     * This runs once per tick for every cart in a train.  It ensures
     * carriages can't drift apart due to wildly different speeds, the
     * visual chain stays intact, and the links remain valid.
     * <p>
     * A 25% tolerance above the effective max is allowed to absorb
     * momentary spikes from rail transitions and following spring
     * corrections.  Beyond that, velocity is hard-clamped.
     */
    private static void enforceTrainSpeedSync(AbstractMinecart cart) {
        // When motion governor is enabled, it handles authoritative caps;
        // this becomes a high failsafe only.
        double ceilingBpt;
        if (SpeedLimitService.isGovernorEnabled()) {
            ceilingBpt = SpeedLimitService.getFailsafeCapBpt();
        } else {
            double effectiveMaxBpt = getEffectiveMaxSpeed(cart);
            ceilingBpt = effectiveMaxBpt * 1.25;
        }

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        if (hSpeed > ceilingBpt && hSpeed > 0.001) {
            double clampFactor = ceilingBpt / hSpeed;
            cart.setDeltaMovement(motion.x * clampFactor, motion.y, motion.z * clampFactor);
        }
    }

    // ── Link validation ────────────────────────────────────────────────

    private static void updateLinks(AbstractMinecart cart) {
        // Validate front link
        UUID frontUUID = getFrontLink(cart);
        if (frontUUID != null) {
            AbstractMinecart front = resolve(cart.level(), frontUUID);
            if (front == null || !front.isAlive()) {
                setFrontLink(cart, null);
            } else if (!Objects.equals(getBackLink(front), cart.getUUID())) {
                // Reciprocal integrity: front exists but doesn't point back at us
                setFrontLink(cart, null);
            }
        }
        // Validate back link
        UUID backUUID = getBackLink(cart);
        if (backUUID != null) {
            AbstractMinecart back = resolve(cart.level(), backUUID);
            if (back == null || !back.isAlive()) {
                setBackLink(cart, null);
            } else if (!Objects.equals(getFrontLink(back), cart.getUUID())) {
                // Reciprocal integrity: back exists but doesn't point forward at us
                setBackLink(cart, null);
            }
        }
    }

    // ── Acceleration / cruise ──────────────────────────────────────────

    private static void updateAcceleration(AbstractMinecart cart) {
        CompoundTag data = cart.getPersistentData();
        boolean isAccel   = data.getBoolean(IS_ACCEL);
        boolean isBrake   = data.getBoolean(IS_DECEL); // IS_DECEL = brake (Jump key)
        boolean isBackward = data.getBoolean(IS_BACKWARD); // S key = soft reverse
        float cruiseSpeed  = data.getFloat(CRUISE_SPEED);
        boolean cruiseActive = data.getBoolean(CRUISE_ACTIVE);

        double maxSpeedBpt  = getEffectiveMaxSpeed(cart);  // weight-penalized (actual speed cap)
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        double soloMaxBpt   = params.vCapBaseBpt();  // solo max (bar fills to this)
        double baseAccelBpt = params.aCapUpBpt2();

        // Tension: heavier trains accelerate more slowly.
        double trainMass = CartMass.getTrainMass(cart);
        double tensionMul = 1.0 / Math.max(trainMass, 1.0);

        // Above 18 b/s the throttle becomes more sensitive
        double currentBps = cruiseSpeed * 20.0;
        double sensitivityMul = 1.0;
        if (currentBps > 18.0) {
            double t = Math.min((currentBps - 18.0) / 18.0, 1.0);
            sensitivityMul = 1.0 + t * 2.0;
        }

        double accelPerTick = baseAccelBpt * sensitivityMul * tensionMul;

        // ── Progressive braking (Jump key) ──
        // Brake force ramps up the longer Jump is held:
        //   First 10 ticks: gentle (0.25× base decel)
        //   10–40 ticks:    ramping to 1.5×
        //   40+ ticks:      aggressive (3×)
        if (isBrake) {
            int brakeTicks = data.getInt(BRAKE_TICKS) + 1;
            data.putInt(BRAKE_TICKS, brakeTicks);

            double baseDecelBpt = params.aCapDownBpt2();
            double brakeMul;
            if (brakeTicks <= 10) {
                brakeMul = 0.25;
            } else if (brakeTicks <= 40) {
                // Ramp from 0.25 to 1.5 over 30 ticks
                double t = (brakeTicks - 10) / 30.0;
                brakeMul = 0.25 + t * 1.25;
            } else {
                brakeMul = 3.0;
            }

            double brakeForce = baseDecelBpt * brakeMul;
            cruiseSpeed = (float) Math.max(cruiseSpeed - brakeForce, 0f);
            if (cruiseSpeed <= 0.001f) {
                cruiseActive = false;
                cruiseSpeed = 0f;
            }

            // ── Intermittent brake sound ──
            double speedBps = getSpeedBps(cart);
            if (speedBps > 1.0 && !cart.level().isClientSide()) {
                double speedFrac = Math.min(speedBps / 36.0, 1.0);
                int interval = (int) (20 - 14 * speedFrac);
                if (interval < 1) interval = 1;
                if (brakeTicks % interval == 0) {
                    float volume = (float) (0.15 + 0.55 * speedFrac);
                    if (volume < 0.08f) volume = 0.08f;
                    float pitch = (float) (1.1 - 0.3 * speedFrac + (cart.level().getRandom().nextFloat() - 0.5) * 0.1);
                    cart.level().playSound(null, cart.getX(), cart.getY(), cart.getZ(),
                            OOSounds.MINECART_BRAKE.get(), SoundSource.NEUTRAL,
                            volume, pitch);
                }
            }

            // Actively kill physical momentum when cruise is zeroed
            Vec3 motion = cart.getDeltaMovement();
            double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
            if (hSpeed > 0.001) {
                double dampFactor = Math.max(1.0 - brakeMul * 0.05, 0.0);
                if (cruiseSpeed <= 0.001f) {
                    dampFactor = Math.max(dampFactor - 0.1, 0.0);
                }
                cart.setDeltaMovement(motion.x * dampFactor, motion.y, motion.z * dampFactor);
                if (hSpeed * dampFactor < 0.003) {
                    cart.setDeltaMovement(0, motion.y, 0);
                }
            }
        } else if (isBackward) {
            // ── Soft reverse (S key) ──
            // Only works when the cart/train is fully stopped.
            // Speed is capped by weight: solo=0.75bps, 2-cart=0.25bps, etc.
            // NO cruise lock — speed decays to 0 when S is released.
            double reverseMaxBps = DirectionController.getReverseMaxBps(cart);
            if (reverseMaxBps <= 0.001 || !DirectionController.canReverse(cart)) {
                // Can't reverse (too heavy or failed checks) — ignore input
            } else {
                Vec3 motion = cart.getDeltaMovement();
                double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

                // Must be stopped to initiate reverse
                if (hSpeed < 0.001 && cruiseSpeed < 0.001f) {
                    net.minecraft.core.Direction targetDir = DirectionController.getTargetDirection(cart);
                    if (targetDir != null) {
                        net.minecraft.core.Direction reverseDir = targetDir.getOpposite();
                        // Set direction to reverse and apply a gentle kick
                        DirectionController.setRegisteredDirection(cart, reverseDir);
                        double kickForce = 0.01;
                        cart.setDeltaMovement(
                                reverseDir.getStepX() * kickForce,
                                motion.y,
                                reverseDir.getStepZ() * kickForce);
                    }
                }

                // Cap cruise to weight-scaled reverse max
                double reverseMaxBpt = reverseMaxBps / 20.0;
                cruiseSpeed = (float) Math.min(cruiseSpeed + accelPerTick * 0.5, reverseMaxBpt);
                cruiseActive = true;
                data.putBoolean(WAS_REVERSING, true);
            }
        } else if (isAccel) {
            // ── Forward acceleration (W key) ──
            // Gated by DirectionController.canDrive() validation checks.
            // Clear reverse state — switching from backward to forward.
            data.putBoolean(WAS_REVERSING, false);

            if (!DirectionController.canDrive(cart)) {
                // Failed pre-move checks — do not accelerate.
                // If already moving, let existing cruise coast (AFK cruise).
            } else {
                Vec3 motion = cart.getDeltaMovement();
                double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

                if (hSpeed < 0.001 && cruiseSpeed == 0f) {
                    // Starting from full stop — direction change is allowed here.
                    Vec3 startDir = DirectionController.getStartDirection(cart);
                    if (startDir != null) {
                        double kickForce = 0.02;
                        cart.setDeltaMovement(startDir.x * kickForce, motion.y, startDir.z * kickForce);
                    }
                } else if (hSpeed >= 0.001) {
                    // Already moving — direction is locked.
                    // canChangeDirection() must be true to change direction,
                    // but since we're moving it's false, so direction stays locked.
                }

                cruiseSpeed = (float) Math.min(cruiseSpeed + accelPerTick, soloMaxBpt);
                cruiseActive = true;
            }
        } else {
            // Neither accel nor brake nor backward.
            boolean wasReversing = data.getBoolean(WAS_REVERSING);

            if (wasReversing) {
                // BACKWARD has NO cruise lock — aggressively decay to 0
                double reverseDecay = 0.04; // ~0.8 b/s² — stops quickly
                cruiseSpeed = (float) Math.max(cruiseSpeed - reverseDecay, 0f);
                if (cruiseSpeed < 0.001f) {
                    cruiseActive = false;
                    cruiseSpeed = 0f;
                    data.putBoolean(WAS_REVERSING, false);
                }

                // Also damp physical momentum so the cart actually stops
                Vec3 motion = cart.getDeltaMovement();
                double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
                if (hSpeed > 0.001) {
                    double damp = 0.85;
                    cart.setDeltaMovement(motion.x * damp, motion.y, motion.z * damp);
                    if (hSpeed * damp < 0.003) {
                        cart.setDeltaMovement(0, motion.y, 0);
                    }
                }
            } else if (!cart.isVehicle()) {
                // FORWARD AFK cruise: maintain cruise normally.
                // But if no passenger, decay so undriven carts slow down.
                double decayPerTick = 0.02; // ~0.4 b/s per tick
                cruiseSpeed = (float) Math.max(cruiseSpeed - decayPerTick, 0f);
                if (cruiseSpeed < 0.001f) {
                    cruiseActive = false;
                    cruiseSpeed = 0f;
                }
            }
            // else: forward AFK cruise with passenger — maintain cruise.
        }

        data.putFloat(CRUISE_SPEED, cruiseSpeed);
        data.putBoolean(CRUISE_ACTIVE, cruiseActive);

        // Apply cruise force to the cart
        if (cruiseActive && cruiseSpeed > 0.001f) {
            applyCruiseForce(cart, cruiseSpeed);
        }
    }

    /** Apply a force to make the cart converge toward the target cruise speed.
     *  Direction is locked to current movement — no bi-directional flip. */
    private static void applyCruiseForce(AbstractMinecart cart, float targetSpeedBpt) {
        // Apply weight penalty: the bar fills to solo max, but the actual
        // delivered speed is penalized by train length.
        // Solo cart: 1.0x.  2-cart train: 0.95x.  3-cart: 0.90x, etc.
        double effectiveMaxBpt = getEffectiveMaxSpeed(cart);
        double soloMaxBpt = TrainPhysicsManager.getParams(cart).vCapBaseBpt();
        double weightScale = (soloMaxBpt > 0.001) ? effectiveMaxBpt / soloMaxBpt : 1.0;
        float scaledTarget = (float) (targetSpeedBpt * weightScale);

        // Apply type-aware direction penalty (BF pulling / furnace pushing)
        List<AbstractMinecart> train = getTrainCarts(cart);
        if (train.size() > 1) {
            double dirMul = DirectionController.getCruiseMultiplier(cart, train);
            scaledTarget *= (float) dirMul;

            // Power cap and furnace-assist count resolved in a single pass per cart type.
            // Each branch accumulates what it needs while iterating the train once,
            // then applies cap scaling and speed bonus at the end.
            int assistCount = 0;

            if (cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart) {
                // Furnace power cap + assistant count.
                // If a BF engine is present it overrides the furnace cap, but assistant
                // furnaces still contribute their speed bonus below.
                int baseCap = MinecartOverhaulConfig.FURNACE_MAX_TRAIN.get();
                boolean controllerAtFront = DirectionController.isAtFront(cart, train);
                double effectiveCap = controllerAtFront ? baseCap * 0.5 : baseCap;
                boolean hasBFEngine = false;

                for (AbstractMinecart c : train) {
                    if (c.getUUID().equals(cart.getUUID())) continue;
                    if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity bf
                            && bf.isFueled()) {
                        hasBFEngine = true;
                    } else if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart fm
                            && fm.isPushFueled()) {
                        boolean assistAtFront = DirectionController.isAtFront(c, train);
                        effectiveCap += assistAtFront ? baseCap * 0.5 : baseCap;
                        assistCount++;
                    }
                }

                if (!hasBFEngine && train.size() > effectiveCap) {
                    scaledTarget *= (float) (effectiveCap / train.size());
                }

            } else if (cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity) {
                // BF power cap + assistant furnace count in a single pass.
                int baseCap = MinecartOverhaulConfig.MAX_TRAIN_LENGTH.get();
                boolean controllerAtFront = DirectionController.isAtFront(cart, train);
                double effectiveCap = controllerAtFront ? baseCap : baseCap * 0.5;

                for (AbstractMinecart c : train) {
                    if (c.getUUID().equals(cart.getUUID())) continue;
                    if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity bf
                            && bf.isFueled()) {
                        boolean assistAtFront = DirectionController.isAtFront(c, train);
                        effectiveCap += assistAtFront ? baseCap : baseCap * 0.5;
                    } else if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart fm
                            && fm.isPushFueled()) {
                        assistCount++;
                    }
                }

                if (train.size() > effectiveCap) {
                    scaledTarget *= (float) (effectiveCap / train.size());
                }

            } else {
                // Rider/cruise controller — only count furnace assistants for the speed bonus.
                for (AbstractMinecart c : train) {
                    if (c.getUUID().equals(cart.getUUID())) continue;
                    if (c instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart fm
                            && fm.isPushFueled()) {
                        assistCount++;
                    }
                }
            }

            if (assistCount > 0) {
                double assistBpt = (com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity.BASE_ENGINE_BPS / 20.0) * assistCount;
                scaledTarget = (float) Math.min(scaledTarget + assistBpt, effectiveMaxBpt);
            }
        }

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        if (hSpeed < 0.001) {
            // Stationary with active cruise — direction kick via DirectionController.
            // Only allow direction change if fully stopped (guards against external-
            // force edge case where velocity is zero but cruise is still active).
            if (DirectionController.canChangeDirection(cart)) {
                Vec3 startDir = DirectionController.getStartDirection(cart);
                if (startDir != null) {
                    cart.setDeltaMovement(startDir.x * 0.02, motion.y, startDir.z * 0.02);
                }
            }
            return;
        }

        // Scale existing horizontal velocity toward target.
        // Direction is preserved — only magnitude changes.
        double factor = scaledTarget / hSpeed;
        if (factor < 1.0) {
            // Above target — strong governor to clamp speed firmly
            factor = 1.0 + (factor - 1.0) * 0.9;
        } else {
            // Below target — firm cruise lock (converges to ~99.9% of target)
            factor = 1.0 + (factor - 1.0) * 0.7;
        }
        cart.setDeltaMovement(motion.x * factor, motion.y, motion.z * factor);
    }

    // ── Train following (uni-directional from controller) ───────────────

    /**
     * Uni-directional train following.  The controller drives the train;
     * every other cart follows toward it in a chain from the controller
     * outward.  Carts never pull backward — they only follow forward.
     * <p>
     * This eliminates the bi-directional "tug-of-war" that caused carts
     * to glitch in opposite directions on the track.
     */
    private static void updateTrainFollowing(AbstractMinecart cart) {
        List<AbstractMinecart> train = getTrainCarts(cart);
        if (train.size() <= 1) return;

        AbstractMinecart controller = findController(cart);
        if (controller == null) return; // idle train — no movement

        // Find controller's index in the ordered train list
        int ctrlIdx = -1;
        for (int i = 0; i < train.size(); i++) {
            if (train.get(i).getUUID().equals(controller.getUUID())) {
                ctrlIdx = i;
                break;
            }
        }
        if (ctrlIdx < 0) return;

        // Carts behind the controller (higher index) — each follows the one
        // ahead of it, cascading outward from the controller.
        // Depth = distance from controller in the chain, used to strengthen
        // springs for tail carts that accumulate cascading positional lag.
        for (int i = ctrlIdx + 1; i < train.size(); i++) {
            int depth = i - ctrlIdx;
            followSpecificCart(train.get(i), train.get(i - 1), depth);
        }

        // Carts in front of the controller (lower index) — each follows the
        // one behind it, cascading outward from the controller.
        for (int i = ctrlIdx - 1; i >= 0; i--) {
            int depth = ctrlIdx - i;
            followSpecificCart(train.get(i), train.get(i + 1), depth);
        }
    }

    /**
     * Make {@code follower} maintain spacing relative to {@code leader}.
     * <p>
     * Uses a <b>rigid constraint</b> approach: the follower copies the
     * leader's velocity exactly (so they move in lockstep), then a
     * proportional position correction nudges the follower toward the
     * ideal spacing.  If the gap drifts beyond a tolerance the follower
     * is teleported directly rather than waiting for velocity to catch up.
     * <p>
     * Distance uses <b>3D position</b> so slope transitions (ascending /
     * descending rails) are factored into the gap calculation.  This
     * prevents the spring from over-correcting on slopes where horizontal
     * distance shrinks but carts are actually at the correct spacing
     * diagonally.
     */
    private static void followSpecificCart(AbstractMinecart follower, AbstractMinecart leader, int depth) {
        double targetDist = MinecartOverhaulConfig.TRAIN_CART_SPACING.get();

        // Full 3D distance — accounts for elevation changes on slopes
        double dx = leader.getX() - follower.getX();
        double dy = leader.getY() - follower.getY();
        double dz = leader.getZ() - follower.getZ();
        double fullDist = Math.sqrt(dx * dx + dy * dy + dz * dz);

        // Horizontal distance for direction vector (we only apply XZ velocity)
        double horizDist = Math.sqrt(dx * dx + dz * dz);

        Vec3 leaderMotion = leader.getDeltaMovement();
        double leaderHSpeed = Math.sqrt(leaderMotion.x * leaderMotion.x
                + leaderMotion.z * leaderMotion.z);

        // Unit direction from follower toward leader (XZ only)
        double dirX = 0, dirZ = 0;
        if (horizDist > 0.01) {
            dirX = dx / horizDist;
            dirZ = dz / horizDist;
        } else if (leaderHSpeed > 0.001) {
            // Carts stacked — use reverse of leader velocity to separate
            dirX = -leaderMotion.x / leaderHSpeed;
            dirZ = -leaderMotion.z / leaderHSpeed;
        }

        Vec3 motion = follower.getDeltaMovement();

        // Step 1: Copy leader velocity as lockstep base.
        // This keeps the train moving as a unit without 1-tick lag.
        double newVX = leaderMotion.x;
        double newVZ = leaderMotion.z;

        // Step 2: Soft spring correction toward ideal spacing.
        // Use 3D distance for the error so slopes don't cause phantom
        // over-correction.  error > 0 = too far apart, error < 0 = too close.
        double error = fullDist - targetDist;

        // Spring strength: slopes need moderate correction (not too weak
        // to let carts drift apart, not too aggressive to fight rail physics).
        // Flat sections can be stronger since there's no Y fighting.
        // Depth scaling: carts further from the controller accumulate
        // cascading positional lag — each step compounds a small residual
        // error.  Deeper carts get progressively stronger springs to
        // counteract this, keeping long trains (7+ carts) cohesive.
        double depthBoost = 1.0 + depth * 0.12; // +12% per step from controller
        double springK;
        boolean onSlope = Math.abs(dy) > 0.3;
        if (error < 0) {
            // Too close — strong repulsion to prevent overlap
            springK = Math.min((onSlope ? 0.50 : 0.65) * depthBoost, 0.90);
        } else {
            // Too far — pull toward leader
            springK = Math.min((onSlope ? 0.35 : 0.45) * depthBoost, 0.80);
        }

        newVX += dirX * error * springK;
        newVZ += dirZ * error * springK;

        follower.setDeltaMovement(newVX, motion.y, newVZ);

        // Step 3: Hard teleport if cart drifts too far.
        // Base threshold is 1.6x target; deeper carts use a tighter
        // threshold (down to 1.3x) so they snap sooner before the gap
        // reaches chain-break distance.
        double teleportMult = Math.max(1.6 - depth * 0.05, 1.3);
        if (fullDist > targetDist * teleportMult && horizDist > 0.001) {
            double snapX = leader.getX() - dirX * targetDist;
            double snapZ = leader.getZ() - dirZ * targetDist;
            follower.setPos(snapX, leader.getY(), snapZ);
            follower.setDeltaMovement(leaderMotion.x, motion.y, leaderMotion.z);
        }
    }

    /** Legacy helper: follow front-linked neighbour. */
    private static void followNeighbour(AbstractMinecart cart, boolean followFront) {
        UUID linkUUID = followFront ? getFrontLink(cart) : getBackLink(cart);
        if (linkUUID == null) return;
        AbstractMinecart leader = resolve(cart.level(), linkUUID);
        if (leader == null) return;
        followSpecificCart(cart, leader, 1);
    }

    // ════════════════════════════════════════════════════════════════════
    //  Speed helpers
    // ════════════════════════════════════════════════════════════════════

    /** Absolute physical ceiling — no cart may exceed this. */
    private static final double ABSOLUTE_MAX_BPS = 64.0;
    /** Powered rail boost multiplier applied once per rail block. */
    private static final double POWERED_RAIL_BOOST = 1.33;

    /**
     * Effective max speed for the cruise controller (player W/S input).
     * This is the throttle cap, NOT the absolute physical cap.
     * Weight penalty is applied here so heavier trains cruise slower.
     * <p>
     * Reads the base speed cap from {@link TrainPhysicsParams} so that
     * profile overrides affect the cruise throttle too.
     */
    public static double getEffectiveMaxSpeed(AbstractMinecart cart) {
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);
        double maxBps = params.vCapBaseBps();

        // Apply weight penalty using per-cart mass system.
        // Reference mass = 1.0 (empty rideable).  Every unit of mass
        // beyond that reduces the cap by WEIGHT_SPEED_PENALTY%.
        double trainMass = CartMass.getTrainMass(cart);
        if (trainMass > 1.0) {
            double penaltyPerUnit = MinecartOverhaulConfig.WEIGHT_SPEED_PENALTY.get() / 100.0;
            double totalPenalty = penaltyPerUnit * (trainMass - 1.0);
            double multiplier = Math.max(1.0 - totalPenalty, 0.2); // floor at 20% speed
            maxBps *= multiplier;
        }

        return maxBps / 20.0; // blocks/sec → blocks/tick
    }

    /**
     * Apply a one-time speed boost when the cart enters a new active
     * powered rail block.
     * <p>
     * <b>Engine carts</b> (BlastFurnaceMinecartEntity, OOFurnaceMinecart)
     * only receive a boost if their current speed is at or above the
     * configured {@link MinecartOverhaulConfig#ENGINE_MIN_SPEED_FOR_BOOST}
     * threshold.  This prevents powered rails from launching a stationary
     * engine — the engine must be moving under its own power first.
     * <p>
     * <b>Normal carts</b> receive the full boost with no minimum-speed gate.
     */
    private static void applyPoweredRailBoost(AbstractMinecart cart) {
        BlockState rail = cart.level().getBlockState(cart.blockPosition());
        boolean onPoweredRail = rail.getBlock() instanceof PoweredRailBlock
                && rail.hasProperty(PoweredRailBlock.POWERED)
                && rail.getValue(PoweredRailBlock.POWERED);

        CompoundTag data = cart.getPersistentData();
        long currentPosKey = cart.blockPosition().asLong();

        if (!onPoweredRail) {
            // Clear last boost position so the same rail can boost again on re-entry
            data.remove(LAST_BOOST_POS);
            return;
        }

        // Only boost once per block position
        if (data.contains(LAST_BOOST_POS) && data.getLong(LAST_BOOST_POS) == currentPosKey) {
            return;
        }
        data.putLong(LAST_BOOST_POS, currentPosKey);

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.001) return; // don't boost a stationary cart (avoid NaN)

        // ── Engine min-speed gate ──────────────────────────────────
        // Engine carts must already be moving above a configurable speed
        // before powered rails provide an assist.  This prevents free
        // launches from standstill — engines must earn their speed first.
        boolean isEngine = cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity
                        || cart instanceof com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
        if (isEngine) {
            double minBps = MinecartOverhaulConfig.ENGINE_MIN_SPEED_FOR_BOOST.get();
            double hSpeedBps = hSpeed * 20.0;
            if (hSpeedBps < minBps) {
                return; // engine too slow — no powered-rail assist
            }
        }

        // Apply 1.33× multiplier, capped at train physics ceiling.
        // If an engine cruise is active, don't boost above the cruise target —
        // the engine is the speed authority.
        double ceiling = SpeedLimitService.getFailsafeCapBpt();
        float cruiseSpeed = data.getFloat(CRUISE_SPEED);
        boolean cruiseActive = data.getBoolean(CRUISE_ACTIVE);
        if (cruiseActive && cruiseSpeed > 0.001f) {
            ceiling = Math.min(ceiling, cruiseSpeed);
        }

        // Scale boost by rail alignment with travel direction
        double alignment = DirectionController.getPoweredRailAlignment(cart);
        double effectiveBoost = 1.0 + (POWERED_RAIL_BOOST - 1.0) * alignment;
        double boostedSpeed = Math.min(hSpeed * effectiveBoost, ceiling);
        if (boostedSpeed <= hSpeed) return; // already at or above ceiling
        double scale = boostedSpeed / hSpeed;
        cart.setDeltaMovement(motion.x * scale, motion.y, motion.z * scale);
    }

    /** Current horizontal speed of a cart in blocks/tick. */
    public static double getHorizontalSpeed(AbstractMinecart cart) {
        Vec3 m = cart.getDeltaMovement();
        return Math.sqrt(m.x * m.x + m.z * m.z);
    }

    /** Current horizontal speed of a cart in blocks/sec. */
    public static double getSpeedBps(AbstractMinecart cart) {
        return getHorizontalSpeed(cart) * 20.0;
    }

    /**
     * Returns {@code true} if the cart is currently sitting on a rail block.
     * Checks the cart's current block position, one below, and one above
     * to handle ascending rail transitions where {@code blockPosition()}
     * may briefly report the new Y level before the rail is under the cart.
     */
    public static boolean isOnRail(AbstractMinecart cart) {
        BlockPos pos = cart.blockPosition();
        if (cart.level().getBlockState(pos).getBlock() instanceof BaseRailBlock) return true;
        if (cart.level().getBlockState(pos.below()).getBlock() instanceof BaseRailBlock) return true;
        if (cart.level().getBlockState(pos.above()).getBlock() instanceof BaseRailBlock) return true;
        return false;
    }

    // ════════════════════════════════════════════════════════════════════
    //  Cart direction helper
    // ════════════════════════════════════════════════════════════════════

    /**
     * Returns a unit-length horizontal vector pointing in the cart's
     * "forward" direction.  Prefers motion direction if the cart is moving,
     * otherwise falls back to the rail shape, then to yaw.
     */
    public static Vec3 getCartForwardDir(AbstractMinecart cart) {
        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        if (hSpeed > 0.01) {
            return new Vec3(motion.x / hSpeed, 0, motion.z / hSpeed);
        }

        // Stationary: try rail shape
        net.minecraft.core.BlockPos pos = cart.blockPosition();
        BlockState state = cart.level().getBlockState(pos);
        if (state.getBlock() instanceof BaseRailBlock rail) {
            RailShape shape = state.getValue(rail.getShapeProperty());
            return switch (shape) {
                case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> new Vec3(0, 0, 1);
                case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> new Vec3(1, 0, 0);
                // Curves: pick the dominant axis
                case SOUTH_EAST, NORTH_WEST -> new Vec3(0.707, 0, 0.707);
                case SOUTH_WEST, NORTH_EAST -> new Vec3(-0.707, 0, 0.707);
            };
        }

        // Fallback: entity yaw
        float yawRad = (float) Math.toRadians(cart.getYRot());
        return new Vec3(-Math.sin(yawRad), 0, Math.cos(yawRad));
    }
}
