package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import com.temog.notminelegacy.overdueoverhauls.OverdueOverhauls;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import javax.annotation.Nullable;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Network channel + packet definitions for the minecart overhaul.
 * <p>
 * Packets:
 * <ul>
 *   <li>{@link AccelInputPacket} — client→server: player W/S input while riding a minecart</li>
 *   <li>{@link ShakePacket} — server→client: trigger a camera/entity shake on crash impact</li>
 *   <li>{@link LinkSyncPacket} — server→client: sync minecart back-link state for rendering</li>
 * </ul>
 */
public final class MinecartNetwork {

    private static final String PROTOCOL = "1";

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
                AccelInputPacket::encode, AccelInputPacket::decode, AccelInputPacket::handle);

        CHANNEL.registerMessage(id++, ShakePacket.class,
                ShakePacket::encode, ShakePacket::decode, ShakePacket::handle);

        CHANNEL.registerMessage(id++, LinkSyncPacket.class,
                LinkSyncPacket::encode, LinkSyncPacket::decode, LinkSyncPacket::handle);
    }

    // ─── Client → Server: acceleration input ───────────────────────────────

    public static class AccelInputPacket {
        public final boolean accelerating;
        public final boolean braking;
        public final boolean backward;

        public AccelInputPacket(boolean accelerating, boolean braking, boolean backward) {
            this.accelerating = accelerating;
            this.braking = braking;
            this.backward = backward;
        }

        public static void encode(AccelInputPacket pkt, FriendlyByteBuf buf) {
            buf.writeBoolean(pkt.accelerating);
            buf.writeBoolean(pkt.braking);
            buf.writeBoolean(pkt.backward);
        }

        public static AccelInputPacket decode(FriendlyByteBuf buf) {
            return new AccelInputPacket(buf.readBoolean(), buf.readBoolean(), buf.readBoolean());
        }

        public static void handle(AccelInputPacket pkt, Supplier<NetworkEvent.Context> ctx) {
            ctx.get().enqueueWork(() -> {
                ServerPlayer player = ctx.get().getSender();
                if (player == null) return;
                Entity vehicle = player.getVehicle();
                if (vehicle instanceof AbstractMinecart cart) {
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

    // ─── Helpers ───────────────────────────────────────────────────────────

    /** Send a shake packet to all players tracking the given entity. */
    public static void sendShake(AbstractMinecart cart, float intensity) {
        CHANNEL.send(
                PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> cart),
                new ShakePacket(cart.getId(), intensity)
        );
    }

    /**
     * Send the current back-link state of a cart to all players tracking it.
     * Call after any link/unlink operation.
     */
    public static void sendLinkSync(AbstractMinecart cart) {
        UUID backUUID = TrainManager.getBackLink(cart);
        int backId = -1;
        if (backUUID != null) {
            @Nullable AbstractMinecart backCart = TrainManager.resolve(cart.level(), backUUID);
            if (backCart != null) backId = backCart.getId();
        }
        CHANNEL.send(
                PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> cart),
                new LinkSyncPacket(cart.getId(), backId)
        );
    }

    /**
     * Send link state for a specific cart to a single player (e.g. on StartTracking).
     */
    public static void sendLinkSyncToPlayer(AbstractMinecart cart, ServerPlayer player) {
        UUID backUUID = TrainManager.getBackLink(cart);
        int backId = -1;
        if (backUUID != null) {
            @Nullable AbstractMinecart backCart = TrainManager.resolve(cart.level(), backUUID);
            if (backCart != null) backId = backCart.getId();
        }
        CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new LinkSyncPacket(cart.getId(), backId)
        );
    }
}
