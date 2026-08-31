package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * End-of-Phase-B motion governor — the <b>single writer</b> that enforces
 * the real speed and acceleration caps.
 * <p>
 * Contract:
 * <ol>
 *   <li>{@link #captureStartVelocity(AbstractMinecart)} is called at the
 *       HEAD of {@code AbstractMinecart.tick()} via mixin inject, recording
 *       the cart's velocity <b>before</b> any Phase-A or Phase-B mutations.</li>
 *   <li>{@link #finalize(AbstractMinecart)} is called once at the very end
 *       of Phase B (after TrainWatcher) for every minecart.  It reads the
 *       effective velocity, computes along-rail scalar speed and
 *       acceleration, applies kinematic governor limits, and writes ONE
 *       final {@code setDeltaMovement()}.</li>
 * </ol>
 * <p>
 * When disabled via config, this class is a no-op and the pre-existing
 * per-site clamps remain active.
 */
public final class MotionGovernorFinalizer {

    private MotionGovernorFinalizer() {}

    private static final Logger LOGGER = LoggerFactory.getLogger("OO_Governor");

    /** Per-cart governor state (kept across ticks for jerk limiting). */
    private static final Map<UUID, GovernorState> STATE = new HashMap<>();
    private static long lastGcTick = -1;

    /**
     * UUIDs of carts whose speed was clamped by the governor THIS tick.
     * Cleared at the start of each finalize pass via {@link #beginFinalize()}.
     * Queried by TrainWatcher to suppress coupler breaks from governor artifacts.
     */
    private static final java.util.Set<UUID> CLAMPED_THIS_TICK = new java.util.HashSet<>();

    /**
     * Returns {@code true} if the governor clamped (reduced) this cart's
     * speed during the current tick.  Used by TrainWatcher to avoid
     * breaking couplers due to governor-induced deceleration.
     */
    public static boolean wasClampedThisTick(AbstractMinecart cart) {
        return CLAMPED_THIS_TICK.contains(cart.getUUID());
    }

    /**
     * Call at the start of the governor pass (before iterating carts)
     * to reset the clamped-this-tick set.
     */
    public static void beginFinalize() {
        CLAMPED_THIS_TICK.clear();
    }

    // ── Per-cart state ─────────────────────────────────────────────────

    private static final class GovernorState {
        /** Along-rail scalar acceleration applied last tick (bpt²). */
        double aPrevBpt2;
        /** Game-time tick when this state was last touched. */
        long lastTickId;
        /** Raw velocity captured at HEAD of tick() as 3 doubles (avoids Vec3 allocation). */
        double vStartX, vStartZ;

        GovernorState() {}
    }

    // ── Capture (HEAD of AbstractMinecart.tick()) ──────────────────────

    /**
     * Record the cart's velocity at the very start of its tick, before
     * any physics mutations occur.  Called from the mixin HEAD inject.
     */
    public static void captureStartVelocity(AbstractMinecart cart) {
        if (!SpeedLimitService.isGovernorEnabled()) return;
        if (cart.level().isClientSide()) return;

        UUID id = cart.getUUID();
        GovernorState gs = STATE.computeIfAbsent(id, k -> new GovernorState());
        Vec3 m = cart.getDeltaMovement();
        gs.vStartX = m.x;
        gs.vStartZ = m.z;
        gs.lastTickId = cart.level().getGameTime();
    }

    // ── Finalize (end of Phase B) ──────────────────────────────────────

    /**
     * Apply the governor to one cart.  Must be called exactly once per
     * cart at the end of Phase B, after all other systems have written
     * velocity.
     * <p>
     * Kinematic pipeline:
     * <ol>
     *   <li>Decompose current motion into along-rail scalar + tangent.</li>
     *   <li>Compute scalar acceleration = (vNow - vStart) / dt.</li>
     *   <li>Clamp acceleration by aCapUp/aCapDown.</li>
     *   <li>(Optional) Clamp jerk if jerkCap &gt; 0.</li>
     *   <li>(Optional) Apply headroom scaling if gamma &gt; 0.</li>
     *   <li>Rebuild velocity vector from the governed scalar.</li>
     *   <li>Clamp final speed to the real speed cap.</li>
     *   <li>ONE setDeltaMovement().</li>
     * </ol>
     */
    public static void finalize(AbstractMinecart cart) {
        if (!SpeedLimitService.isGovernorEnabled()) return;
        if (cart.level().isClientSide()) return;

        UUID id = cart.getUUID();
        GovernorState gs = STATE.get(id);
        if (gs == null) {
            // No capture for this cart (e.g. freshly spawned) — skip this tick
            return;
        }

        long currentTick = cart.level().getGameTime();
        // Garbage-collect stale entries every 200 ticks
        if (currentTick - lastGcTick >= 200) {
            lastGcTick = currentTick;
            STATE.entrySet().removeIf(e -> currentTick - e.getValue().lastTickId > 100);
        }

        Vec3 motion = cart.getDeltaMovement();

        // ── Tangent direction ──────────────────────────────────────
        Vec3 tangent = TrainManager.getCartForwardDir(cart);
        // Project current horizontal motion onto the tangent
        double vScalar = motion.x * tangent.x + motion.z * tangent.z;
        // Keep sign: positive = along tangent, negative = against
        double vSign = Math.signum(vScalar);
        double vNowBpt = Math.abs(vScalar);

        // ── Start-of-tick scalar ───────────────────────────────────
        // Project start-of-tick vector onto the FINAL tangent.
        // Using the same tangent for both prevents acceleration spikes
        // when the cart rounds a curve/switch and the tangent changes.
        double vStartProj = gs.vStartX * tangent.x + gs.vStartZ * tangent.z;
        double vStartBpt = Math.abs(vStartProj);

        // ── Physics params ─────────────────────────────────────────
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);

        // Read bpt values from params (canonical conversion site in TrainPhysicsParams)
        double aCapUpBpt2   = params.aCapUpBpt2();
        double aCapDownBpt2 = params.aCapDownBpt2();
        double jerkCapBpt3  = params.jerkCapBpt3();
        double gamma        = params.gamma();

        // ── Boosted-mode brake penalty ─────────────────────────────
        // When the train is in boosted mode, braking is less effective
        // (harder to slow down at high speed).
        boolean boosted = TrainBoostState.isBoosted(cart);
        if (boosted) {
            double brakePenalty = MinecartOverhaulConfig.BOOSTED_BRAKE_PENALTY.get();
            aCapDownBpt2 *= brakePenalty;
        }

        // ── Speed cap ──────────────────────────────────────────────
        double vCapBpt = boosted ? params.vCapPoweredBpt() : params.vCapBaseBpt();
        double failsafeBpt = SpeedLimitService.getFailsafeCapBpt();
        vCapBpt = Math.min(vCapBpt, failsafeBpt);

        // ── Compute raw acceleration ───────────────────────────────
        double aRawBpt2 = vNowBpt - vStartBpt; // positive = speeding up

        // ── Clamp acceleration ─────────────────────────────────────
        double aClampedBpt2 = aRawBpt2;

        if (aRawBpt2 > 0) {
            // Speeding up — apply upward accel cap
            double capUp = aCapUpBpt2;

            // Optional headroom scaling: reduce cap as we approach vCap
            if (gamma > 0 && vCapBpt > 0) {
                double headroom = Math.max(0, (vCapBpt - vStartBpt) / vCapBpt);
                double scale = Math.pow(headroom, gamma);
                capUp *= scale;
            }

            aClampedBpt2 = Math.min(aRawBpt2, capUp);
        } else if (aRawBpt2 < 0) {
            // Slowing down — apply braking accel cap
            aClampedBpt2 = Math.max(aRawBpt2, -aCapDownBpt2);
        }

        // ── Optional jerk limiting ─────────────────────────────────
        if (jerkCapBpt3 > 0) {
            double jRaw = aClampedBpt2 - gs.aPrevBpt2;
            if (Math.abs(jRaw) > jerkCapBpt3) {
                double jClamped = Math.copySign(jerkCapBpt3, jRaw);
                aClampedBpt2 = gs.aPrevBpt2 + jClamped;
            }
        }

        // ── Reconstruct governed speed ─────────────────────────────
        double vGovernedBpt = vStartBpt + aClampedBpt2;

        // Clamp to speed cap
        vGovernedBpt = Math.min(vGovernedBpt, vCapBpt);
        // Clamp to non-negative (can't go backwards from the governor)
        vGovernedBpt = Math.max(vGovernedBpt, 0.0);

        // ── Preserve Y component ───────────────────────────────────
        // Y velocity is managed by gravity/slope systems — leave it alone.
        double vy = motion.y;

        // ── Rebuild vector ─────────────────────────────────────────
        double vFinalScalar = vGovernedBpt * vSign;
        // If the cart was effectively stationary and still is, don't override
        if (vNowBpt < 1e-6 && vGovernedBpt < 1e-6) {
            // No change needed — store state and return
            gs.aPrevBpt2 = 0;
            return;
        }

        double govX = tangent.x * vFinalScalar;
        double govZ = tangent.z * vFinalScalar;

        // ── Debug logging ──────────────────────────────────────────
        boolean debug = MinecartOverhaulConfig.DEBUG_MOTION_GOVERNOR.get();
        boolean changed = Math.abs(aClampedBpt2 - aRawBpt2) > 1e-6
                       || vGovernedBpt < vNowBpt - 1e-6;
        if (debug && changed) {
            LOGGER.info("[Governor] {} v={} bpt ({} bps) -> {} bpt ({} bps)  a={} -> {} bpt²  cap={} bpt ({} bps)",
                    cart.getStringUUID().substring(0, 8),
                    String.format("%.4f", vStartBpt), String.format("%.1f", vStartBpt * 20),
                    String.format("%.4f", vGovernedBpt), String.format("%.1f", vGovernedBpt * 20),
                    String.format("%.6f", aRawBpt2), String.format("%.6f", aClampedBpt2),
                    String.format("%.4f", vCapBpt), String.format("%.1f", vCapBpt * 20));
        }

        // ── Single write ───────────────────────────────────────────
        cart.setDeltaMovement(govX, vy, govZ);

        // ── Track governor clamping for coupler-break suppression ──
        // If the governor reduced the cart's speed, record it so
        // TrainWatcher can avoid breaking couplers due to governor artifacts.
        if (vGovernedBpt < vNowBpt - 1e-6) {
            CLAMPED_THIS_TICK.add(cart.getUUID());
        }

        // ── Store state for next tick ──────────────────────────────
        gs.aPrevBpt2 = aClampedBpt2;
        // ── Behavior validation check ───────────────────────────
        // When enabled, warns if the governor intervened more than 2× the
        // acceleration cap — would indicate a bug in caching or optimization.
        if (MinecartOverhaulConfig.PERF_DEBUG.get()
                && MinecartOverhaulConfig.VALIDATE_NO_BEHAVIOR_CHANGE.get()
                && vNowBpt > 0.01) {
            double interventionBpt = Math.abs(vGovernedBpt - vNowBpt);
            double maxExpected = Math.max(aCapUpBpt2, aCapDownBpt2) * 2.0;
            if (interventionBpt > maxExpected) {
                LOGGER.warn("[Governor VALIDATE] {} intervention={} bpt > expected max={} bpt  vNow={} vGov={} cap={}",
                        cart.getStringUUID().substring(0, 8),
                        String.format("%.6f", interventionBpt),
                        String.format("%.6f", maxExpected),
                        String.format("%.6f", vNowBpt),
                        String.format("%.6f", vGovernedBpt),
                        String.format("%.6f", vCapBpt));
            }
        }
    }

    // ── Cleanup ────────────────────────────────────────────────────────

    /** Remove state for a cart that was removed or unloaded. */
    public static void remove(UUID cartId) {
        STATE.remove(cartId);
    }

    /** Clear all governor state (server shutdown / dimension unload). */
    public static void clearAll() {
        STATE.clear();
    }
}
