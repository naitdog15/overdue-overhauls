package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.client.ClientHudState;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import javax.annotation.Nullable;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Network channel + packet definitions for the minecart overhaul.
 * <p>
 * Packets:
 * <ul>
 *   <li>{@link AccelInputPacket} — client→server: player W/S input while riding a minecart</li>
 *   <li>{@link ShakePacket} — server→client: trigger a camera shake on crash impact, keyed to
 *       a cart ({@link #sendShake}) or to a player ({@link #sendShakeToPlayer})</li>
 *   <li>{@link LinkSyncPacket} — server→client: sync minecart back-link state for rendering</li>
 *   <li>{@link HudStatePacket} — server→client: ridden cart id / speed cap / crash speed / boost / fuel for the HUD</li>
 *   <li>{@link TrainMotionPacket} — server→client: one tick-stamped sample of every cart of a moving train</li>
 * </ul>
 */
public final class MinecartNetwork {

    private static final String PROTOCOL = "3";

    @SuppressWarnings("removal")
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(OverdueOverhauls.MODID, "minecart"),
            () -> PROTOCOL,
            PROTOCOL::equals,
            PROTOCOL::equals
    );

    private MinecartNetwork() {}

    /** Call once during mod init (common setup or constructor). */
    public static void register() {
        int id = 0;

        CHANNEL.registerMessage(id++, AccelInputPacket.class,
                AccelInputPacket::encode, AccelInputPacket::decode, AccelInputPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));

        CHANNEL.registerMessage(id++, ShakePacket.class,
                ShakePacket::encode, ShakePacket::decode, ShakePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(id++, LinkSyncPacket.class,
                LinkSyncPacket::encode, LinkSyncPacket::decode, LinkSyncPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        // Server-to-client only: a LAN guest must not be able to run a client handler on the integrated server thread.
        CHANNEL.registerMessage(id++, HudStatePacket.class,
                HudStatePacket::encode, HudStatePacket::decode, HudStatePacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));

        CHANNEL.registerMessage(id++, TrainMotionPacket.class,
                TrainMotionPacket::encode, TrainMotionPacket::decode, TrainMotionPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    // ─── Client → Server: acceleration input ───────────────────────────────

    public static class AccelInputPacket {
        public final boolean accelerating;
        public final boolean braking;
        public final boolean backward;
        /** Entity id of the cart the client was riding when it sent this input. */
        public final int cartEntityId;

        public AccelInputPacket(boolean accelerating, boolean braking, boolean backward, int cartEntityId) {
            this.accelerating = accelerating;
            this.braking = braking;
            this.backward = backward;
            this.cartEntityId = cartEntityId;
        }

        public static void encode(AccelInputPacket pkt, FriendlyByteBuf buf) {
            buf.writeBoolean(pkt.accelerating);
            buf.writeBoolean(pkt.braking);
            buf.writeBoolean(pkt.backward);
            buf.writeVarInt(pkt.cartEntityId);
        }

        public static AccelInputPacket decode(FriendlyByteBuf buf) {
            return new AccelInputPacket(buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                    buf.readVarInt());
        }

        public static void handle(AccelInputPacket pkt, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player == null) return;
                Entity vehicle = player.getVehicle();
                // Ignore input meant for a cart the player no longer rides (stale packet after remount).
                if (vehicle instanceof AbstractMinecart cart && cart.getId() == pkt.cartEntityId) {
                    TrainManager.setAccelInput(cart, pkt.accelerating, pkt.braking, pkt.backward);
                }
            });
            ctx.get().setPacketHandled(true);
        }
    }

    // ─── Server → Client: shake effect ─────────────────────────────────────

    public static class ShakePacket {
        public final int entityId;
        public final float intensity;

        public ShakePacket(int entityId, float intensity) {
            this.entityId = entityId;
            this.intensity = intensity;
        }

        public static void encode(ShakePacket pkt, FriendlyByteBuf buf) {
            buf.writeVarInt(pkt.entityId);
            buf.writeFloat(pkt.intensity);
        }

        public static ShakePacket decode(FriendlyByteBuf buf) {
            return new ShakePacket(buf.readVarInt(), buf.readFloat());
        }

        public static void handle(ShakePacket pkt, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                // Handled by MinecartClientEvents on the client side
                MinecartShakeState.triggerShake(pkt.entityId, pkt.intensity);
            });
            ctx.get().setPacketHandled(true);
        }
    }

    // ─── Server → Client: link sync ─────────────────────────────────────

    public static class LinkSyncPacket {
        public final int entityId;
        public final int backLinkId; // -1 = no back link

        public LinkSyncPacket(int entityId, int backLinkId) {
            this.entityId = entityId;
            this.backLinkId = backLinkId;
        }

        public static void encode(LinkSyncPacket pkt, FriendlyByteBuf buf) {
            buf.writeVarInt(pkt.entityId);
            buf.writeVarInt(pkt.backLinkId);
        }

        public static LinkSyncPacket decode(FriendlyByteBuf buf) {
            return new LinkSyncPacket(buf.readVarInt(), buf.readVarInt());
        }

        public static void handle(LinkSyncPacket pkt, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                TrainLinkCache.setBackLink(pkt.entityId, pkt.backLinkId);
            });
            ctx.get().setPacketHandled(true);
        }
    }

    // ─── Server → Client: HUD state ─────────────────────────────────────

    public static class HudStatePacket {
        /** Entity id of the cart this state was computed for (the cart the player rides). */
        public final int cartId;
        /** Server speed cap for the ridden train, blocks/second. */
        public final float capBps;
        /** Block-crash speed threshold, blocks/second. */
        public final float crashBps;
        public final boolean boosted;
        public final boolean brakeHold;
        /** Engine fuel 0..1, or -1 when the train has no engine. */
        public final float engineFuelFrac;
        /** Tension model extension: true when the three fields below travel (appended after the original layout). */
        public final boolean hasTension;
        /** Speed (b/s) the train can hold on the current track, or -1. */
        public final float vHoldBps;
        /** {@code TrainTension.Limit} ordinal of the current solve (0 power, 1 chain, 2 buffer, 3 coast). */
        public final byte limitKind;
        /** Highest per-link strain (tension / limit) of the train, quantised to 1/16 by the sender. */
        public final float maxStrain;

        public HudStatePacket(int cartId, float capBps, float crashBps, boolean boosted,
                              boolean brakeHold, float engineFuelFrac) {
            this(cartId, capBps, crashBps, boosted, brakeHold, engineFuelFrac, false, -1f, (byte) 0, 0f);
        }

        public HudStatePacket(int cartId, float capBps, float crashBps, boolean boosted,
                              boolean brakeHold, float engineFuelFrac,
                              boolean hasTension, float vHoldBps, byte limitKind, float maxStrain) {
            this.hasTension = hasTension;
            this.vHoldBps = vHoldBps;
            this.limitKind = limitKind;
            this.maxStrain = maxStrain;
            this.cartId = cartId;
            this.capBps = capBps;
            this.crashBps = crashBps;
            this.boosted = boosted;
            this.brakeHold = brakeHold;
            this.engineFuelFrac = engineFuelFrac;
        }

        public static void encode(HudStatePacket pkt, FriendlyByteBuf buf) {
            buf.writeVarInt(pkt.cartId);
            buf.writeFloat(pkt.capBps);
            buf.writeFloat(pkt.crashBps);
            buf.writeBoolean(pkt.boosted);
            buf.writeBoolean(pkt.brakeHold);
            buf.writeFloat(pkt.engineFuelFrac);
            // Tension extension: appended only when present, so the original layout is byte-identical without it.
            if (pkt.hasTension) {
                buf.writeFloat(pkt.vHoldBps);
                buf.writeByte(pkt.limitKind);
                buf.writeByte(Math.max(0, Math.min(255, Math.round(pkt.maxStrain * 127.5f))));
            }
        }

        public static HudStatePacket decode(FriendlyByteBuf buf) {
            int cartId = buf.readVarInt();
            float cap = buf.readFloat();
            float crash = buf.readFloat();
            boolean boosted = buf.readBoolean();
            boolean brakeHold = buf.readBoolean();
            float fuel = buf.readFloat();
            if (buf.readableBytes() >= 6) {
                float vHold = buf.readFloat();
                byte kind = buf.readByte();
                float maxStrain = buf.readUnsignedByte() / 127.5f;
                return new HudStatePacket(cartId, cap, crash, boosted, brakeHold, fuel, true, vHold, kind, maxStrain);
            }
            return new HudStatePacket(cartId, cap, crash, boosted, brakeHold, fuel);
        }

        public static void handle(HudStatePacket pkt, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() ->
                    DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> ClientHandlers.hudState(pkt)));
            ctx.get().setPacketHandled(true);
        }
    }

    /**
     * Client-only packet handlers. Kept in their own class so the client package is
     * referenced only from here, and this class is only ever loaded through
     * {@link DistExecutor} on the physical client (never on a dedicated server).
     */
    static final class ClientHandlers {
        private ClientHandlers() {}

        static void trainMotion(TrainMotionPacket pkt) {
            com.temog.notminelegacy.overdueoverhauls.minecart.client.TrainPlayback.onPacket(pkt);
        }

        static void hudState(HudStatePacket pkt) {
            ClientHudState.update(pkt.cartId, pkt.capBps, pkt.crashBps, pkt.boosted, pkt.brakeHold,
                    pkt.engineFuelFrac);
            if (pkt.hasTension) {
                ClientHudState.updateTension(pkt.vHoldBps, pkt.limitKind, pkt.maxStrain);
            } else {
                ClientHudState.updateTension(-1f, (byte) 0, 0f);
            }
        }
    }

    // ─── Helpers ───────────────────────────────────────────────────────────

    /** Test seam: sees every cart shake request before the rider filter; null outside tests. */
    public static volatile java.util.function.BiConsumer<AbstractMinecart, Float> shakeObserver;

    /**
     * Send a cart-keyed shake packet to the players riding the given cart. Only riders feel
     * the camera shake, so bystanders tracking the cart are not sent anything.
     */
    public static void sendShake(AbstractMinecart cart, float intensity) {
        java.util.function.BiConsumer<AbstractMinecart, Float> obs = shakeObserver;
        if (obs != null) obs.accept(cart, intensity);
        if (!cart.isVehicle()) return;
        ShakePacket packet = null;
        for (Entity passenger : cart.getPassengers()) {
            if (passenger instanceof ServerPlayer player) {
                if (packet == null) packet = new ShakePacket(cart.getId(), intensity);
                CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
            }
        }
    }

    /**
     * Send a shake keyed to the player itself (entity id = the player's id) to that player only.
     * Unlike {@link #sendShake} it is not tied to a cart, so it still plays out its normal
     * duration after the player has been dismounted (e.g. thrown out of a crashing cart).
     */
    public static void sendShakeToPlayer(ServerPlayer player, float intensity) {
        CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new ShakePacket(player.getId(), intensity)
        );
    }

    /** Sentinel from {@link #resolveBackId}: link is set but its partner is not loaded. */
    private static final int BACK_UNRESOLVED = Integer.MIN_VALUE;

    /**
     * Back-link id to put on the wire: {@code -1} when the cart has no back link, the
     * partner's entity id when it resolves to a loaded cart, or {@link #BACK_UNRESOLVED}
     * when a link is set but the partner is not loaded (callers must then send nothing, so
     * an unloaded partner never erases a link the client still has).
     */
    private static int resolveBackId(AbstractMinecart cart) {
        UUID backUUID = TrainManager.getBackLink(cart);
        if (backUUID == null) return -1;
        @Nullable AbstractMinecart backCart = TrainManager.resolve(cart.level(), backUUID);
        return backCart != null ? backCart.getId() : BACK_UNRESOLVED;
    }

    /**
     * Send the current back-link state of a cart to all players tracking it.
     * Call after any link/unlink operation. Sends nothing when the link is set
     * but its partner is not currently loaded.
     */
    public static void sendLinkSync(AbstractMinecart cart) {
        int backId = resolveBackId(cart);
        if (backId == BACK_UNRESOLVED) return;
        CHANNEL.send(
                PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> cart),
                new LinkSyncPacket(cart.getId(), backId)
        );
    }

    /**
     * Send link state for a specific cart to a single player (e.g. on StartTracking).
     * Sends nothing when the link is set but its partner is not currently loaded.
     */
    public static void sendLinkSyncToPlayer(AbstractMinecart cart, ServerPlayer player) {
        int backId = resolveBackId(cart);
        if (backId == BACK_UNRESOLVED) return;
        CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new LinkSyncPacket(cart.getId(), backId)
        );
    }
}
