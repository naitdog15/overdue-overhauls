package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.CartMass;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainRoute;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tension-budget train model (DESIGN s2): per-cart load, per-engine pull, one common train acceleration,
 * per-coupler tension. Pure maths in {@link #solve}; {@link #solveTrain} gathers the inputs from the live carts.
 * <p>
 * Units: mass = {@link CartMass} units, pull = mass x b/s^2, speed = HORIZONTAL b/s. All arrays are in TRAVEL
 * order (index 0 = the cart at the front in the direction of travel), never link order.
 * <p>
 * Nothing in the drive path calls this yet (stage P0P1). It is only reached when
 * {@code minecartOverhaul.tension.enabled} is true, and then only through the snapshot hook in
 * {@code TrainManager.prepareTrainForces}.
 */
public final class TrainTension {
    private TrainTension() {}

    /** Floor for the speed used in the constant-power pull taper, so pull stays finite at a standstill. */
    public static final double V_FLOOR_BPS = 0.5;
    /** Relative slack when checking a tension against its limit. */
    private static final double TOL = 1.0e-9;
    /** The hold speed is re-solved at most this often per train (ticks). */
    public static final int VHOLD_PERIOD_TICKS = 10;

    /** Which constraint set the common acceleration. */
    public enum Limit { POWER, CHAIN, BUFFER, COAST }

    /** Result of one solve. {@code limitIndex} is the coupler between travel index k and k+1, else -1. */
    public static final class Result {
        /** Common train acceleration used (b/s^2): max(governed, coast). */
        public final double a;
        /** Acceleration with every engine at full pull and no coupler limit. */
        public final double aFree;
        /** Acceleration with all engines off. */
        public final double aCoast;
        public final Limit limitKind;
        public final int limitIndex;
        /** Mean engine utilisation (applied pull / available pull), 0..1. */
        public final double s;
        /** Tension of coupler k (draft positive, compression negative), length n-1. */
        public final double[] tension;
        /** Applied pull per cart (after throttling), length n. */
        public final double[] applied;
        /** True when the uniform throttle broke a coupler limit and a one-sided throttle was used instead. */
        public final boolean fallback;

        Result(double a, double aFree, double aCoast, Limit limitKind, int limitIndex, double s,
               double[] tension, double[] applied, boolean fallback) {
            this.a = a; this.aFree = aFree; this.aCoast = aCoast;
            this.limitKind = limitKind; this.limitIndex = limitIndex; this.s = s;
            this.tension = tension; this.applied = applied; this.fallback = fallback;
        }

        @Override public String toString() {
            return "Result{a=" + a + ", aFree=" + aFree + ", aCoast=" + aCoast + ", limit=" + limitKind
                    + (limitIndex >= 0 ? "@" + limitIndex : "") + ", s=" + s + ", fallback=" + fallback + "}";
        }
    }

    // ═════════════════════════════════════════════════════════════════
    //  Pure maths
    // ═════════════════════════════════════════════════════════════════

    /** Constant-power pull: {@code F * min(1, vRated / v)}, with v floored at {@link #V_FLOOR_BPS}. */
    public static double pull(double vRated, double F, double v) {
        if (F <= 0.0 || vRated <= 0.0) return 0.0;
        return F * Math.min(1.0, vRated / Math.max(v, V_FLOOR_BPS));
    }

    /**
     * The solve of DESIGN s2.3 in O(n).
     *
     * @param m   mass per cart
     * @param f   available pull per cart at this speed (>= 0)
     * @param rho load per cart at this speed (rolling + air + grade - rail assist; may be negative)
     * @param v   train speed (b/s); informational, rho and f already depend on it
     * @param T   draft limit per coupler (length n-1)
     * @param B   buffer (compression) limit per coupler (length n-1)
     */
    public static Result solve(double[] m, double[] f, double[] rho, double v, double[] T, double[] B) {
        Scratch sc = new Scratch(m.length);
        solveInto(sc, m, f, rho, T, B);
        return sc.toResult(false);
    }

    /** Reusable per-train work arrays and the outputs of the latest {@link #solveInto}. */
    public static final class Scratch {
        final int n;
        final double[] f, rho, T, B, tailM, tailL, applied, ten, front, frontTen, back, backTen, lo, hi, rep;
        double aFree, aCoast, a, s;
        Limit kind;
        int idx;
        boolean fallback;

        public Scratch(int n) {
            this.n = n;
            int c = Math.max(n - 1, 0);
            f = new double[n]; rho = new double[n]; T = new double[c]; B = new double[c];
            tailM = new double[n]; tailL = new double[n]; applied = new double[n]; ten = new double[c];
            front = new double[n]; frontTen = new double[c]; back = new double[n]; backTen = new double[c];
            lo = new double[n]; hi = new double[n]; rep = new double[n];
        }

        /** A Result owning copies of the outputs (so later scratch reuse cannot mutate it). */
        public Result toResult(boolean copy) {
            return new Result(a, aFree, aCoast, kind, idx, s,
                    copy ? ten.clone() : ten, copy ? applied.clone() : applied, fallback);
        }
    }

    /** Allocation-free solve into a caller-owned scratch (harness entry); read the outputs with {@link Scratch#toResult}. */
    public static double solvePooled(Scratch sc, double[] m, double[] f, double[] rho, double[] T, double[] B) {
        return solveInto(sc, m, f, rho, T, B);
    }

    /** The O(n) solve writing into {@code sc} (no allocation). Returns the common acceleration. */
    static double solveInto(Scratch sc, double[] m, double[] f, double[] rho, double[] T, double[] B) {
        final int n = m.length;
        double M = 0, sumF = 0, sumRho = 0;
        for (int i = 0; i < n; i++) { M += m[i]; sumF += f[i]; sumRho += rho[i]; }
        final double aFree = (sumF - sumRho) / M;
        final double aCoast = -sumRho / M;

        // Suffix sums (tail = carts k+1..n-1): mass and load-minus-pull at full pull.
        double[] tailM = sc.tailM;
        double[] tailL = sc.tailL;
        for (int i = n - 2; i >= 0; i--) {
            tailM[i] = tailM[i + 1] + m[i + 1];
            tailL[i] = tailL[i + 1] + (rho[i + 1] - f[i + 1]);
        }

        double a = aFree;
        Limit kind = Limit.POWER;
        int idx = -1;
        double headL = 0;   // sum_{i<=k}(f_i - rho_i)
        double headM = 0;
        for (int k = 0; k < n - 1; k++) {
            headL += f[k] - rho[k];
            headM += m[k];
            double ap = (T[k] - tailL[k]) / tailM[k];
            if (ap < a) { a = ap; kind = Limit.CHAIN; idx = k; }
            double ab = (headL + B[k]) / headM;
            if (ab < a) { a = ab; kind = Limit.BUFFER; idx = k; }
        }
        // Throttling cannot do worse than switching every engine off.
        if (a < aCoast) { a = aCoast; kind = Limit.COAST; idx = -1; }

        double[] applied = sc.applied;
        double[] ten = sc.ten;
        double s;
        boolean fallback = false;
        if (kind == Limit.COAST || sumF <= 0.0) {
            s = 0.0;
            java.util.Arrays.fill(applied, 0.0);
            tensions(m, rho, applied, a, ten);
        } else {
            double need = Math.max(0.0, a * M + sumRho);          // total pull that gives exactly a
            s = Math.min(1.0, need / sumF);
            for (int i = 0; i < n; i++) applied[i] = s * f[i];
            tensions(m, rho, applied, a, ten);
            double viol = violation(ten, T, B);
            if (viol > TOL) {
                // Verify pass: uniform throttle broke a coupler limit. Shed the same total from the front first,
                // then from the back first, and keep whichever respects the limits (or breaks them least).
                double[] front = sc.front, frontTen = sc.frontTen;
                shed(f, sumF - need, true, front);
                tensions(m, rho, front, a, frontTen);
                double vf = violation(frontTen, T, B);
                double[] back = sc.back, backTen = sc.backTen;
                shed(f, sumF - need, false, back);
                tensions(m, rho, back, a, backTen);
                double vb = violation(backTen, T, B);
                fallback = true;
                if (vf <= TOL || (vf <= vb && vf < viol)) {
                    System.arraycopy(front, 0, applied, 0, n); System.arraycopy(frontTen, 0, ten, 0, ten.length);
                } else if (vb <= TOL || vb < viol) {
                    System.arraycopy(back, 0, applied, 0, n); System.arraycopy(backTen, 0, ten, 0, ten.length);
                }
                if (violation(ten, T, B) > TOL) {
                    // Neither one-sided shed respects the limits: find the largest acceleration at which SOME pull
                    // distribution does (bisection on a, interval propagation per step), or fall back to coasting.
                    double rA = repair(sc, m, f, rho, T, B, aCoast, a, M, sumRho);
                    if (Double.isNaN(rA)) {
                        // No acceleration and no pull distribution satisfies every coupler. Switch the engines off:
                        // what is left is pure grade/load tension, which no solver choice can remove.
                        a = aCoast;
                        kind = Limit.COAST; idx = -1;
                        java.util.Arrays.fill(applied, 0.0);
                        tensions(m, rho, applied, a, ten);
                        s = 0.0;
                    } else {
                        a = rA;
                        System.arraycopy(sc.rep, 0, applied, 0, n);
                        tensions(m, rho, applied, a, ten);
                        double need2 = Math.max(0.0, a * M + sumRho);
                        s = sumF > 0.0 ? Math.min(1.0, need2 / sumF) : 0.0;
                    }
                }
            }
        }
        sc.aFree = aFree; sc.aCoast = aCoast; sc.a = a; sc.kind = kind; sc.idx = idx; sc.s = s;
        sc.fallback = fallback;
        return a;
    }

    /** tension_k = sum over the tail of (rho_i - applied_i) + tailMass * a. */
    private static void tensions(double[] m, double[] rho, double[] applied, double a, double[] out) {
        double load = 0, mass = 0;
        for (int k = out.length - 1; k >= 0; k--) {
            load += rho[k + 1] - applied[k + 1];
            mass += m[k + 1];
            out[k] = load + mass * a;
        }
    }

    /** Largest relative excess over a limit (0 when all within limits). */
    private static double violation(double[] ten, double[] T, double[] B) {
        double worst = 0;
        for (int k = 0; k < ten.length; k++) {
            if (ten[k] > 0) worst = Math.max(worst, ten[k] / T[k] - 1.0);
            else worst = Math.max(worst, -ten[k] / B[k] - 1.0);
        }
        return worst;
    }

    /**
     * Repair for a verify pass that neither uniform nor one-sided shedding could satisfy. Searches the largest
     * common acceleration in [aCoast, aHi] for which a pull distribution p (0 <= p_i <= f_i, sum p = a*M + sum rho)
     * keeps every coupler inside its draft/buffer limit, writing that distribution to {@code sc.rep}.
     * Tension of link k is R_k - C_k + Mt_k*a where C_k is the pull applied behind it, so the limits are a pair of
     * bounds on the cumulative tail pull C_k, and C_k may grow by at most f of the next cart: an interval
     * propagation decides feasibility in O(n). Returns the acceleration, or NaN when even a = aCoast (no engine
     * pulling) or any higher acceleration leaves a coupler over its limit.
     */
    private static double repair(Scratch sc, double[] m, double[] f, double[] rho, double[] T, double[] B,
                                 double aCoast, double aHi, double M, double sumRho) {
        if (feasible(sc, m, f, rho, T, B, aHi, M, sumRho, true)) return aHi;
        // The feasible accelerations form one interval (the constraints are linear in a and the pulls), but it need
        // not reach down to aCoast: pulling can be what keeps a coupler inside its limit. Scan down from aHi for a
        // feasible point, then bisect up to the top edge of the interval.
        final int steps = 256;
        double found = Double.NaN, above = aHi;
        for (int k = 1; k <= steps; k++) {
            double probe = aHi - (aHi - aCoast) * k / steps;
            if (k == steps) probe = aCoast;
            if (feasible(sc, m, f, rho, T, B, probe, M, sumRho, false)) { found = probe; break; }
            above = probe;
        }
        if (Double.isNaN(found)) return Double.NaN;
        double lo = found, hi = above;
        for (int it = 0; it < 30 && hi - lo > 1e-9; it++) {
            double mid = 0.5 * (lo + hi);
            if (feasible(sc, m, f, rho, T, B, mid, M, sumRho, false)) lo = mid; else hi = mid;
        }
        feasible(sc, m, f, rho, T, B, lo, M, sumRho, true);   // writes sc.rep for the accepted acceleration
        return lo;
    }

    private static boolean feasible(Scratch sc, double[] m, double[] f, double[] rho, double[] T, double[] B,
                                    double a, double M, double sumRho, boolean write) {
        final int n = m.length;
        final double need = Math.max(0.0, a * M + sumRho);
        final double eps = 1e-9;
        double[] lo = sc.lo, hi = sc.hi;
        lo[n - 1] = 0.0; hi[n - 1] = 0.0;
        double tailRho = 0.0, tailMass = 0.0;
        for (int k = n - 2; k >= 0; k--) {
            tailRho += rho[k + 1];
            tailMass += m[k + 1];
            double cl = tailRho + tailMass * a - T[k];     // tension <= T  =>  C >= cl
            double ch = tailRho + tailMass * a + B[k];     // tension >= -B =>  C <= ch
            double l = Math.max(lo[k + 1], cl);
            double h = Math.min(hi[k + 1] + f[k + 1], ch);
            if (l > h + eps) return false;
            lo[k] = l; hi[k] = Math.max(h, l);
        }
        if (need < lo[0] - eps || need > hi[0] + f[0] + eps) return false;
        if (!write) return true;
        double[] p = sc.rep;
        double cPrev = need;                                // total pull = C before cart 0
        for (int k = 0; k < n - 1; k++) {
            double c = Math.min(hi[k], cPrev);
            c = Math.max(c, Math.max(lo[k], cPrev - f[k]));
            c = Math.min(c, cPrev);
            p[k] = Math.max(0.0, Math.min(f[k], cPrev - c));
            cPrev = c;
        }
        p[n - 1] = Math.max(0.0, Math.min(f[n - 1], cPrev));
        return true;
    }

    /** applied = f minus a total shed amount, taken from carts in index order (front first) or reverse. */
    private static void shed(double[] f, double amount, boolean frontFirst, double[] out) {
        int n = f.length;
        double left = Math.max(0.0, amount);
        for (int j = 0; j < n; j++) {
            int i = frontFirst ? j : n - 1 - j;
            double cut = Math.min(f[i], left);
            out[i] = f[i] - cut;
            left -= cut;
        }
    }

    // ═════════════════════════════════════════════════════════════════
    //  Live train inputs
    // ═════════════════════════════════════════════════════════════════

    /** Inputs of one train in travel order, plus the solve at the speed it was built for. */
    public static final class Solution {
        public final AbstractMinecart[] carts;     // travel order, carts[0] = front
        public final double[] mass;
        final double[] pullBase;                    // F per cart (0 = no pull)
        final double[] vRated;
        final double[] phi;
        final boolean[] rail;
        final double rolling, airDrag, grade, railAssist, vRailCap, draft, buffer;
        final boolean hasEngine;
        public final Result result;
        private final Scratch scratch;
        /** Speed the train was solved at (horizontal b/s). */
        public final double v;

        Solution(AbstractMinecart[] carts, double[] mass, double[] pullBase, double[] vRated, double[] phi, boolean[] rail,
                 double rolling, double airDrag, double grade, double railAssist, double vRailCap,
                 double draft, double buffer, boolean hasEngine, double v, Scratch scratch) {
            this.scratch = scratch;
            this.carts = carts; this.mass = mass; this.pullBase = pullBase; this.vRated = vRated;
            this.phi = phi; this.rail = rail;
            this.rolling = rolling; this.airDrag = airDrag; this.grade = grade; this.railAssist = railAssist;
            this.vRailCap = vRailCap; this.draft = draft; this.buffer = buffer; this.hasEngine = hasEngine;
            this.v = v;
            this.result = at(v);
        }

        /** Acceleration at 0.5 b/s with the same inputs, for kick gating (computed on demand, no allocation). */
        public double a05() { return aAt(V_FLOOR_BPS); }

        public int size() { return carts.length; }

        /** Same inputs re-solved at another speed (shares the arrays; nothing is cached). */
        Solution atSpeed(double speed) {
            return new Solution(carts, mass, pullBase, vRated, phi, rail, rolling, airDrag, grade, railAssist,
                    vRailCap, draft, buffer, hasEngine, speed, scratch);
        }

        /** Draft (pulling) limit T of every coupler in this solve, as used by the solver. */
        public double draftLimit() { return draft; }

        /** True when at least one fueled engine is in the train. */
        public boolean hasEngine() { return hasEngine; }

        /** Highest rated speed (horizontal b/s) among the pulling members; 0 when nothing pulls. */
        public double maxRatedBps() {
            double best = 0.0;
            for (int i = 0; i < vRated.length; i++) if (pullBase[i] > 0.0) best = Math.max(best, vRated[i]);
            return best;
        }

        /**
         * The amount (b/s^2, positive when climbing) that grade subtracts from {@code Result.a},
         * i.e. sum(m_i * g * phi_i) / M.
         * Adding it back to {@code a} gives the acceleration without grade (TrainManager.solveTrains adds grade).
         */
        public double gradeLoad() {
            double M = 0.0, load = 0.0;
            for (int i = 0; i < mass.length; i++) { M += mass[i]; load += mass[i] * grade * phi[i]; }
            return M > 0.0 ? load / M : 0.0;
        }

        /** Solve into the shared scratch; the outputs live there until the next solve. */
        private double aAt(double speed) {
            Scratch sc = scratch;
            int n = carts.length;
            double drag = airDrag * speed * speed;
            boolean railOn = speed < vRailCap;
            for (int i = 0; i < n; i++) {
                sc.f[i] = pull(vRated[i], pullBase[i], speed);
                sc.rho[i] = mass[i] * (rolling + grade * phi[i] - (railOn && rail[i] ? railAssist : 0.0)) + drag;
            }
            java.util.Arrays.fill(sc.T, draft);
            java.util.Arrays.fill(sc.B, buffer);
            return solveInto(sc, mass, sc.f, sc.rho, sc.T, sc.B);
        }

        /** Solve the same train at another horizontal speed (the Result owns its arrays). */
        public Result at(double speed) {
            aAt(speed);
            return scratch.toResult(true);
        }

        /** Highest speed (up to the cap) at which the train can still hold or gain speed here. Bisection. */
        public double holdSpeed(double cap) {
            if (aAt(cap) >= 0.0) return cap;
            if (aAt(V_FLOOR_BPS) < 0.0) return 0.0;
            double lo = V_FLOOR_BPS, hi = cap;
            for (int i = 0; i < 40; i++) {
                double mid = 0.5 * (lo + hi);
                if (aAt(mid) >= 0.0) lo = mid; else hi = mid;
            }
            return lo;
        }
    }

    private static final Map<UUID, TrainPhysicsState.Member[]> SNAPSHOTS = new HashMap<>();
    /** Per-lead inputs cache (built once per tick; the builder's speed is irrelevant to callers). */
    private static final Map<UUID, Solution> INPUTS = new HashMap<>();
    /** The Solution the drive step actually applied this tick (written only by solveForDrive). */
    private static final Map<UUID, Solution> DRIVE_RESULT = new HashMap<>();
    private static final Map<UUID, double[]> HOLD = new HashMap<>();   // {tick, vHold}
    /** Per-lead reusable solve work arrays (cleared with the other caches). */
    private static final Map<UUID, Scratch> SCRATCH = new HashMap<>();
    private static long cacheTick = -1;

    /** Forget every cached snapshot / solution (call on link changes and shutdown). */
    public static void invalidate() {
        SNAPSHOTS.clear();
        INPUTS.clear();
        DRIVE_RESULT.clear();
        HOLD.clear();
        SCRATCH.clear();
    }

    private static void rollTick(long now) {
        if (now != cacheTick) {
            SNAPSHOTS.clear();
            INPUTS.clear();
            DRIVE_RESULT.clear();
            if (HOLD.size() > 256) HOLD.clear();
            if (SCRATCH.size() > 256) SCRATCH.clear();
            cacheTick = now;
        }
    }

    private static boolean sameCarts(TrainPhysicsState.Member[] snap, List<AbstractMinecart> train) {
        if (snap.length != train.size()) return false;
        for (int i = 0; i < snap.length; i++) if (snap[i].cart() != train.get(i)) return false;
        return true;
    }

    /**
     * Per-member snapshot (mass, rating, grade sign, powered rail) in LINK order, built at most once per
     * lead cart per game tick so {@link CartMass#getCartMass} is read once per member. Server side only.
     */
    public static TrainPhysicsState.Member[] snapshot(List<AbstractMinecart> train) {
        long now = train.get(0).level().getGameTime();
        rollTick(now);
        UUID lead = train.get(0).getUUID();
        TrainPhysicsState.Member[] snap = SNAPSHOTS.get(lead);
        if (snap != null && sameCarts(snap, train)) return snap;
        snap = TrainPhysicsState.snapshotMembers(train, TrainPhysicsRegistry.tension());
        SNAPSHOTS.put(lead, snap);
        return snap;
    }

    /**
     * Solve a linked train at the given horizontal speed (b/s). The inputs are cached per lead cart per game
     * tick; the returned Solution is always solved at {@code vHorizBps} and never recorded as the drive result.
     * Never null for a server-side train of 2 or more carts.
     *
     * @param train      link-order list from {@code TrainManager.getTrainCarts}
     * @param controller the driving cart (rider pull goes to it when no engine is fueled); may be null
     */
    public static Solution solveTrain(List<AbstractMinecart> train, @Nullable AbstractMinecart controller,
                                      double vHorizBps) {
        long now = train.get(0).level().getGameTime();
        rollTick(now);
        UUID lead = train.get(0).getUUID();
        Solution cached = INPUTS.get(lead);
        if (cached != null && sameOrder(cached, train)) {
            return Math.abs(cached.v - vHorizBps) < 1.0e-12 ? cached : cached.atSpeed(vHorizBps);
        }

        TrainPhysicsState.Member[] link = snapshot(train);
        int n = link.length;
        boolean reversed = isReversed(train, controller);
        TrainPhysicsParams params = TrainPhysicsManager.getParams(controller != null ? controller : train.get(0));
        TrainPhysicsParams.Tension t = params.tension();

        boolean hasEngine = false;
        for (TrainPhysicsState.Member mem : link) hasEngine |= mem.engine();
        boolean riderDrive = !hasEngine && controller != null && controller.isVehicle();

        double gradeMul = TrainBoostState.isBoosted(controller != null ? controller : train.get(0))
                ? t.boostedGradePenalty() : 1.0;
        AbstractMinecart[] carts = new AbstractMinecart[n];
        double[] mass = new double[n], base = new double[n], vr = new double[n];
        double[] phi = new double[n];
        boolean[] rail = new boolean[n];
        for (int j = 0; j < n; j++) {
            TrainPhysicsState.Member mem = link[reversed ? n - 1 - j : j];
            carts[j] = mem.cart();
            mass[j] = mem.mass();
            phi[j] = mem.phi();
            rail[j] = mem.rail();
            if (mem.engine()) {
                base[j] = t.enginePull();
                vr[j] = mem.vRated();
            } else if (riderDrive && mem.cart() == controller) {
                base[j] = t.riderPull();
                vr[j] = t.riderRatedSpeed();
            }
        }
        Scratch sc = SCRATCH.get(lead);
        if (sc == null || sc.n != n) { sc = new Scratch(n); SCRATCH.put(lead, sc); }
        Solution sol = new Solution(carts, mass, base, vr, phi, rail,
                t.rolling(), t.airDrag(), t.gradeAccel() * gradeMul, t.railAssist(), params.vCapPoweredBps(),
                t.draftLimit(), t.bufferLimit(), hasEngine, vHorizBps, sc);
        INPUTS.put(lead, sol);
        return sol;
    }

    /** Drive step only: solve at the speed it applies and record that as this tick's drive result. */
    public static Solution solveForDrive(List<AbstractMinecart> train, @Nullable AbstractMinecart controller,
                                         double vHorizBps) {
        Solution sol = solveTrain(train, controller, vHorizBps);
        DRIVE_RESULT.put(train.get(0).getUUID(), sol);
        return sol;
    }

    /**
     * The Solution the drive step applied to this train during the current game tick (its {@code v} is the
     * drive speed), or null when the drive did not run this tick. Never creates a solve.
     */
    @Nullable
    public static Solution peekDriveResult(List<AbstractMinecart> train) {
        if (train.size() < 2) return null;
        Solution d = peekDriveResult(train.get(0).getUUID(), train.get(0).level().getGameTime());
        return d != null && sameOrder(d, train) ? d : null;
    }

    /** Lead-keyed variant of {@link #peekDriveResult(List)} for the test harness. */
    @Nullable
    public static Solution peekDriveResult(UUID lead, long gameTime) {
        if (gameTime != cacheTick) return null;
        return DRIVE_RESULT.get(lead);
    }

    /** Harness read-out: the latest drive result of this lead whatever tick it was made in (null if none kept). */
    @Nullable
    public static Solution lastDriveResult(UUID lead) {
        return DRIVE_RESULT.get(lead);
    }

    /**
     * Coupler tensions (draft positive) of a train nobody drives, from grade alone, in LINK order
     * ({@code [k]} joins {@code train.get(k)} and {@code train.get(k + 1)}):
     * {@code g * (sum_tail m*phi - tailMass * sum m*phi / M)}. Rolling resistance is proportional to mass, so it
     * cancels; there is no engine pull, and powered rails do not push an idle train. Every cart's grade is taken
     * toward the link-order head, never along its own registered direction (parked carts need not agree on one).
     */
    public static double[] restingTension(List<AbstractMinecart> train) {
        int n = train.size();
        TrainPhysicsState.Member[] link = snapshot(train);
        double g = TrainPhysicsManager.getParams(train.get(0)).tension().gradeAccel();
        double[] mass = new double[n], load = new double[n], none = new double[n];
        double M = 0.0, total = 0.0;
        for (int i = 0; i < n; i++) {
            AbstractMinecart cart = link[i].cart();
            Vec3 toHead = i == 0 ? cart.position().subtract(link[1].cart().position())
                    : link[i - 1].cart().position().subtract(cart.position());
            mass[i] = link[i].mass();
            load[i] = mass[i] * g * TrainPhysicsState.gradeToward(cart, toHead);
            M += mass[i];
            total += load[i];
        }
        double[] out = new double[n - 1];
        tensions(mass, load, none, -total / M, out);
        return out;
    }

    /** True when no member is on a grade, so grade puts no tension on any coupler. */
    public static boolean isLevel(List<AbstractMinecart> train) {
        for (TrainPhysicsState.Member mem : snapshot(train)) if (mem.phi() != 0.0) return false;
        return true;
    }

    /** Draft (pulling) limit of this train's couplers. */
    public static double draftLimit(List<AbstractMinecart> train) {
        return TrainPhysicsManager.getParams(train.get(0)).tension().draftLimit();
    }

    private static boolean sameOrder(Solution sol, List<AbstractMinecart> train) {
        if (sol.carts.length != train.size()) return false;
        // Travel order is either link order or its reverse.
        boolean fwd = true, rev = true;
        int n = sol.carts.length;
        for (int i = 0; i < n; i++) {
            fwd &= sol.carts[i] == train.get(i);
            rev &= sol.carts[i] == train.get(n - 1 - i);
        }
        return fwd || rev;
    }

    /**
     * Hold speed for the HUD notch, re-solved at most every {@link #VHOLD_PERIOD_TICKS} ticks per train.
     * Physics never needs it.
     */
    public static double vHold(Solution sol, double capBps) {
        long now = sol.carts[0].level().getGameTime();
        UUID lead = sol.carts[0].getUUID();
        double[] e = HOLD.get(lead);
        if (e != null && now - (long) e[0] < VHOLD_PERIOD_TICKS && now >= (long) e[0]) return e[1];
        double v = sol.holdSpeed(capBps);
        if (e == null) HOLD.put(lead, new double[]{now, v});
        else { e[0] = now; e[1] = v; }
        return v;
    }

    /**
     * True when the link-order list runs back-to-front in the direction of travel. Uses the route order of each
     * adjacent pair (majority), falling back to the displacement along the controller's travel tangent.
     */
    static boolean isReversed(List<AbstractMinecart> train, @Nullable AbstractMinecart controller) {
        int votes = 0;
        for (int i = 0; i + 1 < train.size(); i++) {
            AbstractMinecart a = train.get(i);
            TrainRoute.Segment seg = TrainRoute.at(a);
            if (seg == null) continue;
            TrainRoute.Order o = TrainRoute.order(train.get(i + 1), a, TrainRoute.travelTangent(a, seg));
            if (o != null) votes += o.ahead();   // +1: the next cart is AHEAD of this one, so link order is back-to-front
        }
        if (votes != 0) return votes > 0;
        AbstractMinecart ref = controller != null ? controller : train.get(0);
        TrainRoute.Segment seg = TrainRoute.at(ref);
        if (seg == null) return false;
        Vec3 travel = TrainRoute.travelTangent(ref, seg);
        Vec3 d = train.get(train.size() - 1).position().subtract(train.get(0).position());
        return d.x * travel.x + d.y * travel.y + d.z * travel.z > 0.0;
    }

    /** Fueled BF engine rating (b/s, horizontal): fuel speed or lava rating, times the underwater multiplier. */
    static double engineRatedSpeed(BlastFurnaceMinecartEntity bf, TensionSettings ts) {
        double vr = ts.fuelDurationOnly() ? ts.lavaRatedBps() : Math.max(0.0, bf.getEngineSpeed());
        if (bf.isInWater()) vr *= ts.underwaterEngineMult();
        return vr;
    }
}
