package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Applies braking and hold logic for unpowered powered rails.
 * <p>
 * When any cart in a train sits on an unpowered powered rail:
 * <ul>
 *   <li><b>Moving</b> — strong deceleration is applied (configurable coefficient)
 *       to the entire train, bringing it to a smooth stop.</li>
 *   <li><b>Stationary</b> — all carts in the train are held at v=0 (brake hold)
 *       to prevent jitter or unwanted movement. The hold is maintained as long as
 *       any cart in the train remains on an unpowered powered rail.</li>
 * </ul>
 * <p>
 * Must run <b>before</b> the governor (Phase B6.5, integrated into MinecartTickHandler)
 * so the governor sees already-reduced speed and doesn't create tension from clamping.
 */
public final class UnpoweredRailBrake {

    private UnpoweredRailBrake() {}

    private static final Logger LOGGER = LoggerFactory.getLogger("OO_RailBrake");

    /** Locked positions for stationary carts on unpowered powered rails. */
    private static final Map<UUID, Vec3> LOCKED_POSITIONS = new HashMap<>();

    /** Speed threshold (bpt) below which the cart is considered stopped. */
    private static final double STOP_THRESHOLD_BPT = 0.005; // = 0.1 bps

    /**
     * Process braking/hold for the given cart.
     * Called once per cart in Phase B, after TrainWatcher, before Governor.
     */
    public static void tick(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;

        UUID id = cart.getUUID();

        // If not in brake-hold, release any position lock
        if (!TrainBoostState.isBrakeHold(cart)) {
            LOCKED_POSITIONS.remove(id);
            return;
        }

        // This pass deliberately removes speed (brake / hold): tell the governor
        // not to restore it.
        MotionGovernorFinalizer.markHardDecel(cart);

        // Station brake: also bleed this cart's stored cruise target, so the
        // cruise lock cannot re-accelerate the cart against the brake. This
        // pass runs once per cart per tick, i.e. on every cart of the train.
        CompoundTag data = cart.getPersistentData();
        float cruise = data.getFloat(TrainManager.CRUISE_SPEED);
        if (cruise > 0f) {
            double cruiseBleed = MinecartOverhaulConfig.UNPOWERED_BRAKE_COEFF.get() / 400.0;
            cruise = (float) Math.max(0.0, cruise - cruiseBleed);
            if (cruise <= 0.001f) {
                cruise = 0f;
                data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
            }
            data.putFloat(TrainManager.CRUISE_SPEED, cruise);
        }

        Vec3 motion = cart.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

        boolean debug = MinecartOverhaulConfig.DEBUG_RAIL_HOLD.get();

        if (hSpeed < STOP_THRESHOLD_BPT) {
            // ── Hold mode: force v=0 to prevent jitter ────────────
            if (Math.abs(motion.x) > 1e-8 || Math.abs(motion.z) > 1e-8) {
                cart.setDeltaMovement(0, motion.y, 0);
                if (debug) {
                    LOGGER.info("[RailBrake] Hold: cart {} zeroed (was {} bpt)",
                            cart.getStringUUID().substring(0, 8), String.format("%.4f", hSpeed));
                }
            }

            // ── Position lock: snap to saved position on unpowered rail ──
            if (TrainBoostState.isOnUnpoweredPoweredRail(cart)) {
                Vec3 locked = LOCKED_POSITIONS.get(id);
                if (locked == null) {
                    LOCKED_POSITIONS.put(id, cart.position());
                    if (debug) {
                        LOGGER.info("[RailBrake] Lock: cart {} at ({}, {})",
                                cart.getStringUUID().substring(0, 8),
                                String.format("%.2f", cart.getX()),
                                String.format("%.2f", cart.getZ()));
                    }
                } else {
                    double dx = cart.getX() - locked.x;
                    double dz = cart.getZ() - locked.z;
                    double drift2 = dx * dx + dz * dz;
                    if (drift2 >= 0.25) {
                        // Moved far (pushed / teleported): re-lock here, no snap back
                        LOCKED_POSITIONS.put(id, cart.position());
                    } else if (drift2 >= 1e-6) {
                        cart.setPos(locked.x, cart.getY(), locked.z);
                    }
                    // else: already in place — skip setPos
                }
            } else {
                LOCKED_POSITIONS.remove(id);
            }
            return;
        }

        // ── Moving: release position lock ─────────────────────────
        LOCKED_POSITIONS.remove(id);

        // ── Braking mode: apply strong deceleration ───────────────
        double brakeCoeffBps2 = MinecartOverhaulConfig.UNPOWERED_BRAKE_COEFF.get();
        double brakeCoeffBpt2 = brakeCoeffBps2 / 400.0; // bps² → bpt² (÷20²)

        double newSpeed = Math.max(0, hSpeed - brakeCoeffBpt2);
        if (newSpeed < STOP_THRESHOLD_BPT) newSpeed = 0;

        if (newSpeed == 0) {
            cart.setDeltaMovement(0, motion.y, 0);
        } else {
            double scale = newSpeed / hSpeed;
            cart.setDeltaMovement(motion.x * scale, motion.y, motion.z * scale);
        }

        if (debug) {
            LOGGER.info("[RailBrake] Brake: cart {} speed {}->{} bps",
                    cart.getStringUUID().substring(0, 8),
                    String.format("%.2f", hSpeed * 20.0), String.format("%.2f", newSpeed * 20.0));
        }
    }

    /** {@code true} while any cart still holds a position lock that a tick pass must release. */
    public static boolean hasLocks() {
        return !LOCKED_POSITIONS.isEmpty();
    }

    // ── Cleanup ────────────────────────────────────────────────────────

    /** Forget the position lock for a cart that was removed or unloaded. */
    public static void remove(UUID id) {
        LOCKED_POSITIONS.remove(id);
    }

    /** Clear all brake state (server shutdown / world switch). */
    public static void clearAll() {
        LOCKED_POSITIONS.clear();
    }
}
