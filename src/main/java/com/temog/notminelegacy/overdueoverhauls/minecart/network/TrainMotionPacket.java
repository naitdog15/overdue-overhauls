package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/**
 * Server to client: one coherent, tick-stamped sample of every cart of a train ("train motion stream").
 * <p>
 * A train is sampled once per server tick after the whole train solve, so all carts of the packet belong to the
 * same server instant. Positions are quantised to 1/{@value #SCALE} block. Frame kinds:
 * <ul>
 *   <li><b>keyframe</b> ({@link #KEY}): absolute quantised positions, the first packet of a stream generation, after any
 *       discontinuity ({@link #DISC}), to every newly tracking player and every {@code KEY_INTERVAL} ticks;</li>
 *   <li><b>delta</b>: per-cart short offsets from the previous packet of the same generation (+-8 blocks);</li>
 *   <li><b>end</b> ({@link #END}): lists carts that just left a generation (unlink, split, derail); the client hands them
 *       back to plain entity interpolation.</li>
 * </ul>
 * Wire layout: {@code byte flags, varint streamId, varint tick31, varint n}, then per kind
 * {@code n x (varint id, 3 x zigzag varlong, byte yaw, byte pitch)} (keyframe),
 * {@code n x (3 x short, byte yaw, byte pitch)} (delta, members in the order of the generation's keyframe) or
 * {@code n x varint id} (end). The decoder bounds-checks the member count against {@link #MAX_MEMBERS} before allocating and
 * decodes a malformed packet as {@link #invalid}; a truncated buffer may still raise a buffer exception,
 * which the network layer treats as a bad packet.
 */
public final class TrainMotionPacket {

    public static final int KEY = 1;
    /** Stream stops: the last packet of a generation, sent after the train has been quiet for a while. */
    public static final int FINAL = 2;
    /** Set by the sender when the packet covers only some members of the train (the rest are unloaded or out of range); the decoder and client do not read it. */
    public static final int PARTIAL = 4;
    public static final int DISC = 8;
    public static final int END = 16;
    /**
     * Tension model (P5): a per-link strain block follows the member data of a keyframe or delta frame: {@code n - 1} bytes,
     * byte k = strain of the link between member k and member k + 1 (link order), 0..255 = 0..2 x the coupler limit.
     * Never set on an END frame. A frame without the flag has the original layout, byte for byte.
     */
    public static final int STRAIN = 32;

    /** Quantisation: positions travel in units of 1/4096 block. */
    public static final double SCALE = 4096.0;
    /** Largest member count the decoder accepts. */
    public static final int MAX_MEMBERS = 64;
    /** Largest per-axis step a delta may carry, in quantised units (shorts). */
    public static final long MAX_DELTA = 32000L;

    public final int flags;
    public final int streamId;
    /** Server tick, low 31 bits. */
    public final int tick;
    public final int n;
    /** Cart entity ids (keyframe and end). */
    public final int[] ids;
    /** Absolute quantised position per cart (keyframe), or delta in quantised units (delta frame). */
    public final long[] qx, qy, qz;
    /** Rotation bytes (1/256 turn), keyframe and delta frames. */
    public final byte[] yaw, pitch;
    public final boolean invalid;
    /** Per-link strain bytes (length n - 1) when {@link #STRAIN} is set, else null. */
    public final byte[] strain;

    public TrainMotionPacket(int flags, int streamId, int tick, int n, int[] ids, long[] qx, long[] qy, long[] qz,
                             byte[] yaw, byte[] pitch, boolean invalid) {
        this(flags, streamId, tick, n, ids, qx, qy, qz, yaw, pitch, invalid, null);
    }

    public TrainMotionPacket(int flags, int streamId, int tick, int n, int[] ids, long[] qx, long[] qy, long[] qz,
                             byte[] yaw, byte[] pitch, boolean invalid, byte[] strain) {
        this.flags = flags;
        this.streamId = streamId;
        this.tick = tick;
        this.n = n;
        this.ids = ids;
        this.qx = qx;
        this.qy = qy;
        this.qz = qz;
        this.yaw = yaw;
        this.pitch = pitch;
        this.invalid = invalid;
        this.strain = strain;
    }

    public boolean isKey() { return (flags & KEY) != 0; }
    public boolean isEnd() { return (flags & END) != 0; }
    public boolean isFinal() { return (flags & FINAL) != 0; }
    public boolean isDisc() { return (flags & DISC) != 0; }
    public boolean hasStrain() { return (flags & STRAIN) != 0 && strain != null; }

    private static long zigzag(long v) { return (v << 1) ^ (v >> 63); }
    private static long unzigzag(long v) { return (v >>> 1) ^ -(v & 1L); }

    public static void encode(TrainMotionPacket p, FriendlyByteBuf buf) {
        buf.writeByte(p.flags);
        buf.writeVarInt(p.streamId);
        buf.writeVarInt(p.tick);
        buf.writeVarInt(p.n);
        if (p.isEnd()) {
            for (int i = 0; i < p.n; i++) buf.writeVarInt(p.ids[i]);
        } else if (p.isKey()) {
            for (int i = 0; i < p.n; i++) {
                buf.writeVarInt(p.ids[i]);
                buf.writeVarLong(zigzag(p.qx[i]));
                buf.writeVarLong(zigzag(p.qy[i]));
                buf.writeVarLong(zigzag(p.qz[i]));
                buf.writeByte(p.yaw[i]);
                buf.writeByte(p.pitch[i]);
            }
        } else {
            for (int i = 0; i < p.n; i++) {
                buf.writeShort((int) p.qx[i]);
                buf.writeShort((int) p.qy[i]);
                buf.writeShort((int) p.qz[i]);
                buf.writeByte(p.yaw[i]);
                buf.writeByte(p.pitch[i]);
            }
        }
        if (!p.isEnd() && p.hasStrain()) {
            for (int i = 0; i < p.n - 1; i++) buf.writeByte(i < p.strain.length ? p.strain[i] : 0);
        }
    }

    public static TrainMotionPacket decode(FriendlyByteBuf buf) {
        int flags = buf.readUnsignedByte();
        int streamId = buf.readVarInt();
        int tick = buf.readVarInt();
        int n = buf.readVarInt();
        if (n < 0 || n > MAX_MEMBERS) {
            buf.skipBytes(buf.readableBytes());
            return new TrainMotionPacket(flags, streamId, tick, 0, new int[0], new long[0], new long[0], new long[0],
                    new byte[0], new byte[0], true);
        }
        int[] ids = new int[n];
        long[] qx = new long[n], qy = new long[n], qz = new long[n];
        byte[] yaw = new byte[n], pitch = new byte[n];
        byte[] strain = null;
        try {
            if ((flags & END) != 0) {
                for (int i = 0; i < n; i++) ids[i] = buf.readVarInt();
            } else if ((flags & KEY) != 0) {
                for (int i = 0; i < n; i++) {
                    ids[i] = buf.readVarInt();
                    qx[i] = unzigzag(buf.readVarLong());
                    qy[i] = unzigzag(buf.readVarLong());
                    qz[i] = unzigzag(buf.readVarLong());
                    yaw[i] = buf.readByte();
                    pitch[i] = buf.readByte();
                }
            } else {
                for (int i = 0; i < n; i++) {
                    qx[i] = buf.readShort();
                    qy[i] = buf.readShort();
                    qz[i] = buf.readShort();
                    yaw[i] = buf.readByte();
                    pitch[i] = buf.readByte();
                }
            }
            if ((flags & END) == 0 && (flags & STRAIN) != 0) {
                strain = new byte[Math.max(0, n - 1)];
                for (int i = 0; i < strain.length; i++) strain[i] = buf.readByte();
            }
        } catch (RuntimeException ex) {
            return new TrainMotionPacket(flags, streamId, tick, 0, new int[0], new long[0], new long[0], new long[0],
                    new byte[0], new byte[0], true);
        }
        return new TrainMotionPacket(flags, streamId, tick, n, ids, qx, qy, qz, yaw, pitch, false, strain);
    }

    private static int varIntSize(long v) {
        int size = 1;
        while ((v & ~0x7FL) != 0L) {
            size++;
            v >>>= 7;
        }
        return size;
    }

    /** Encoded payload size in bytes (no channel framing), computed without allocating; feeds the dev bandwidth counters. */
    public static int wireSize(TrainMotionPacket p) {
        int size = 1 + varIntSize(p.streamId & 0xFFFFFFFFL) + varIntSize(p.tick & 0xFFFFFFFFL) + varIntSize(p.n);
        if (p.isEnd()) {
            for (int i = 0; i < p.n; i++) size += varIntSize(p.ids[i] & 0xFFFFFFFFL);
        } else if (p.isKey()) {
            for (int i = 0; i < p.n; i++) {
                size += varIntSize(p.ids[i] & 0xFFFFFFFFL) + varIntSize(zigzag(p.qx[i])) + varIntSize(zigzag(p.qy[i]))
                        + varIntSize(zigzag(p.qz[i])) + 2;
            }
        } else {
            size += p.n * 8;
        }
        if (!p.isEnd() && p.hasStrain()) size += Math.max(0, p.n - 1);
        return size;
    }

    /** Client-side handler. Registered server-to-client only; a client-to-server arrival (LAN guest) is dropped unhandled. */
    public static void handle(TrainMotionPacket pkt, Supplier<NetworkEvent.Context> ctx) {
        if (ctx.get().getDirection() != NetworkDirection.PLAY_TO_CLIENT) {
            ctx.get().setPacketHandled(true);
            return;
        }
        ctx.get().enqueueWork(() ->
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> MinecartNetwork.ClientHandlers.trainMotion(pkt)));
        ctx.get().setPacketHandled(true);
    }
}
