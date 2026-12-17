package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TensionFeedback;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainWatcher;
import com.temog.notminelegacy.overdueoverhauls.minecart.events.MinecartTickHandler;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.level.Level;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Server half of the train motion stream (design C1): once per server tick, after the whole train solve, every linked
 * group of OO carts that is moving is sampled as one atomic, tick-stamped {@link TrainMotionPacket} and sent once to the
 * union of the players tracking any member.
 * <p>
 * Identity: a <i>stream generation</i> is the ordered member list of a train; any link, unlink, split, merge or
 * entity-ticking change builds a new generation (new {@code streamId}, keyframe) and ends the old one. Solo carts are not
 * streamed: they stay on vanilla entity packets. Vanilla packets are unchanged and remain authoritative for spawn, parked
 * carts, teleports and hand-over.
 * <p>
 * Gating: a stream starts when any member moves faster than {@link #START_SPEED} or steps more than
 * {@link #START_DISP} in one tick, and stops after {@link #IDLE_TICKS} quiet ticks with a {@code FINAL} packet
 * carrying the terminal pose. A parked train sends nothing and a world without players does no work.
 * <p>
 * Recipients come from the {@code StartTracking}/{@code StopTracking} events (the exact vanilla tracker pairing), so a
 * player tracking only part of a train still receives the whole stream, and a player starting to track any member is
 * sent a keyframe next tick. All state is touched on the server thread only.
 */
@Mod.EventBusSubscriber(modid = OverdueOverhauls.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class TrainMotionStream {

    /** Ticks between periodic keyframes while a stream is active (re-sync safety net). */
    static final int KEY_INTERVAL = 20;
    /** Quiet ticks (below the stop thresholds) before a stream ends with a FINAL packet. */
    static final int IDLE_TICKS = 10;
    /** Start thresholds, blocks per tick / blocks per tick of displacement. */
    static final double START_SPEED = 0.02;
    static final double START_DISP = 0.01;
    /** A delta frame carries a strain block when any link moved by this many bytes (1/16 of the limit = 8 of 255 at 2 x limit). */
    static final int STRAIN_SEND_STEP = 8;
    /** Stop thresholds. */
    static final double STOP_SPEED = 0.005;
    static final double STOP_DISP = 0.002;

    private TrainMotionStream() {}

    /** One stream generation: a fixed ordered member list plus the per-tick sampling state. */
    private static final class Stream {
        final int id;
        final int[] ids;
        /** Quantised positions of the previous tick's sample (3 per member): the delta base. */
        long[] q;
        boolean active;
        int idleTicks;
        long lastKeyTick = Long.MIN_VALUE;
        /** Server tick of the last sample actually sent to a recipient (while active, the members' vanilla movement is suppressed). */
        long sentTick = Long.MIN_VALUE;
        /** Per-link strain bytes of the last strain block sent (tension model); null until the first one. */
        byte[] sentStrain;
        /** Players that already hold this generation's keyframe. */
        final Set<UUID> keyed = new HashSet<>();

        Stream(int id, int[] ids) {
            this.id = id;
            this.ids = ids;
        }
    }

    private static final class LevelState {
        /** Lead (front-most streamed member) entity id -> its current generation. */
        final Map<Integer, Stream> byLead = new HashMap<>();
        /** Cart entity id -> players currently tracking it. */
        final Int2ObjectOpenHashMap<List<ServerPlayer>> viewers = new Int2ObjectOpenHashMap<>();
        /** Carts of the generations that were sampled to a viewer this tick: their vanilla move/motion packets are suppressed. */
        final IntOpenHashSet streamed = new IntOpenHashSet();
    }

    private static final Map<ResourceKey<Level>, LevelState> STATES = new HashMap<>();
    private static int nextStreamId = 1;

    // ─── dev counters (read by the pocket harness) ────────────────────────

    /** Packets handed to the channel (one per recipient group, not per player). */
    public static volatile long statPackets;
    /** Payload bytes handed to the channel, counted once per recipient connection. */
    public static volatile long statBytes;
    /** Keyframe / delta / final / end packets (per group). */
    public static volatile long statKeys, statDeltas, statFinals, statEnds;
    /** Server ticks on which at least one stream packet was sent. */
    public static volatile long statSendTicks;
    /** Vanilla move / motion packets of streamed carts that were not sent, and vanilla position re-syncs forced instead. */
    public static volatile long statSuppressedMoves, statSuppressedMotions, statSyncs;

    /** Test seam: resets the dev counters. */
    public static void resetStats() {
        statPackets = statBytes = statKeys = statDeltas = statFinals = statEnds = statSendTicks = 0L;
        statSuppressedMoves = statSuppressedMotions = statSyncs = 0L;
    }

    // ─── viewer registry ──────────────────────────────────────────────────

    private static LevelState state(ResourceKey<Level> dim) {
        return STATES.computeIfAbsent(dim, k -> new LevelState());
    }

    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getTarget() instanceof AbstractMinecart cart) || !(event.getEntity() instanceof ServerPlayer player)) return;
        if (cart.level().isClientSide() || !MinecartTickHandler.isOOTicked(cart)) return;
        LevelState st = state(cart.level().dimension());
        List<ServerPlayer> list = st.viewers.computeIfAbsent(cart.getId(), k -> new ArrayList<>(2));
        if (!list.contains(player)) list.add(player);
        // A player that starts to track any member needs the generation's keyframe next tick.
        UUID uuid = player.getUUID();
        for (Stream s : st.byLead.values()) {
            if (contains(s.ids, cart.getId())) s.keyed.remove(uuid);
        }
    }

    @SubscribeEvent
    public static void onStopTracking(PlayerEvent.StopTracking event) {
        if (!(event.getTarget() instanceof AbstractMinecart cart) || !(event.getEntity() instanceof ServerPlayer player)) return;
        if (cart.level().isClientSide()) return;
        LevelState st = STATES.get(cart.level().dimension());
        if (st == null) return;
        List<ServerPlayer> list = st.viewers.get(cart.getId());
        if (list == null) return;
        list.remove(player);
        if (list.isEmpty()) st.viewers.remove(cart.getId());
    }

    private static boolean contains(int[] ids, int id) {
        for (int v : ids) if (v == id) return true;
        return false;
    }

    /**
     * True while this cart's movement reaches its viewers through the train motion stream: the vanilla move / motion packets
     * of the cart are then not sent (server thread; read by {@code ServerEntityMixin}). Whenever a cart enters or leaves
     * this state vanilla position sync is re-established with a teleport packet, so the client's position codec never drifts.
     */
    public static boolean isStreamed(AbstractMinecart cart) {
        LevelState st = STATES.get(cart.level().dimension());
        return st != null && !st.streamed.isEmpty() && st.streamed.contains(cart.getId());
    }

    /** A level without any tracked OO cart: drops its stream state (stale generations would otherwise wait for carts to return). */
    public static void onLevelIdle(ServerLevel level) {
        LevelState st = STATES.get(level.dimension());
        if (st == null) return;
        st.byLead.clear(); // the viewer registry stays: it follows vanilla tracking, not the carts
        st.streamed.clear();
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        STATES.clear();
        nextStreamId = 1;
    }

    // ─── per-tick sampling ────────────────────────────────────────────────

    /**
     * Samples and sends every moving train of one level. Call once per server tick after the full train solve.
     *
     * @param carts the level's entity-ticking, alive OO carts of this tick
     */
    public static void onTickEnd(ServerLevel level, List<AbstractMinecart> carts, long serverTick) {
        LevelState st = STATES.get(level.dimension());
        if (!MinecartOverhaulConfig.TRAIN_MOTION_STREAM.get() || level.players().isEmpty()) {
            if (st != null) {
                // Switched off while trains run: tell the viewers (every member leaves), or their carts wait out the silence.
                if (!level.players().isEmpty()) {
                    IntOpenHashSet none = new IntOpenHashSet();
                    for (Stream s : st.byLead.values()) if (s.active) sendEnd(st, level, s, none, serverTick);
                }
                st.byLead.clear();
                st.streamed.clear();
            }
            return;
        }
        if (st == null) st = state(level.dimension());
        st.streamed.clear();
        if (st.byLead.isEmpty()) {
            // nothing streamed yet: allocate nothing unless a train exists in this level
            boolean linked = false;
            for (int i = 0, n = carts.size(); i < n && !linked; i++) {
                AbstractMinecart c = carts.get(i);
                linked = TrainManager.hasBackLink(c) || TrainManager.hasFrontLink(c);
            }
            if (!linked) return;
        }

        IntOpenHashSet ticking = new IntOpenHashSet(carts.size() * 2);
        for (AbstractMinecart c : carts) if (c.isAlive()) ticking.add(c.getId());

        IntOpenHashSet visited = new IntOpenHashSet();
        IntOpenHashSet streamed = new IntOpenHashSet();
        Set<Integer> liveLeads = new HashSet<>();
        List<Stream> retired = null;
        boolean sentAny = false;

        for (AbstractMinecart cart : carts) {
            if (!cart.isAlive() || visited.contains(cart.getId())) continue;
            if (!TrainManager.hasFrontLink(cart) && !TrainManager.hasBackLink(cart)) continue; // solo: vanilla packets
            List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
            List<AbstractMinecart> members = new ArrayList<>(train.size());
            for (AbstractMinecart m : train) {
                visited.add(m.getId());
                if (ticking.contains(m.getId())) members.add(m);
            }
            if (members.size() < 2 || members.size() > TrainMotionPacket.MAX_MEMBERS) continue;
            boolean partial = members.size() < train.size();

            int n = members.size();
            int[] ids = new int[n];
            for (int i = 0; i < n; i++) ids[i] = members.get(i).getId();
            int lead = ids[0];
            liveLeads.add(lead);
            for (int id : ids) streamed.add(id);

            Stream s = st.byLead.get(lead);
            boolean inherited = false;
            if (s == null || !Arrays.equals(s.ids, ids)) {
                boolean wasActive = s != null && s.active;
                if (s != null) {
                    if (retired == null) retired = new ArrayList<>(2);
                    retired.add(s);
                }
                // A split or a front merge changes the lead: the moving train it came from may sit under another lead.
                if (!wasActive) wasActive = sharesActive(st, retired, ids);
                s = new Stream(nextStreamId++, ids);
                if (nextStreamId <= 0) nextStreamId = 1;
                st.byLead.put(lead, s);
                // A moving train that is re-linked, split or merged keeps streaming without a gap.
                s.active = wasActive;
                inherited = wasActive;
            }

            long[] q = new long[3 * n];
            double maxSpeed = 0.0;
            for (int i = 0; i < n; i++) {
                AbstractMinecart m = members.get(i);
                q[3 * i] = Math.round(m.getX() * TrainMotionPacket.SCALE);
                q[3 * i + 1] = Math.round(m.getY() * TrainMotionPacket.SCALE);
                q[3 * i + 2] = Math.round(m.getZ() * TrainMotionPacket.SCALE);
                maxSpeed = Math.max(maxSpeed, m.getDeltaMovement().length());
            }
            long maxStep = 0L;
            boolean disc = false;
            if (s.q != null) {
                for (int i = 0; i < q.length; i++) {
                    long d = Math.abs(q[i] - s.q[i]);
                    maxStep = Math.max(maxStep, d);
                    if (d > TrainMotionPacket.MAX_DELTA) disc = true;
                }
            }
            double maxDisp = maxStep / TrainMotionPacket.SCALE;
            boolean moving = maxSpeed > START_SPEED || maxDisp > START_DISP;
            boolean quiet = maxSpeed < STOP_SPEED && maxDisp < STOP_DISP;

            int flags = partial ? TrainMotionPacket.PARTIAL : 0;
            if (inherited) {
                sentAny |= send(st, level, s, members, q, flags | TrainMotionPacket.KEY, true, serverTick);
            } else if (!s.active) {
                if (moving) {
                    s.active = true;
                    s.idleTicks = 0;
                    sentAny |= send(st, level, s, members, q, flags | TrainMotionPacket.KEY, true, serverTick);
                }
            } else {
                s.idleTicks = quiet ? s.idleTicks + 1 : 0;
                if (disc) {
                    sentAny |= send(st, level, s, members, q, flags | TrainMotionPacket.KEY | TrainMotionPacket.DISC, true, serverTick);
                } else if (s.idleTicks >= IDLE_TICKS) {
                    s.active = false;
                    sentAny |= send(st, level, s, members, q, flags | TrainMotionPacket.FINAL, false, serverTick);
                } else if (serverTick - s.lastKeyTick >= KEY_INTERVAL) {
                    sentAny |= send(st, level, s, members, q, flags | TrainMotionPacket.KEY, true, serverTick);
                } else {
                    sentAny |= send(st, level, s, members, q, flags, false, serverTick);
                }
            }
            s.q = q;
        }

        // The members of every generation that was sampled to a viewer this tick: vanilla stops sending their movement.
        for (Stream s : st.byLead.values()) {
            if (s.active && s.sentTick == serverTick) {
                for (int id : s.ids) st.streamed.add(id);
            }
        }

        // Generations that disappeared this tick (dissolved) or were replaced: end them for carts that left every stream.
        for (Iterator<Map.Entry<Integer, Stream>> it = st.byLead.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<Integer, Stream> e = it.next();
            if (!liveLeads.contains(e.getKey())) {
                if (retired == null) retired = new ArrayList<>(2);
                retired.add(e.getValue());
                it.remove();
            }
        }
        if (retired != null) {
            for (Stream old : retired) {
                if (old.active) sentAny |= sendEnd(st, level, old, streamed, serverTick);
            }
        }
        if (sentAny) statSendTicks++;
    }

    /** True when a running generation (current or just retired) holds any of these carts: this one continues its motion. */
    private static boolean sharesActive(LevelState st, List<Stream> retired, int[] ids) {
        for (Stream o : st.byLead.values()) {
            if (o.active && sharesMember(o.ids, ids)) return true;
        }
        if (retired != null) {
            for (Stream o : retired) {
                if (o.active && sharesMember(o.ids, ids)) return true;
            }
        }
        return false;
    }

    private static boolean sharesMember(int[] a, int[] b) {
        for (int x : a) {
            if (contains(b, x)) return true;
        }
        return false;
    }

    private static List<ServerPlayer> recipients(LevelState st, ServerLevel level, int[] ids) {
        List<ServerPlayer> out = null;
        for (int id : ids) {
            List<ServerPlayer> list = st.viewers.get(id);
            if (list == null) continue;
            for (int i = list.size() - 1; i >= 0; i--) {
                ServerPlayer p = list.get(i);
                if (p.isRemoved() || p.level() != level || p.hasDisconnected()) {
                    list.remove(i);
                    continue;
                }
                if (out == null) out = new ArrayList<>(2);
                if (!out.contains(p)) out.add(p);
            }
        }
        return out;
    }

    /** Strain ratio (tension / limit) as a byte: 0..255 = 0..2 x the limit. */
    static byte strainByte(double ratio) {
        return (byte) Mth.clamp((int) Math.round(ratio * 127.5), 0, 255);
    }

    private static byte rot(float degrees) {
        return (byte) Mth.floor(degrees * 256.0F / 360.0F);
    }

    /** Builds and sends one sample to the stream's recipients; returns true when something was sent. */
    private static boolean send(LevelState st, ServerLevel level, Stream s, List<AbstractMinecart> members, long[] q,
                                int flags, boolean keyAll, long serverTick) {
        List<ServerPlayer> rec = recipients(st, level, s.ids);
        if (rec == null) {
            if (keyAll) s.lastKeyTick = serverTick;
            return false;
        }
        int n = s.ids.length;
        boolean wantFinal = (flags & TrainMotionPacket.FINAL) != 0;
        List<Connection> keyConns = new ArrayList<>(2);
        List<Connection> deltaConns = new ArrayList<>(2);
        List<UUID> newlyKeyed = new ArrayList<>(2);
        for (ServerPlayer p : rec) {
            boolean needKey = keyAll || !s.keyed.contains(p.getUUID());
            if (needKey) {
                keyConns.add(p.connection.connection);
                newlyKeyed.add(p.getUUID());
            } else {
                deltaConns.add(p.connection.connection);
            }
        }
        if (keyAll) {
            s.keyed.clear();
            s.lastKeyTick = serverTick;
        }
        s.keyed.addAll(newlyKeyed);

        byte[] yaw = new byte[n], pitch = new byte[n];
        for (int i = 0; i < n; i++) {
            yaw[i] = rot(members.get(i).getYRot());
            pitch[i] = rot(members.get(i).getXRot());
        }
        int tick = (int) (serverTick & 0x7FFFFFFFL);
        // Tension model: per-link strain bytes. Keyframes always carry the block; deltas only when a link changed by 1/16 or more.
        byte[] strain = null;
        boolean strainChanged = false;
        if (n >= 2 && (flags & TrainMotionPacket.PARTIAL) == 0 && TensionFeedback.active()) {
            strain = new byte[n - 1];
            for (int i = 0; i < n - 1; i++) {
                strain[i] = strainByte(TrainWatcher.getStrain(members.get(i).getUUID()));
            }
            if (s.sentStrain == null || s.sentStrain.length != strain.length) {
                strainChanged = true;
            } else {
                for (int i = 0; i < strain.length; i++) {
                    if (Math.abs((strain[i] & 0xFF) - (s.sentStrain[i] & 0xFF)) >= STRAIN_SEND_STEP) {
                        strainChanged = true;
                        break;
                    }
                }
            }
        }
        if (!keyConns.isEmpty()) {
            long[] qx = new long[n], qy = new long[n], qz = new long[n];
            for (int i = 0; i < n; i++) {
                qx[i] = q[3 * i];
                qy[i] = q[3 * i + 1];
                qz[i] = q[3 * i + 2];
            }
            boolean withStrain = strain != null;
            transmit(new TrainMotionPacket(flags | TrainMotionPacket.KEY | (withStrain ? TrainMotionPacket.STRAIN : 0), s.id, tick,
                    n, s.ids, qx, qy, qz, yaw, pitch, false, withStrain ? strain : null), keyConns);
        }
        if (!deltaConns.isEmpty()) {
            long[] dx = new long[n], dy = new long[n], dz = new long[n];
            for (int i = 0; i < n; i++) {
                dx[i] = q[3 * i] - s.q[3 * i];
                dy[i] = q[3 * i + 1] - s.q[3 * i + 1];
                dz[i] = q[3 * i + 2] - s.q[3 * i + 2];
            }
            boolean withStrain = strain != null && strainChanged;
            transmit(new TrainMotionPacket((flags & ~TrainMotionPacket.KEY) | (withStrain ? TrainMotionPacket.STRAIN : 0), s.id, tick,
                    n, null, dx, dy, dz, yaw, pitch, false, withStrain ? strain : null), deltaConns);
        }
        if (strain != null && (strainChanged || !keyConns.isEmpty())) s.sentStrain = strain;
        if (wantFinal) statFinals++;
        s.sentTick = serverTick;
        return true;
    }

    /** Tells the old generation's recipients which carts left every stream so they return to vanilla interpolation. */
    private static boolean sendEnd(LevelState st, ServerLevel level, Stream old, IntOpenHashSet stillStreamed, long serverTick) {
        int[] gone = Arrays.stream(old.ids).filter(id -> !stillStreamed.contains(id)).toArray();
        if (gone.length == 0) return false;
        List<ServerPlayer> rec = recipients(st, level, old.ids);
        if (rec == null) return false;
        List<Connection> conns = new ArrayList<>(rec.size());
        for (ServerPlayer p : rec) conns.add(p.connection.connection);
        long[] none = new long[gone.length];
        byte[] zero = new byte[gone.length];
        TrainMotionPacket pkt = new TrainMotionPacket(TrainMotionPacket.END, old.id, (int) (serverTick & 0x7FFFFFFFL),
                gone.length, gone, none, none, none, zero, zero, false);
        transmit(pkt, conns);
        return true;
    }

    private static void transmit(TrainMotionPacket pkt, List<Connection> conns) {
        MinecartNetwork.CHANNEL.send(PacketDistributor.NMLIST.with(() -> conns), pkt);
        statPackets++;
        statBytes += (long) TrainMotionPacket.wireSize(pkt) * conns.size();
        if (pkt.isEnd()) statEnds++;
        else if (pkt.isKey()) statKeys++;
        else statDeltas++;
    }
}
