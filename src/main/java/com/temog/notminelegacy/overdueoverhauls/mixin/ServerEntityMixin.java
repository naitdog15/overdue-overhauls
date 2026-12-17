package com.temog.notminelegacy.overdueoverhauls.mixin;

import com.temog.notminelegacy.overdueoverhauls.minecart.network.TrainMotionStream;

import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Consumer;

/**
 * Server side of the train motion stream's bandwidth rule: a cart whose movement already reaches its viewers through the
 * {@link TrainMotionStream} does not also send vanilla move / motion packets every tick (which would add the stream on top
 * of the traffic it replaces).
 * <p>
 * Only {@link ClientboundMoveEntityPacket} and {@link ClientboundSetEntityMotionPacket} are dropped, only inside
 * {@code sendChanges}; entity data, passengers, head rotation and teleports are untouched. Vanilla keeps its position codec
 * base ({@code VecDeltaCodec}) advancing while the deltas are not sent, so the client's codec would be stale when vanilla
 * packets resume. The mixin therefore forces a teleport packet (a teleport re-bases both ends) on the first tick a cart is
 * no longer streamed (FINAL, END, unlink, derail, stream off) and every {@link #SYNC_INTERVAL} ticks while it is, a safety net
 * for a viewer whose stream track is missing. A teleport is how vanilla itself re-syncs every 400 ticks; the client takes
 * one within a tick of travel of a stream sample as a re-sync only.
 */
@Mixin(ServerEntity.class)
public abstract class ServerEntityMixin {

    /** Ticks between forced vanilla position syncs of a streamed cart. */
    @Unique private static final int SYNC_INTERVAL = 20;

    @Shadow @Final private Entity entity;
    /** Ticks since the last teleport; above 400 vanilla sends one on this tick. */
    @Shadow private int teleportDelay;

    /** Whether the cart was streamed on the previous {@code sendChanges}. */
    @Unique private boolean oo$wasStreamed;
    /** Whether vanilla movement packets are dropped on the {@code sendChanges} in progress. */
    @Unique private boolean oo$suppress;
    @Unique private int oo$sinceSync;

    @Inject(method = "sendChanges", at = @At("HEAD"))
    private void oo_beginSendChanges(CallbackInfo ci) {
        oo$suppress = false;
        if (!(entity instanceof AbstractMinecart cart) || cart.level().isClientSide()) return;
        boolean now = TrainMotionStream.isStreamed(cart);
        if (now) {
            if (!oo$wasStreamed) {
                oo$sinceSync = 0;
            } else if (++oo$sinceSync >= SYNC_INTERVAL) {
                oo$sinceSync = 0;
                teleportDelay = 401; // vanilla then sends (and re-bases on) a teleport this tick
                TrainMotionStream.statSyncs++;
            }
            oo$suppress = true;
        } else if (oo$wasStreamed) {
            teleportDelay = 401; // back to vanilla: re-base the client's position codec first
            TrainMotionStream.statSyncs++;
        }
        oo$wasStreamed = now;
    }

    /** Every packet {@code sendChanges} hands to the tracker broadcast: move and motion packets of a streamed cart are skipped. */
    @Redirect(method = "sendChanges", at = @At(value = "INVOKE", target = "Ljava/util/function/Consumer;accept(Ljava/lang/Object;)V"))
    private void oo_filterBroadcast(Consumer<Object> broadcast, Object packet) {
        if (oo$suppress) {
            if (packet instanceof ClientboundMoveEntityPacket) {
                TrainMotionStream.statSuppressedMoves++;
                return;
            }
            if (packet instanceof ClientboundSetEntityMotionPacket) {
                TrainMotionStream.statSuppressedMotions++;
                return;
            }
        }
        broadcast.accept(packet);
    }
}
