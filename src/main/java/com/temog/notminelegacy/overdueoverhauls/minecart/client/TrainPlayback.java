package com.temog.notminelegacy.overdueoverhauls.minecart.client;

import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainMotionPacket;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * Client half of the train motion stream (design C2): buffers the tick-stamped samples of
 * {@link TrainMotionPacket}s and plays every streamed cart back on one shared timeline ({@link PlaybackClock}).
 * <p>
 * <b>Ownership.</b> While a cart is {@code STREAMING} the entity position <i>is</i> the playback position: at the head of
 * the cart's client tick {@link #drive} sets {@code setPos(pose(playTick))} (the entity's old position was already set to
 * the previous tick's pose by the level), so render interpolation, riders, culling and the chain renderer all read the
 * same stream pose. Vanilla move packets keep being decoded by vanilla (its position codec is never rebased by us) but
 * {@link #interceptLerp} stores their target instead of applying it.
 * <p>
 * <b>Per-cart states.</b> No track = vanilla. {@code BUFFERING}: samples arrived, waiting until the clock reaches the first
 * one (vanilla motion continues). {@code STREAMING}: pose from the stream. {@code DRAINING}: the stream ended (FINAL
 * sample or silence): hold the terminal pose until vanilla's own target agrees with it (within
 * {@value #DRAIN_AGREE} blocks; the server re-syncs vanilla with a teleport when a cart stops being streamed) or {@value #DRAIN_MAX} ticks pass, then release to vanilla with its target as the next
 * sample. A cart told it left the stream (END packet, real teleport, entity id reuse) is released at once and carries on
 * from where it is: a derailed or departed cart is never glued to anything, it simply returns to vanilla interpolation.
 * <p>
 * <b>Poses.</b> Between two samples the position is interpolated linearly in server-tick time (the samples are one tick
 * apart so a chord is at most one tick of path); a sample flagged as a discontinuity is a hard cut: the previous pose is
 * held until the stamped tick and no blend is drawn across it.
 * <p>
 * Only common classes are referenced here, so the common mixin can call into it without loading client classes on a
 * dedicated server. Client main thread only.
 */
public final class TrainPlayback {

    private TrainPlayback() {}

    /** {@link #drive} result: the cart is not owned by the stream this tick. */
    public static final int FREE = 0;
    /** {@link #drive} result: the stream placed the cart this tick. */
    public static final int OWN = 1;

    private static final int RING = 16;
    private static final double DRAIN_AGREE = 0.05;
    /** A vanilla target further than this from the terminal pose is not used by the drain's final re-sync. */
    private static final double DRAIN_STALE = 2.0;
    private static final int DRAIN_MAX = 20;
    /** Client ticks of silence from a streaming cart before it starts draining. */
    private static final int SILENCE_TICKS = 10;
    /** Ticks over which the bootstrap offset between the vanilla pose and the stream pose is eased out (a hard cut beyond 3 blocks). */
    private static final int BLEND_TICKS = 10;
    private static final double BLEND_MAX = 3.0;
    /** A stream sample whose pose is this far from the previous pose without a cut flag counts as an unflagged jump (dev stat). */
    private static final double JUMP_STAT = 4.0;
    /** Most stream samples handed to the vanilla buffer when a streamed cart is released ({@link #handOver}). */
    public static final int HANDOVER_MAX = 8;
    /** Client ticks a released track stays available for {@link #handOver}. */
    private static final int HANDOVER_TTL = 10;

    private enum State { BUFFERING, STREAMING, DRAINING }

    /** Per-cart buffered samples and playback state. */
    private static final class Track {
        final int id;
        UUID uuid;
        int streamId;
        State state = State.BUFFERING;
        final long[] tick = new long[RING];
        final double[] x = new double[RING], y = new double[RING], z = new double[RING];
        final float[] yaw = new float[RING], pitch = new float[RING];
        final boolean[] cut = new boolean[RING];
        int count;
        long startTick;
        long finalTick = Long.MIN_VALUE;
        long lastSampleClientTick;
        int drainTicks;
        double prevPlay = Double.NaN;
        boolean hasPose;
        double px, py, pz;
        float pyaw;
        boolean hasTarget;
        double vx, vy, vz;
        /** Hand-over blend: offset of the vanilla pose from the stream pose at bootstrap, decayed over {@link #BLEND_TICKS}. */
        int blendAge = -1;
        double bx, by, bz;
        /** Client tick at which the track was released to vanilla (hand-over stash only). */
        long releasedAt;

        Track(int id) {
            this.id = id;
        }

        int newestIdx() { return (count - 1) & (RING - 1); }
    }

    /** The delta base of one stream generation: member ids in route order and their last quantised positions. */
    private static final class StreamIn {
        final int[] ids;
        final long[] q;

        StreamIn(int[] ids, long[] q) {
            this.ids = ids;
            this.q = q;
        }
    }

    private static final Int2ObjectOpenHashMap<Track> TRACKS = new Int2ObjectOpenHashMap<>();
    private static final Int2ObjectOpenHashMap<StreamIn> STREAMS = new Int2ObjectOpenHashMap<>();
    /** Tracks of carts the stream just released (END packet), kept briefly so the vanilla buffer can take over their samples. */
    private static final Int2ObjectOpenHashMap<Track> RELEASED = new Int2ObjectOpenHashMap<>();
    private static final PlaybackClock CLOCK = new PlaybackClock();
    private static long clientTicks;

    private static final double[] POSE = new double[5];

    // dev statistics (stream health)
    public static volatile long statStreamingCartTicks, statBufferingCartTicks, statDrainingCartTicks, statUnflaggedJumps,
            statPackets, statIgnoredDeltas, statReleases, statExtrapolated;

    // ─── reset / lifecycle ────────────────────────────────────────────────

    /** Drops every buffered stream (disconnect, level or dimension change). */
    public static void clear() {
        TRACKS.clear();
        STREAMS.clear();
        RELEASED.clear();
        CLOCK.reset();
        ClientTrainStrain.clear();
    }

    /** A cart entity left the client level (tracking range, chunk unload, death). */
    public static void remove(int entityId) {
        TRACKS.remove(entityId);
        RELEASED.remove(entityId);
    }

    /** Test seam: resets the dev statistics. */
    public static void resetStats() {
        statStreamingCartTicks = statBufferingCartTicks = statDrainingCartTicks = statUnflaggedJumps = statPackets
                = statIgnoredDeltas = statReleases = statExtrapolated = 0L;
        CLOCK.resetStats();
    }

    /** Dev statistics line (stream health). */
    public static String statsLine() {
        long run = Math.max(1L, CLOCK.statRunningTicks);
        return String.format("clockTicks=%d rebuffer=%d (%.2f%%) meanDepth=%.2f reseeds=%d serverRate=%.3f cartTicks[stream=%d buffer=%d drain=%d] "
                        + "unflaggedJumps=%d releases=%d packets=%d ignoredDeltas=%d arrival[none=%d multi=%d] extrapolatedCartTicks=%d",
                CLOCK.statRunningTicks, CLOCK.statRebufferTicks, 100.0 * CLOCK.statRebufferTicks / run,
                CLOCK.statDepthSum / run, CLOCK.statReseeds, CLOCK.serverRate, statStreamingCartTicks,
                statBufferingCartTicks, statDrainingCartTicks, statUnflaggedJumps, statReleases, statPackets, statIgnoredDeltas,
                CLOCK.statNoArrival, CLOCK.statMultiArrival, statExtrapolated);
    }

    /** True while the stream (not vanilla) positions this cart. */
    public static boolean isStreaming(int entityId) {
        Track t = TRACKS.get(entityId);
        return t != null && t.state != State.BUFFERING;
    }

    /** Playback timeline position (server ticks), or NaN when the clock is idle. Dev probe use. */
    public static double playTick() {
        return CLOCK.running ? CLOCK.playTick : Double.NaN;
    }

    /** Called once per client tick (END phase) while the game is not paused. */
    public static void clientTick(int delayTicks) {
        clientTicks++;
        CLOCK.advance(clientTicks, delayTicks);
        if ((clientTicks & 31L) == 0L && (!TRACKS.isEmpty() || !RELEASED.isEmpty())) sweep();
    }

    /** Drops tracks (and delta bases) that no cart has used for a long time: bounded memory for carts that never appear. */
    private static void sweep() {
        for (var it = TRACKS.values().iterator(); it.hasNext(); ) {
            Track t = it.next();
            if (clientTicks - t.lastSampleClientTick > 200L) it.remove();
        }
        RELEASED.values().removeIf(t -> clientTicks - t.releasedAt > HANDOVER_TTL);
        if (TRACKS.isEmpty()) {
            STREAMS.clear();
        } else if (STREAMS.size() > 64) {
            java.util.Set<Integer> live = new java.util.HashSet<>();
            for (Track t : TRACKS.values()) live.add(t.streamId);
            STREAMS.keySet().removeIf(id -> !live.contains(id));
        }
    }

    // ─── packets ──────────────────────────────────────────────────────────

    /** Applies one decoded packet (main thread). */
    public static void onPacket(TrainMotionPacket p) {
        if (p.invalid) return;
        statPackets++;
        if (p.isEnd()) {
            for (int i = 0; i < p.n; i++) {
                Track t = TRACKS.get(p.ids[i]);
                if (t != null && t.streamId == p.streamId) {
                    release(t);
                }
            }
            STREAMS.remove(p.streamId);
            return;
        }
        StreamIn s;
        if (p.isKey()) {
            long[] q = new long[3 * p.n];
            for (int i = 0; i < p.n; i++) {
                q[3 * i] = p.qx[i];
                q[3 * i + 1] = p.qy[i];
                q[3 * i + 2] = p.qz[i];
            }
            s = new StreamIn(p.ids.clone(), q);
            STREAMS.put(p.streamId, s);
        } else {
            s = STREAMS.get(p.streamId);
            if (s == null || s.ids.length != p.n) {
                statIgnoredDeltas++; // no keyframe for this generation yet: wait for it
                return;
            }
            for (int i = 0; i < p.n; i++) {
                s.q[3 * i] += p.qx[i];
                s.q[3 * i + 1] += p.qy[i];
                s.q[3 * i + 2] += p.qz[i];
            }
        }
        if (p.hasStrain()) ClientTrainStrain.onStrain(s.ids, p.strain, net.minecraft.Util.getMillis());
        long tick = CLOCK.unwrap(p.tick);
        boolean fin = p.isFinal();
        boolean cut = p.isDisc();
        for (int i = 0; i < p.n; i++) {
            Track t = TRACKS.get(s.ids[i]);
            if (t == null) {
                t = new Track(s.ids[i]);
                TRACKS.put(t.id, t);
                RELEASED.remove(t.id); // a fresh track owns the cart again
            }
            t.streamId = p.streamId;
            addSample(t, tick, s.q[3 * i] / TrainMotionPacket.SCALE, s.q[3 * i + 1] / TrainMotionPacket.SCALE,
                    s.q[3 * i + 2] / TrainMotionPacket.SCALE, p.yaw[i] * 360.0F / 256.0F, p.pitch[i] * 360.0F / 256.0F, cut, fin);
        }
        CLOCK.onSample(tick, clientTicks);
    }

    private static void addSample(Track t, long tick, double x, double y, double z, float yaw, float pitch, boolean cut, boolean fin) {
        if (t.count > 0) {
            int last = t.newestIdx();
            if (tick <= t.tick[last]) return; // duplicate stamp (generation hand-over): keep the first
            if (!cut) {
                double dx = x - t.x[last], dy = y - t.y[last], dz = z - t.z[last];
                if (dx * dx + dy * dy + dz * dz > JUMP_STAT * JUMP_STAT * Math.max(1L, tick - t.tick[last]) * Math.max(1L, tick - t.tick[last])) {
                    statUnflaggedJumps++;
                }
            }
        }
        int i = t.count & (RING - 1);
        t.tick[i] = tick;
        t.x[i] = x;
        t.y[i] = y;
        t.z[i] = z;
        t.yaw[i] = yaw;
        t.pitch[i] = pitch;
        t.cut[i] = cut;
        if (t.count == 0) t.startTick = tick;
        t.count++;
        t.finalTick = fin ? tick : Long.MIN_VALUE;
        t.lastSampleClientTick = clientTicks;
        if (t.state == State.DRAINING) {
            t.state = State.STREAMING;
            t.drainTicks = 0;
        }
    }

    /**
     * Drops a cart's track because the stream let it go (END packet, real teleport). The samples it had not played yet are kept
     * briefly for {@link #handOver}: the vanilla buffer continues from them (no stall, no lunge).
     */
    private static void release(Track t) {
        statReleases++;
        TRACKS.remove(t.id);
        if (t.hasPose) {
            t.releasedAt = clientTicks;
            RELEASED.put(t.id, t);
        }
    }

    // ─── vanilla packet interception ──────────────────────────────────────

    /**
     * Called for every vanilla {@code lerpTo} of an OO cart. While the stream owns the cart the vanilla target is only
     * remembered (the hand-over target) and {@code true} is returned so the caller skips its own handling. A teleport that is
     * not a codec re-sync (no stream sample within 0.75 block or 1.5 ticks of travel) is a real teleport: the cart is released and vanilla applies it.
     */
    public static boolean interceptLerp(AbstractMinecart cart, double x, double y, double z, boolean teleport) {
        Track t = TRACKS.get(cart.getId());
        if (t == null || t.state == State.BUFFERING) return false;
        if (teleport) {
            // codec re-sync (vanilla repeats the position every 400 ticks): within one tick of travel of a sample it knows
            int last = t.newestIdx();
            double step = t.count >= 2
                    ? Math.sqrt(distSqr(t.x[last], t.y[last], t.z[last], t.x[(last - 1) & (RING - 1)], t.y[(last - 1) & (RING - 1)], t.z[(last - 1) & (RING - 1)]))
                    : 0.0;
            double radius = Math.max(0.75, 1.5 * step);
            boolean near = false;
            int n = Math.min(t.count, RING);
            for (int k = 0; k < n && !near; k++) {
                int i = (t.count - 1 - k) & (RING - 1);
                near = distSqr(x, y, z, t.x[i], t.y[i], t.z[i]) < radius * radius;
            }
            if (!near) {
                release(t);
                return false;
            }
        }
        if (x == cart.getX() && y == cart.getY() && z == cart.getZ()) return true; // rotation-only packet
        t.vx = x;
        t.vy = y;
        t.vz = z;
        t.hasTarget = true;
        return true;
    }

    /**
     * Hand-over of a cart the stream just released (END packet): the stream samples the cart had not played yet are real server
     * positions, so the vanilla buffer continues from them instead of restarting at the cart's pose (which would hold the cart
     * for the prebuffer and then jump). Consumes the stash. {@code out[0]} receives the playback phase inside the first sample
     * interval (0..1) and {@code out[1 + 5 * k ..]} sample {@code k} (x, y, z, yaw, pitch), oldest first, one server tick
     * apart; the first sample is the one at or just before the pose the cart was last drawn at.
     *
     * @param out at least {@code 1 + 5 * HANDOVER_MAX} doubles
     * @return the number of samples written, 0 when there is nothing to continue from (the caller restarts at the cart's pose)
     */
    public static int handOver(AbstractMinecart cart, double[] out) {
        Track t = RELEASED.remove(cart.getId());
        if (t == null || !t.hasPose || Double.isNaN(t.prevPlay) || clientTicks - t.releasedAt > HANDOVER_TTL
                || !cart.getUUID().equals(t.uuid)) {
            return 0;
        }
        int newest = t.count - 1;
        int oldest = t.count - Math.min(t.count, RING);
        int a = -1;
        for (int idx = newest; idx >= oldest; idx--) {
            if (t.tick[idx & (RING - 1)] <= t.prevPlay) {
                a = idx;
                break;
            }
        }
        // the cart was last drawn on an extrapolated pose (late stream), or before the first sample: restart at its own pose
        if (a < 0 || (a == newest && t.prevPlay > t.tick[a & (RING - 1)])) return 0;
        int start = a;
        for (int idx = newest; idx > a; idx--) {
            if (t.cut[idx & (RING - 1)]) { // a real discontinuity ahead: continue from the far side of it
                start = idx;
                break;
            }
        }
        start = Math.max(start, newest - (HANDOVER_MAX - 1));
        double phase = 0.0;
        if (start == a && a < newest) {
            double span = t.tick[(a + 1) & (RING - 1)] - t.tick[a & (RING - 1)];
            phase = span <= 0.0 ? 0.0 : Mth.clamp((t.prevPlay - t.tick[a & (RING - 1)]) / span, 0.0, 1.0);
        }
        out[0] = phase;
        int n = newest - start + 1;
        for (int k = 0; k < n; k++) {
            int i = (start + k) & (RING - 1);
            int o = 1 + 5 * k;
            out[o] = t.x[i];
            out[o + 1] = t.y[i];
            out[o + 2] = t.z[i];
            out[o + 3] = t.yaw[i];
            out[o + 4] = t.pitch[i];
        }
        return n;
    }

    // ─── per-tick drive ───────────────────────────────────────────────────

    /**
     * Places a streamed cart at the playback pose; call at the head of the cart's client tick.
     *
     * @return {@link #OWN} when the stream placed the cart (the caller must skip vanilla lerp), else {@link #FREE}
     */
    public static int drive(AbstractMinecart cart) {
        Track t = TRACKS.get(cart.getId());
        if (t == null) return FREE;
        if (t.uuid == null) {
            t.uuid = cart.getUUID();
        } else if (!t.uuid.equals(cart.getUUID())) {
            TRACKS.remove(t.id); // entity id reused by another entity
            return FREE;
        }
        boolean boot = false;
        if (t.state == State.BUFFERING) {
            if (!CLOCK.running || CLOCK.playTick < t.startTick) {
                statBufferingCartTicks++;
                return FREE;
            }
            t.state = State.STREAMING;
            boot = true;
        }
        if (t.state == State.STREAMING) {
            if (clientTicks - t.lastSampleClientTick > SILENCE_TICKS
                    || (t.finalTick != Long.MIN_VALUE && CLOCK.playTick >= t.finalTick)) {
                t.state = State.DRAINING;
                t.drainTicks = 0;
            }
        }
        double play = CLOCK.playTick;
        if (t.state == State.DRAINING) {
            statDrainingCartTicks++;
            t.drainTicks++;
            // hold the terminal pose; release once vanilla agrees with it (or after DRAIN_MAX ticks)
            int last = t.newestIdx();
            boolean agree = t.hasTarget && distSqr(t.vx, t.vy, t.vz, t.x[last], t.y[last], t.z[last]) < DRAIN_AGREE * DRAIN_AGREE;
            if (agree || t.drainTicks > DRAIN_MAX) {
                // 1-tick re-sync to vanilla's target: the cart is parked, so the correction is not a visible motion. A target
                // far from the terminal pose is a stale one (vanilla movement is not sent while streaming): never jump to it.
                if (t.hasTarget && distSqr(t.vx, t.vy, t.vz, t.x[last], t.y[last], t.z[last]) < DRAIN_STALE * DRAIN_STALE) {
                    cart.setPos(t.vx, t.vy, t.vz);
                }
                statReleases++;
                TRACKS.remove(t.id);
                return FREE;
            }
            play = t.tick[last];
        } else {
            statStreamingCartTicks++;
        }
        pose(t, play, POSE);
        double nx = POSE[0], ny = POSE[1], nz = POSE[2];
        float nyaw = (float) POSE[3], npitch = (float) POSE[4];

        boolean hardCut = false;
        if (boot) {
            // the cart was placed by vanilla until now: ease the (small) offset out instead of popping, cut when it is large
            double d2 = distSqr(nx, ny, nz, cart.getX(), cart.getY(), cart.getZ());
            if (d2 > BLEND_MAX * BLEND_MAX) {
                hardCut = true;
            } else if (d2 > 0.05 * 0.05) {
                t.bx = cart.getX() - nx;
                t.by = cart.getY() - ny;
                t.bz = cart.getZ() - nz;
                t.blendAge = 0;
            }
        } else if (!Double.isNaN(t.prevPlay) && crossesCut(t, t.prevPlay, play)) {
            hardCut = true;
            t.blendAge = -1;
        }
        if (t.blendAge >= 0) {
            double u = Math.min(1.0, (double) t.blendAge / BLEND_TICKS);
            double w = 1.0 - u * u * (3.0 - 2.0 * u);
            nx += t.bx * w;
            ny += t.by * w;
            nz += t.bz * w;
            if (++t.blendAge > BLEND_TICKS) t.blendAge = -1;
        }
        Vec3 before = cart.position();
        cart.setPos(nx, ny, nz);
        // keep the entity yaw continuous (render lerp is linear): unwrap towards the previous yaw
        float yawNow = cart.getYRot();
        cart.setYRot(yawNow + Mth.wrapDegrees(nyaw - yawNow));
        cart.setXRot(npitch);
        if (hardCut) cart.setOldPosAndRot();
        t.prevPlay = play;
        t.hasPose = true;
        cart.setDeltaMovement(nx - before.x, ny - before.y, nz - before.z);
        return OWN;
    }

    private static double distSqr(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx, dy = ay - by, dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    /** True when a discontinuity-flagged sample stamped within (t0, t1] lies in the track's ring. */
    private static boolean crossesCut(Track t, double t0, double t1) {
        int n = Math.min(t.count, RING);
        for (int k = 0; k < n; k++) {
            int i = (t.count - 1 - k) & (RING - 1);
            if (t.cut[i] && t.tick[i] > t0 && t.tick[i] <= t1) return true;
            if (t.tick[i] <= t0) break;
        }
        return false;
    }

    /**
     * Pose of a track at server-tick time {@code at}: x, y, z, yaw, pitch. Holds the first/last sample outside the buffered
     * range and holds the previous sample until the stamp of a discontinuity sample (hard cut).
     */
    private static void pose(Track t, double at, double[] out) {
        int n = Math.min(t.count, RING);
        int newest = t.count - 1;
        int oldest = t.count - n;
        int i0 = oldest;
        for (int idx = newest; idx >= oldest; idx--) {
            if (t.tick[idx & (RING - 1)] <= at) {
                i0 = idx;
                break;
            }
        }
        int a = i0 & (RING - 1);
        if (i0 >= newest && at > t.tick[a] && t.finalTick == Long.MIN_VALUE && n >= 2) {
            // the stream is late: carry on at the last velocity for a short, bounded time instead of stalling
            int p0 = (newest - 1) & (RING - 1);
            double span = t.tick[a] - t.tick[p0];
            double dt = Math.min(at - t.tick[a], PlaybackClock.EXTRAPOLATE);
            if (span > 0.0 && !t.cut[a]) {
                double k = dt / span;
                out[0] = t.x[a] + (t.x[a] - t.x[p0]) * k;
                out[1] = t.y[a] + (t.y[a] - t.y[p0]) * k;
                out[2] = t.z[a] + (t.z[a] - t.z[p0]) * k;
                out[3] = t.yaw[a];
                out[4] = t.pitch[a];
                statExtrapolated++;
                return;
            }
        }
        if (i0 >= newest || at <= t.tick[a]) {
            set(out, t, a);
            return;
        }
        int b = (i0 + 1) & (RING - 1);
        if (t.cut[b]) {
            set(out, t, a);
            return;
        }
        double span = t.tick[b] - t.tick[a];
        double f = span <= 0.0 ? 1.0 : Mth.clamp((at - t.tick[a]) / span, 0.0, 1.0);
        out[0] = t.x[a] + (t.x[b] - t.x[a]) * f;
        out[1] = t.y[a] + (t.y[b] - t.y[a]) * f;
        out[2] = t.z[a] + (t.z[b] - t.z[a]) * f;
        out[3] = Mth.rotLerp((float) f, t.yaw[a], t.yaw[b]);
        out[4] = t.pitch[a] + (t.pitch[b] - t.pitch[a]) * (float) f;
    }

    private static void set(double[] out, Track t, int i) {
        out[0] = t.x[i];
        out[1] = t.y[i];
        out[2] = t.z[i];
        out[3] = t.yaw[i];
        out[4] = t.pitch[i];
    }
}
