package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainRoute;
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
 *   <li>{@link #captureTickEndVelocity(AbstractMinecart)} (RETURN of the same tick)
 *       and {@link #rebaseExternalImpulses(AbstractMinecart)} (top of Phase B) exempt
 *       impulses OO did not make: velocity that changed in between is moved into the
 *       start velocity instead of being clamped as cart acceleration.</li>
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

    /**
     * Per-cart governor state (kept across ticks for jerk limiting) for carts that cannot
     * hold it themselves. OO carts implement {@link OOGovernorHolder} and keep their state
     * on the instance; only foreign (non-OO) carts use this UUID map.
     */
    private static final Map<UUID, GovernorState> STATE = new HashMap<>();
    private static long lastGcTick = -1;

    // Config values read by finalize(), snapshotted once per governor pass in beginFinalize().
    private static boolean cfgGovernorEnabled;
    private static boolean cfgExemptBrakes;
    private static boolean cfgDebug;
    private static boolean cfgPerfDebug;

    /** Sentinel for "never" tick stamps (far from any real game time, overflow-safe). */
    private static final long NEVER = -1_000_000L;

    /**
     * Returns {@code true} if the governor clamped (reduced) this cart's
     * speed during the current or previous tick.  The watcher pass runs
     * before the governor pass, so it sees last tick's clamp.  Used by
     * TrainWatcher to avoid breaking couplers due to governor-induced
     * deceleration.
     */
    public static boolean wasClampedThisTick(AbstractMinecart cart) {
        GovernorState gs = get(cart);
        if (gs == null) return false;
        long diff = cart.level().getGameTime() - gs.lastClampTick;
        return diff >= 0 && diff <= 1;
    }

    /**
     * Start of a governor pass (called once per Phase-B END pass, before the first
     * {@link #finalize}).  Clamp records are stamped per cart with the game tick
     * ({@code lastClampTick}), so nothing is reset here; the config values the pass
     * reads are snapshotted once instead of once per cart.
     */
    public static void beginFinalize() {
        cfgGovernorEnabled = SpeedLimitService.isGovernorEnabled();
        cfgExemptBrakes = MinecartOverhaulConfig.GOVERNOR_EXEMPT_BRAKES.get();
        cfgDebug = MinecartOverhaulConfig.DEBUG_MOTION_GOVERNOR.get();
        cfgPerfDebug = MinecartOverhaulConfig.PERF_DEBUG.get();
    }

    /**
     * Mark that something deliberately removed speed from this cart this tick
     * (rail brake, rider brake, crash bleed, collision impulse).  When
     * {@link MinecartOverhaulConfig#GOVERNOR_EXEMPT_BRAKES} is on, the governor
     * then lets that deceleration through uncapped instead of restoring it.
     */
    public static void markHardDecel(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;
        GovernorState gs = getOrCreate(cart);
        long tick = cart.level().getGameTime();
        double limit = cart.getDeltaMovement().horizontalDistance();
        gs.hardLimitBpt = gs.hardDecelTick == tick ? Math.min(gs.hardLimitBpt, limit) : limit;
        gs.hardDecelTick = tick;
    }

    // ── Per-cart state ─────────────────────────────────────────────────

    /** Governor state of one cart. Public only so {@link OOGovernorHolder} carts can hold it. */
    public static final class GovernorState {
        /** Along-rail scalar acceleration applied last tick (bpt²). */
        double aPrevBpt2;
        /** Game-time tick when this state was last touched. */
        long lastTickId;
        /** Raw velocity captured at HEAD of tick() as 3 doubles (avoids Vec3 allocation). */
        double vStartX, vStartZ;
        /** Tick-start speed along the rail for the train governor. */
        double vStartPath;
        double vStartPathScale = 1.0;
        /** Raw velocity at the RETURN of tick() (end of the cart's own tick), see captureTickEndVelocity. */
        double vEndX, vEndZ;
        /** Game tick on which vEnd was captured, and on which external impulses were rebased. */
        long tickEndStamp = NEVER;
        long rebasedTick = NEVER;
        /** Game tick of the last deliberate (external) deceleration, see markHardDecel. */
        long hardDecelTick = NEVER;
        /** Strongest speed constraint at its mutation site, before a later drive write. */
        double hardLimitBpt = Double.POSITIVE_INFINITY;
        /** Game tick on which the governor last reduced this cart's speed. */
        long lastClampTick = NEVER;
        /** Whether the train was boosted on the previous governor pass. */
        boolean boostedPrev;
        /** True while speed is being eased down from the powered cap after boost loss. */
        boolean easingFromBoost;

        GovernorState() {}
    }

    /** State of this cart: the holder field for OO carts, the UUID map for foreign carts. */
    private static GovernorState get(AbstractMinecart cart) {
        if (cart instanceof OOGovernorHolder h) return h.oo$getGovernorState();
        return STATE.get(cart.getUUID());
    }

    private static GovernorState getOrCreate(AbstractMinecart cart) {
        if (cart instanceof OOGovernorHolder h) {
            GovernorState gs = h.oo$getGovernorState();
            if (gs == null) {
                gs = new GovernorState();
                h.oo$setGovernorState(gs);
            }
            return gs;
        }
        return STATE.computeIfAbsent(cart.getUUID(), k -> new GovernorState());
    }

    private static void removeState(AbstractMinecart cart) {
        if (cart instanceof OOGovernorHolder h) {
            h.oo$setGovernorState(null);
        } else {
            STATE.remove(cart.getUUID());
        }
    }

    // ── Capture (HEAD of AbstractMinecart.tick()) ──────────────────────

    /**
     * Record the cart's velocity at the very start of its tick, before
     * any physics mutations occur.  Called from the mixin HEAD inject.
     */
    public static void captureStartVelocity(AbstractMinecart cart) {
        if (!SpeedLimitService.isGovernorEnabled()) return;
        if (cart.level().isClientSide()) return;

        long now = cart.level().getGameTime();
        if (cart instanceof OOGovernorHolder h) {
            // Instance state has no sweep, so replay the map's schedule: the 200-tick GC
            // (run at the END pass, after this tick's captures, hence lastGcTick < now)
            // drops an entry only if the latest sweep found it stale (> 100 ticks since
            // its last capture). Earlier sweeps are 200+ ticks apart, so the latest one
            // decides. Never captured (lastTickId == 0) is left alone.
            GovernorState old = h.oo$getGovernorState();
            if (old != null && old.lastTickId != 0
                    && (old.lastTickId > now
                        || (lastGcTick >= 0 && lastGcTick < now
                            && lastGcTick - old.lastTickId > 100))) {
                h.oo$setGovernorState(null);
            }
        }
        GovernorState gs = getOrCreate(cart);
        Vec3 m = cart.getDeltaMovement();
        gs.vStartX = m.x;
        gs.vStartZ = m.z;
        TrainRoute.Segment rail = TrainRoute.at(cart);
        gs.vStartPathScale = rail == null ? 1.0 : TrainRoute.pathSpeed(1.0, rail.tangent());
        gs.vStartPath = m.horizontalDistance() * gs.vStartPathScale;
        gs.lastTickId = now;
    }

    /**
     * Record the cart's velocity at the end of its own tick (RETURN of
     * {@code AbstractMinecart.tick()}).  Everything between this point and the
     * start of OO's Phase-B pass (entities ticking after the cart, player
     * packets and pushes, explosions, other mods) is an external impulse.
     */
    public static void captureTickEndVelocity(AbstractMinecart cart) {
        if (!SpeedLimitService.isGovernorEnabled()) return;
        if (cart.level().isClientSide()) return;

        GovernorState gs = get(cart);
        long now = cart.level().getGameTime();
        if (gs == null || gs.lastTickId != now) return;
        Vec3 m = cart.getDeltaMovement();
        gs.vEndX = m.x;
        gs.vEndZ = m.z;
        gs.tickEndStamp = now;
    }

    /**
     * Call at the very start of OO's Phase-B pass, before any OO system writes
     * velocity.  Velocity that changed since the cart's own tick ended was not
     * produced by OO or vanilla rail physics: it is shifted into the start-of-tick
     * velocity so the acceleration caps do not squash it (explosion launches,
     * shoves, other mods' boosters).  The speed cap still applies.
     * <p>
     * Runs for the cart's whole train on the first call so that a train-wide write by
     * an earlier cart's pass is never mistaken for an external impulse on a later cart.
     */
    public static void rebaseExternalImpulses(AbstractMinecart cart) {
        if (!SpeedLimitService.isGovernorEnabled()) return;
        if (cart.level().isClientSide()) return;

        long now = cart.level().getGameTime();
        GovernorState own = get(cart);
        if (own != null && own.rebasedTick == now) return;

        rebaseOne(cart, now);
        for (AbstractMinecart c : TrainManager.getTrainCarts(cart)) {
            if (c != cart) rebaseOne(c, now);
        }
    }

    private static void rebaseOne(AbstractMinecart cart, long now) {
        GovernorState gs = get(cart);
        if (gs == null || gs.rebasedTick == now) return;
        gs.rebasedTick = now;
        if (gs.lastTickId != now || gs.tickEndStamp != now) return;
        Vec3 m = cart.getDeltaMovement();
        gs.vStartX += m.x - gs.vEndX;
        gs.vStartZ += m.z - gs.vEndZ;
        gs.vStartPath = Math.hypot(gs.vStartX, gs.vStartZ) * gs.vStartPathScale;
        gs.vEndX = m.x;
        gs.vEndZ = m.z;
    }

    // ── Finalize (end of Phase B) ──────────────────────────────────────

    /** Whether a deliberate constraint has already reduced this member this tick. */
    public static boolean hasHardConstraint(AbstractMinecart cart) {
        GovernorState gs = get(cart);
        return gs != null && gs.hardDecelTick == cart.level().getGameTime();
    }

    /** Retained same-tick hard speed limit; absent constraints have an infinite limit. */
    public static double hardLimitBpt(AbstractMinecart cart) {
        GovernorState gs = get(cart);
        return gs != null && gs.hardDecelTick == cart.level().getGameTime()
                ? gs.hardLimitBpt : Double.POSITIVE_INFINITY;
    }

    /** True while the common drive is easing down after boost loss. */
    public static boolean isTrainEasing(AbstractMinecart controller) {
        GovernorState gs = get(controller);
        return gs != null && (gs.easingFromBoost || (gs.boostedPrev && !TrainBoostState.isBoosted(controller)));
    }

    /** Followers may use bounded headroom, except during boost-loss easing, water or reverse limits. */
    public static double followCapBpt(AbstractMinecart cart, AbstractMinecart controller, double correction) {
        GovernorState gs = get(controller);
        double headroom = gs != null && (gs.easingFromBoost || (gs.boostedPrev && !TrainBoostState.isBoosted(controller)))
                ? 0.0 : correction;
        double cap = Math.min(SpeedLimitService.getFailsafeCapBpt(), SpeedLimitService.getCapBpt(cart) + headroom);
        if (cart.isInWater()) cap = Math.min(cap, 0.2);
        if (controller.getPersistentData().getBoolean(TrainManager.IS_BACKWARD)) {
            cap = Math.min(cap, com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController.getReverseMaxBps(controller) / 20.0);
        }
        return cap;
    }

    /** Preserve clamp reporting for every member while skipping per-follower acceleration clamping. */
    public static void inheritTrainClamp(AbstractMinecart cart, AbstractMinecart controller) {
        GovernorState source = get(controller);
        GovernorState target = getOrCreate(cart);
        if (source != null) {
            target.lastClampTick = source.lastClampTick;
            target.boostedPrev = source.boostedPrev;
            target.easingFromBoost = source.easingFromBoost;
        }
    }

    /** Govern one train drive in path units; spacing is applied afterwards. */
    public static void finalizeTrain(AbstractMinecart controller) {
        finalizeCart(controller, true);
    }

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
        finalizeCart(cart, false);
    }

    private static void finalizeCart(AbstractMinecart cart, boolean train) {
        if (!cfgGovernorEnabled || TrainManager.isRailDetached(cart)) return;
        if (cart.level().isClientSide()) return;

        GovernorState gs = get(cart);
        if (gs == null) {
            // No capture for this cart (e.g. freshly spawned) — skip this tick
            return;
        }

        long currentTick = cart.level().getGameTime();
        // A capture from an earlier tick is stale (cart did not run tick() this
        // tick, or state was created by markHardDecel only): ignore and drop it.
        if (gs.lastTickId != currentTick) {
            removeState(cart);
            return;
        }

        // Garbage-collect stale entries every 200 ticks (also after a clock reset)
        if (currentTick < lastGcTick || currentTick - lastGcTick >= 200) {
            lastGcTick = currentTick;
            if (!STATE.isEmpty()) {
                STATE.entrySet().removeIf(e -> e.getValue().lastTickId > currentTick
                        || currentTick - e.getValue().lastTickId > 100);
            }
        }

        Vec3 motion = cart.getDeltaMovement();

        // ── Exact stationary early-out ─────────────────────────────
        // Raw start and final horizontal motion are both exactly zero: the full path
        // below computes vNow = vStart = 0 and a = 0, takes the non-reversal branch
        // (dot = 0), reaches vGoverned = 0 and returns at the "effectively stationary"
        // check with aPrev = 0 and no velocity write, whatever the physics params, tangent
        // or caps are.  The only params-dependent state is easingFromBoost, which that path
        // ends at false unless it entered the cap clamp already easing; so the shortcut is
        // taken only when easing cannot be set (boosted, or neither boost-loss nor easing
        // pending).  Otherwise fall through to the full path.
        if (motion.x == 0.0 && motion.z == 0.0 && gs.vStartX == 0.0 && gs.vStartZ == 0.0) {
            boolean boostedNow = TrainBoostState.isBoosted(cart);
            if (boostedNow || (!gs.boostedPrev && !gs.easingFromBoost)) {
                gs.boostedPrev = boostedNow;
                gs.easingFromBoost = false;
                gs.aPrevBpt2 = 0;
                return;
            }
        }

        // ── Tangent direction ──────────────────────────────────────
        TrainRoute.Segment rail = train ? TrainRoute.at(cart) : null;
        Vec3 tangent = rail == null ? TrainManager.getCartForwardDir(cart) : TrainRoute.travelTangent(cart, rail);
        double pathScale = rail == null ? 1.0 : TrainRoute.pathSpeed(1.0, tangent);
        // Project current horizontal motion onto the tangent
        double vScalar = rail == null ? motion.x * tangent.x + motion.z * tangent.z
                : motion.horizontalDistance() * pathScale;
        // Keep sign: positive = along tangent, negative = against
        double vSign = Math.signum(vScalar);
        double vNowBpt = Math.abs(vScalar);

        // ── Start-of-tick scalar ───────────────────────────────────
        // Project start-of-tick vector onto the FINAL tangent.
        // Using the same tangent for both prevents acceleration spikes
        // when the cart rounds a curve/switch and the tangent changes.
        double vStartProj = gs.vStartX * tangent.x + gs.vStartZ * tangent.z;
        double vStartBpt = rail == null ? Math.abs(vStartProj) : gs.vStartPath;

        // ── Physics params ─────────────────────────────────────────
        TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);

        // Read bpt values from params (canonical conversion site in TrainPhysicsParams)
        double aCapUpBpt2   = params.aCapUpBpt2() * pathScale;
        double aCapDownBpt2 = params.aCapDownBpt2() * pathScale;
        double jerkCapBpt3  = params.jerkCapBpt3() * pathScale;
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
        double vCapBpt = (boosted ? params.vCapPoweredBpt() : params.vCapBaseBpt()) * pathScale;
        double failsafeBpt = SpeedLimitService.getFailsafeCapBpt() * pathScale;
        vCapBpt = Math.min(vCapBpt, failsafeBpt);

        // Boost loss: ease the speed down to the base cap instead of snapping to it.
        if (gs.boostedPrev && !boosted) gs.easingFromBoost = true;
        if (boosted) gs.easingFromBoost = false;
        gs.boostedPrev = boosted;
        boolean easing = false;

        // ── Compute raw acceleration ───────────────────────────────
        double aRawBpt2 = vNowBpt - vStartBpt; // positive = speeding up

        // ── Clamp acceleration ─────────────────────────────────────
        double aClampedBpt2 = aRawBpt2;
        double vGovernedBpt;

        // Reversal = start and final horizontal motion vectors oppose each other.
        // The tangent can be a fixed rail-axis at low speed, so its sign says
        // nothing about heading; compare the motion vectors directly.
        double startFinalDot = gs.vStartX * motion.x + gs.vStartZ * motion.z;
        if (startFinalDot < -1e-6) {
            // Reversal inside this tick: the start velocity points against the
            // final motion.  Never re-inflate a rebound to the old speed.
            vGovernedBpt = Math.min(vNowBpt, vCapBpt);
            aClampedBpt2 = 0;
        } else {
            boolean exemptBrake = aRawBpt2 < 0
                    && gs.hardDecelTick == currentTick
                    && cfgExemptBrakes;

            if (exemptBrake) {
                // Deliberate external braking: no decel cap, no jerk.
                aClampedBpt2 = aRawBpt2;
            } else if (aRawBpt2 > 0) {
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

            // ── Optional jerk limiting (speed-up only) ─────────────
            // Deceleration onset is never delayed.
            if (jerkCapBpt3 > 0 && aClampedBpt2 > 0) {
                double jRaw = aClampedBpt2 - gs.aPrevBpt2;
                if (jRaw > jerkCapBpt3) {
                    // A speed-up request must never turn into a slow-down
                    aClampedBpt2 = Math.max(0.0, gs.aPrevBpt2 + jerkCapBpt3);
                }
            }

            // ── Reconstruct governed speed ─────────────────────────
            vGovernedBpt = vStartBpt + aClampedBpt2;

            // Clamp to speed cap (eased down after boost loss, never snapped)
            if (vGovernedBpt > vCapBpt) {
                if (gs.easingFromBoost) {
                    double eased = Math.max(vCapBpt, vStartBpt - aCapDownBpt2);
                    vGovernedBpt = Math.min(vGovernedBpt, Math.min(eased, failsafeBpt));
                    easing = vGovernedBpt > vCapBpt;
                } else {
                    vGovernedBpt = vCapBpt;
                }
            }
            if (!easing) gs.easingFromBoost = false;
        }
        // Clamp to non-negative (can't go backwards from the governor)
        vGovernedBpt = Math.max(vGovernedBpt, 0.0);

        // ── Preserve Y component ───────────────────────────────────
        // Y velocity is managed by gravity/slope systems — leave it alone.
        double vy = rail == null ? motion.y : tangent.y * vGovernedBpt * vSign;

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

        // Low-speed heading: the tangent can be rail-shape based and disagree with
        // the real heading, so scale the existing horizontal motion instead.
        double hMotion = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (rail == null && hMotion > 1e-9 && vNowBpt < 0.01) {
            double scale = vGovernedBpt / hMotion;
            govX = motion.x * scale;
            govZ = motion.z * scale;
        }

        // ── Debug logging ──────────────────────────────────────────
        boolean debug = cfgDebug;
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
        // If the governor reduced the cart's speed, stamp the tick so
        // TrainWatcher can avoid breaking couplers due to governor artifacts.
        if (vGovernedBpt < vNowBpt - 1e-6 && !easing) {
            gs.lastClampTick = currentTick;
        }

        // ── Store state for next tick ──────────────────────────────
        gs.aPrevBpt2 = aClampedBpt2;
        // ── Behavior validation check ───────────────────────────
        // When enabled, warns if the governor intervened more than 2× the
        // acceleration cap — would indicate a bug in caching or optimization.
        if (cfgPerfDebug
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

    /**
     * Remove the UUID-map state only (foreign carts). Does NOT touch the instance state
     * of OO carts; callers that have the cart must use {@link #remove(AbstractMinecart)}.
     */
    public static void remove(UUID cartId) {
        STATE.remove(cartId);
    }

    /** Remove state for a cart, wherever it is kept (holder field or UUID map). */
    public static void remove(AbstractMinecart cart) {
        removeState(cart);
    }

    /** Clear all governor state (server shutdown / dimension unload). */
    public static void clearAll() {
        STATE.clear();
        lastGcTick = -1;
    }
}
