package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.CartMass;
import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainRoute;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Unchained pushing: loose carts that touch on one rail route form a short-lived, unsaved push group. The group is
 * solved with the tension solver ({@link TrainTension#solve}) with no pull limit at a contact and a compression limit
 * of {@code bufferLimit}, so engine force, cart mass (cargo included) and slope are shared by the whole group. A contact
 * that would have to pull lets go (never tears). Server thread only. Acts only when {@code tension.enabled} and
 * {@code tension.pushing} are both true; otherwise nothing here runs and nothing is stored.
 * <p>
 * A linked train may be the rear end of a group (it keeps its own chain rules and drives the group kinematically);
 * the pushed carts themselves must be loose.
 */
public final class PushContacts {
    private PushContacts() {}

    /** Rear cart pushes front cart. */
    private static final class Contact {
        final AbstractMinecart rear, front;
        int positive;
        Contact(AbstractMinecart rear, AbstractMinecart front) { this.rear = rear; this.front = front; }
    }

    private static final Map<Long, Contact> CONTACTS = new LinkedHashMap<>();
    /** pair key -> game time until which the pair may not re-form. */
    private static final Map<Long, Long> COOLDOWN = new HashMap<>();
    private static final double TENSION_EPS = 1.0e-3;
    private static final double TARGET_HOLD = 0.9;
    private static final double SPACING = 1.10;
    private static final double MIN_GAP = 0.98;
    private static final long RELEASE_COOLDOWN = 4L;
    private static final long STALL_COOLDOWN = 20L;
    private static final int DETECT_CART_LIMIT = 256;

    // ─── Public surface ────────────────────────────────────────────────

    /** Number of live contacts (test seam). */
    public static int size() { return CONTACTS.size(); }

    /** Drop all contacts (server stop, config off). */
    public static void clearAll() {
        CONTACTS.clear();
        COOLDOWN.clear();
    }

    /** True when {@code cart} is a member of an active push contact. */
    public static boolean inContact(AbstractMinecart cart) {
        if (CONTACTS.isEmpty()) return false;
        for (Contact c : CONTACTS.values()) if (c.rear == cart || c.front == cart) return true;
        return false;
    }

    /** True when the pair is an active contact (either order). */
    public static boolean isContact(AbstractMinecart a, AbstractMinecart b) {
        return CONTACTS.containsKey(key(a, b));
    }

    private static boolean enabled() {
        return TrainPhysicsRegistry.tensionEnabled() && MinecartOverhaulConfig.TENSION_PUSHING.get();
    }

    // ─── Resolver hook ─────────────────────────────────────────────────

    /**
     * Called by the unlinked-pair resolver for an overlapping pair. Returns true when the pair is in an active contact
     * or was just captured (momentum shared, no bounce); the resolver then skips it. False leaves today's path
     * (fast closing speed, pushing off, not on one route).
     */
    public static boolean handlePair(AbstractMinecart a, AbstractMinecart b) {
        if (!enabled() || a.level().isClientSide()) return false;
        if (CONTACTS.containsKey(key(a, b))) return true;
        long now = a.level().getGameTime();
        Pair p = classify(a, b, now);
        if (p == null || !register(p.rear, p.front)) return false;
        shareMomentum(p);
        return true;
    }

    // ─── Per-tick entry (end of TrainManager.solveTrains) ──────────────

    public static void tick(List<AbstractMinecart> carts) {
        if (!enabled()) {
            if (!CONTACTS.isEmpty()) CONTACTS.clear();
            return;
        }
        if (carts.isEmpty() || carts.get(0).level().isClientSide()) return;
        long now = carts.get(0).level().getGameTime();
        if (!COOLDOWN.isEmpty()) COOLDOWN.values().removeIf(t -> t <= now);
        detect(carts, now);
        if (CONTACTS.isEmpty()) return;
        validate();
        if (CONTACTS.isEmpty()) return;
        solveGroups(now);
    }

    // ─── Detection ─────────────────────────────────────────────────────

    private record Pair(AbstractMinecart rear, AbstractMinecart front, Vec3 travel, double alongRear, double alongFront) {}

    private static void detect(List<AbstractMinecart> carts, long now) {
        int n = carts.size();
        if (n < 2 || n > DETECT_CART_LIMIT) return;
        double reach = MinecartOverhaulConfig.TENSION_PUSH_CONTACT_GAP.get();
        for (int i = 0; i < n; i++) {
            AbstractMinecart a = carts.get(i);
            if (!a.isAlive()) continue;
            for (int j = i + 1; j < n; j++) {
                AbstractMinecart b = carts.get(j);
                if (!b.isAlive() || Math.abs(a.getX() - b.getX()) > reach || Math.abs(a.getZ() - b.getZ()) > reach) continue;
                if (CONTACTS.containsKey(key(a, b))) continue;
                Pair p = classify(a, b, now);
                if (p != null) register(p.rear, p.front);
            }
        }
    }

    private static boolean usable(AbstractMinecart c) {
        return c.isAlive() && !c.noPhysics && !c.level().isClientSide() && !CrashHandler.isDoomed(c)
                && !TrainManager.isRailDetached(c) && TrainRoute.at(c) != null;
    }

    /** A held brake, brake input or reverse input: the cart neither pushes nor is captured. */
    private static boolean inhibited(AbstractMinecart c) {
        var data = c.getPersistentData();
        return TrainBoostState.isBrakeHold(c) || data.getBoolean(TrainManager.IS_DECEL)
                || data.getBoolean(TrainManager.IS_BACKWARD);
    }

    private static boolean loose(AbstractMinecart c) {
        return !TrainManager.hasFrontLink(c) && !TrainManager.hasBackLink(c);
    }

    /** Decides whether a touching pair may become a push contact, and which cart pushes. Null = no. */
    private static Pair classify(AbstractMinecart a, AbstractMinecart b, long now) {
        if (a == b || a.level() != b.level()) return null;
        // Cheap tests first: detect() runs this for every touching pair each tick (parked rows, coupled trains).
        if (!loose(a) && !loose(b)) return null;
        double contactGap = MinecartOverhaulConfig.TENSION_PUSH_CONTACT_GAP.get();
        if (a.position().distanceToSqr(b.position()) > contactGap * contactGap) return null;
        double dx = b.getX() - a.getX(), dz = b.getZ() - a.getZ();
        double hd = Math.sqrt(dx * dx + dz * dz);
        if (hd < 1.0e-6) return null;
        double ux = dx / hd, uz = dz / hd;
        Vec3 va = a.getDeltaMovement(), vb = b.getDeltaMovement();
        double alongA = (va.x * ux + va.z * uz) * 20.0;
        double alongB = (vb.x * ux + vb.z * uz) * 20.0;
        double closing = alongA - alongB;
        double mean = 0.5 * (alongA + alongB);
        // 0.05 b/s: an engine kick-start (0.2 b/s) against a resting cart must still count.
        if (Math.abs(mean) < 0.05) return null;
        if (closing < -0.3 || closing >= MinecartOverhaulConfig.TENSION_PUSH_CAPTURE_SPEED.get()) return null;
        boolean aRear = mean > 0.0;
        AbstractMinecart rear = aRear ? a : b, front = aRear ? b : a;
        if (!loose(front)) return null;
        // A running engine in front drives itself; a cart trailing it is never "pushing" it (the contact would only
        // pull, release, re-form and drag the engine every few ticks).
        if (isEngine(front) && !isEngine(rear)) return null;
        if (inhibited(rear) || inhibited(front)) return null;
        Long cool = COOLDOWN.get(key(a, b));
        if (cool != null && cool > now) return null;
        if (a.isPassengerOfSameVehicle(b) || !usable(a) || !usable(b)) return null;
        Vec3 u = new Vec3(ux, 0.0, uz);
        Vec3 travel = aRear ? u : u.scale(-1.0);
        if (TrainRoute.order(rear, front, travel) == null) return null;
        double sign = aRear ? 1.0 : -1.0;
        return new Pair(rear, front, travel, (aRear ? alongA : alongB) * sign, (aRear ? alongB : alongA) * sign);
    }

    private static boolean register(AbstractMinecart rear, AbstractMinecart front) {
        for (Contact c : CONTACTS.values()) {
            if (c.rear == rear || c.front == front) return false;   // one contact per side
        }
        // group length (counting this contact) must stay within maxTrainLength
        int len = 2;
        AbstractMinecart cur = rear;
        for (int guard = 0; guard < 64; guard++) {
            Contact behind = null;
            for (Contact c : CONTACTS.values()) if (c.front == cur) { behind = c; break; }
            if (behind == null) break;
            len++;
            cur = behind.rear;
        }
        cur = front;
        for (int guard = 0; guard < 64; guard++) {
            Contact ahead = null;
            for (Contact c : CONTACTS.values()) if (c.rear == cur) { ahead = c; break; }
            if (ahead == null) break;
            len++;
            cur = ahead.front;
        }
        if (len > MinecartOverhaulConfig.MAX_TRAIN_LENGTH.get()) return false;
        CONTACTS.put(key(rear, front), new Contact(rear, front));
        return true;
    }

    /** Perfectly inelastic hand-over at capture: both loose carts take the mass-weighted speed along the route. */
    private static void shareMomentum(Pair p) {
        double mR = CartMass.getCartMass(p.rear), mF = CartMass.getCartMass(p.front);
        double v = (mR * p.alongRear + mF * p.alongFront) / Math.max(1.0e-6, mR + mF);
        if (v < 0.0) v = 0.0;
        if (loose(p.rear)) setAlong(p.rear, p.travel, v);
        setAlong(p.front, p.travel, v);
    }

    /** Sets the cart's velocity to {@code bps} along its rail tangent oriented toward {@code travel}. */
    private static void setAlong(AbstractMinecart cart, Vec3 travel, double bps) {
        TrainRoute.Segment seg = TrainRoute.at(cart);
        if (seg == null) return;
        Vec3 t = orient(seg.tangent(), travel);
        cart.setDeltaMovement(t.scale(TrainRoute.pathSpeed(bps / 20.0, t)));
    }

    /** Centre gap the group settles at: the cart's own step plus its collision width (0.98) and a margin. */
    private static double targetGap(AbstractMinecart rear, AbstractMinecart front) {
        double step = Math.max(rear.getDeltaMovement().horizontalDistance(), front.getDeltaMovement().horizontalDistance());
        return Math.max(SPACING, 0.98 + 1.1 * step + 0.05);
    }

    /** Vanilla per-tick velocity factor applied after the move. */
    private static double slowdown(AbstractMinecart c) {
        double slow = c.isVehicle() ? 0.997 : 0.96;
        return c.isInWater() ? slow * 0.95 : slow;
    }

    private static Vec3 orient(Vec3 tangent, Vec3 travel) {
        return tangent.x * travel.x + tangent.z * travel.z < 0.0 ? tangent.scale(-1.0) : tangent;
    }

    // ─── Validation / release ──────────────────────────────────────────

    private static void validate() {
        double releaseGap = MinecartOverhaulConfig.TENSION_PUSH_RELEASE_GAP.get();
        Iterator<Contact> it = CONTACTS.values().iterator();
        while (it.hasNext()) {
            Contact c = it.next();
            boolean keep = usable(c.rear) && usable(c.front) && c.rear.level() == c.front.level()
                    && loose(c.front)
                    && c.rear.position().distanceTo(c.front.position()) <= Math.max(releaseGap, targetGap(c.rear, c.front) + 0.15);
            if (keep) {
                Vec3 d = c.front.position().subtract(c.rear.position());
                Vec3 travel = new Vec3(d.x, 0.0, d.z);
                keep = travel.lengthSqr() > 1.0e-8 && TrainRoute.order(c.rear, c.front, travel.normalize()) != null;
            }
            if (!keep) it.remove();
        }
    }

    private static void drop(Contact c, long now, long cooldownTicks) {
        CONTACTS.remove(key(c.rear, c.front));
        COOLDOWN.put(key(c.rear, c.front), now + cooldownTicks);
    }

    // ─── Group solve ───────────────────────────────────────────────────

    private static void solveGroups(long now) {
        Map<AbstractMinecart, Contact> byRear = new IdentityHashMap<>();
        Map<AbstractMinecart, Boolean> hasRear = new IdentityHashMap<>();
        for (Contact c : CONTACTS.values()) {
            byRear.put(c.rear, c);
            hasRear.put(c.front, Boolean.TRUE);
        }
        List<List<AbstractMinecart>> chains = new ArrayList<>();
        for (Contact c : CONTACTS.values()) {
            if (hasRear.containsKey(c.rear)) continue;
            List<AbstractMinecart> chain = new ArrayList<>();
            AbstractMinecart cur = c.rear;
            chain.add(cur);
            for (int guard = 0; guard < 64; guard++) {
                Contact nxt = byRear.get(cur);
                if (nxt == null) break;
                cur = nxt.front;
                chain.add(cur);
            }
            chains.add(chain);
        }
        for (List<AbstractMinecart> chain : chains) processChain(chain, now, 0);
    }

    private static Contact contactOf(AbstractMinecart rear, AbstractMinecart front) {
        return CONTACTS.get(key(rear, front));
    }

    private static boolean isEngine(AbstractMinecart c) {
        return c instanceof BlastFurnaceMinecartEntity bf && bf.isFueled();
    }

    private static void releaseChain(List<AbstractMinecart> chain, long now, long cooldown) {
        for (int i = 0; i + 1 < chain.size(); i++) {
            Contact c = contactOf(chain.get(i), chain.get(i + 1));
            if (c != null) drop(c, now, cooldown);
        }
    }

    /** chain = rear -> front. */
    private static void processChain(List<AbstractMinecart> chain, long now, int depth) {
        int n = chain.size();
        if (n < 2 || depth > 8) return;

        // Brake, reverse or a brake-hold on any member: the engine stops pushing and the front runs on alone.
        for (AbstractMinecart c : chain) {
            if (inhibited(c)) {
                releaseChain(chain, now, RELEASE_COOLDOWN);
                return;
            }
        }

        // Per-member forward direction (toward the next cart ahead; the last cart reuses its predecessor's).
        Vec3[] dir = new Vec3[n];
        for (int i = 0; i < n; i++) {
            AbstractMinecart from = i + 1 < n ? chain.get(i) : chain.get(i - 1);
            AbstractMinecart to = i + 1 < n ? chain.get(i + 1) : chain.get(i);
            Vec3 d = to.position().subtract(from.position());
            double h = Math.sqrt(d.x * d.x + d.z * d.z);
            if (h < 1.0e-6) { releaseChain(chain, now, RELEASE_COOLDOWN); return; }
            dir[i] = new Vec3(d.x / h, 0.0, d.z / h);
        }

        boolean anchor = !loose(chain.get(0));
        int first = anchor ? 1 : 0;
        int m = n - first;
        if (m < 1) return;

        // Measured group speed: slowest member along the route (a blocked cart holds the group back).
        double s0 = Double.POSITIVE_INFINITY;
        for (int i = first; i < n; i++) {
            Vec3 v = chain.get(i).getDeltaMovement();
            s0 = Math.min(s0, (v.x * dir[i].x + v.z * dir[i].z) * 20.0 / slowdown(chain.get(i)));
        }
        double anchorSpeed = 0.0;
        if (anchor) {
            Vec3 v = chain.get(0).getDeltaMovement();
            anchorSpeed = (v.x * dir[0].x + v.z * dir[0].z) * 20.0;
        }
        if (s0 < 0.0) s0 = 0.0;

        double s1;
        if (anchor) {
            // Kinematic pusher: the loose carts take the chain's speed (they never out-run it while in contact).
            s1 = Math.max(0.0, anchorSpeed);
        } else {
            TensionSettings ts = TrainPhysicsRegistry.tension();
            AbstractMinecart lead = chain.get(n - 1);
            AbstractMinecart paramCart = lead;
            for (AbstractMinecart c : chain) if (isEngine(c)) { paramCart = c; break; }
            TrainPhysicsParams.Tension tp = TrainPhysicsManager.getParams(paramCart).tension();
            double[] mass = new double[m], f = new double[m], rho = new double[m];
            double[] t = new double[Math.max(0, m - 1)], b = new double[Math.max(0, m - 1)];
            double drag = tp.airDrag() * s0 * s0;
            double target = 0.0;
            boolean engine = false;
            double gradeLoad = 0.0;                  // > 0: the group as a whole faces a climb
            for (int j = 0; j < m; j++) {            // front first
                int idx = n - 1 - j;
                AbstractMinecart cart = chain.get(idx);
                mass[j] = CartMass.getCartMass(cart);
                double phi = TrainPhysicsState.gradeToward(cart, dir[idx]);
                gradeLoad += mass[j] * phi;
                boolean rail = s0 < 20.0 && SpeedLimitService.isOnActivePoweredRail(cart);
                rho[j] = mass[j] * (tp.rolling() + tp.gradeAccel() * phi - (rail ? tp.railAssist() : 0.0)) + drag;
                if (cart instanceof BlastFurnaceMinecartEntity bf && bf.isFueled()) {
                    double rated = TrainTension.engineRatedSpeed(bf, ts);
                    f[j] = TrainTension.pull(rated, tp.enginePull(), s0);
                    target = Math.max(target, rated);
                    engine = true;
                }
            }
            java.util.Arrays.fill(t, 1.0e9);
            java.util.Arrays.fill(b, tp.bufferLimit());
            TrainTension.Result r = TrainTension.solve(mass, f, rho, s0, t, b);

            // Acceleration actually used this tick. Above the engine's rated speed the engine holds speed (it only
            // brakes itself), so it applies no pull and the contact forces are re-derived for that acceleration:
            // downhill the unpowered front then wants to out-run the hold and its contact lets go (runaway).
            boolean hold = engine && s0 > target;
            double aUsed = hold ? (target - s0) * TARGET_HOLD * 20.0 : r.a;
            double[] ten = r.tension;
            if (hold) {
                // draft_k = sum_{i<=k}(applied_i - rho_i - m_i * aUsed), front first, engines apply nothing.
                double acc = 0.0;
                for (int k = 0; k < m - 1; k++) {
                    acc += -rho[k] - mass[k] * aUsed;
                    ten[k] = acc;
                }
            }

            // A contact that would have to pull lets go after pushReleaseTicks in a row (never tears).
            int need = MinecartOverhaulConfig.TENSION_PUSH_RELEASE_TICKS.get();
            for (int k = 0; k < m - 1; k++) {
                int frontIdx = n - 1 - k;
                Contact c = contactOf(chain.get(frontIdx - 1), chain.get(frontIdx));
                if (c == null) continue;
                if (ten[k] > TENSION_EPS) {
                    if (++c.positive >= need) {
                        drop(c, now, RELEASE_COOLDOWN);
                        // re-solve the two halves on their own
                        processChain(new ArrayList<>(chain.subList(0, frontIdx)), now, depth + 1);
                        processChain(new ArrayList<>(chain.subList(frontIdx, n)), now, depth + 1);
                        return;
                    }
                } else {
                    c.positive = 0;
                }
            }
            s1 = s0 + aUsed / 20.0;
            if (s1 <= 0.0) {
                // Nothing keeps the group moving. No engine: normal physics. An engine too weak on a climb: let go so
                // gravity rolls the carts back. An engine too weak on the level: the group stays stalled in contact
                // (the load does not move; releasing would let the engine bounce it along in bumps).
                if (!engine || r.a < 0.0 && s0 < 0.05 && gradeLoad > 0.0) {
                    releaseChain(chain, now, engine ? STALL_COOLDOWN : RELEASE_COOLDOWN);
                    return;
                }
                s1 = 0.0;
            } else if (!engine && s1 < 0.05) {
                releaseChain(chain, now, RELEASE_COOLDOWN);
                return;
            }
        }

        // Hard limits: wall stop, water, hard decel constraints, failsafe cap.
        s1 = Math.min(s1, SpeedLimitService.getFailsafeCapBpt() * 20.0);
        for (int i = first; i < n; i++) {
            AbstractMinecart c = chain.get(i);
            if (c.isInWater()) s1 = Math.min(s1, 4.0);
            if (MotionGovernorFinalizer.hasHardConstraint(c)) {
                s1 = Math.min(s1, MotionGovernorFinalizer.hardLimitBpt(c) * 20.0);
            }
        }
        AbstractMinecart head = chain.get(n - 1);
        if (head.horizontalCollision && head.getDeltaMovement().horizontalDistance() < 0.003) s1 = 0.0;
        if (s1 < 0.0) s1 = 0.0;

        // Entity.move() stops a cart against the minecart ahead, so the engine (which can tick before the cart ahead)
        // needs a gap of at least its step to keep moving. The cart ahead is therefore eased out to a speed-dependent
        // target gap (it only ever runs a little faster than the cart behind, never pulls it).
        double lead = 0.0;
        for (int i = first; i < n; i++) {
            AbstractMinecart c = chain.get(i);
            TrainRoute.Segment seg = TrainRoute.at(c);
            if (seg == null) continue;
            if (i > first || anchor) {
                AbstractMinecart rear = chain.get(i - 1);
                double err = targetGap(rear, c) - rear.position().distanceTo(c.position());
                lead += Math.max(-0.005, Math.min(0.05, err * 0.4)) * 20.0;
            }
            Vec3 tan = orient(seg.tangent(), dir[i]);
            c.setDeltaMovement(tan.scale(TrainRoute.pathSpeed((s1 + lead) / 20.0, tan)));
        }
        // Spacing by position only (no impulse): only a real overlap is relieved.
        for (int i = n - 1; i >= 1; i--) {
            AbstractMinecart rear = chain.get(i - 1), front = chain.get(i);
            if (rear.position().distanceTo(front.position()) < MIN_GAP) {
                TrainManager.recoverSpacing(rear, front, SPACING);
            }
        }
    }

    private static long key(AbstractMinecart a, AbstractMinecart b) {
        long lo = Math.min(a.getId(), b.getId()), hi = Math.max(a.getId(), b.getId());
        return (lo << 32) | (hi & 0xFFFFFFFFL);
    }
}
