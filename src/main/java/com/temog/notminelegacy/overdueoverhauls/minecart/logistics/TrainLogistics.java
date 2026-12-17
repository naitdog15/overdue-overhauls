package com.temog.notminelegacy.overdueoverhauls.minecart.logistics;

import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoHold;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoKind;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoRules;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOHopperMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOTNTMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.logistics.CartEndpoints.Cls;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.UUID;

/**
 * Train logistics, neighbours only: a coupled hopper cart is a hopper between the two carts coupled
 * to it. Items flow from the FRONT of the moving train to the BACK: the hopper takes at most one item per
 * attempt from the neighbour AHEAD of it (furnace output or cargo-hold ore) and gives at most one item per
 * attempt to the neighbour BEHIND it. Ahead and behind come from the hopper's stabilised travel vector, never
 * from the link side. It acts only while the train moves. Only hopper carts move items: no other cart type
 * hands anything on by itself. Server thread only; no routing table, no train-list read.
 */
public final class TrainLogistics {

    private TrainLogistics() {}

    /** Ticks the travel direction must hold after a reversal before a hopper transfers again. */
    static final int STABLE_TICKS = 10;

    /** Below this a neighbour does not count as "ahead" by dot product. */
    static final double AHEAD_EPSILON = 1.0e-6;

    private static long attempts;
    private static long moves;
    private static long lookups;

    public static long attemptsTotal() { return attempts; }
    public static long movesTotal() { return moves; }
    public static long lookupsTotal() { return lookups; }

    public static void tickHopper(OOHopperMinecart h) {
        // 1. Cheap gates, no lookup.
        if (!MinecartOverhaulConfig.LOGISTICS_ENABLED.get()) return;
        if (!h.isEnabled()) return;
        if (CrashHandler.isDoomed(h)) return;
        if (!TrainManager.hasFrontLink(h) && !TrainManager.hasBackLink(h)) return;
        Vec3 v = h.getDeltaMovement();
        long now = h.level().getGameTime();
        // Direction hysteresis: remember the last non-zero travel direction; a reversal (e.g. a one-tick coupling
        // spring jolt at launch) holds transfers for STABLE_TICKS, so "ahead" never comes from a single odd tick.
        double v2 = v.x * v.x + v.z * v.z;
        if (v2 > 1.0E-6) {
            // A hopper with no stored direction (just placed or loaded: travel is not saved) also starts the hold.
            boolean fresh = h.getTravelX() == 0.0 && h.getTravelZ() == 0.0;
            if (fresh || v.x * h.getTravelX() + v.z * h.getTravelZ() < 0.0) h.setTravelStableSince(now);
            h.setTravel(v.x, v.z);
        }
        double min = MinecartOverhaulConfig.LOGISTICS_MIN_TRANSFER_SPEED.get() / 20.0;
        if (v2 < min * min) return;
        if (now - h.getTravelStableSince() < STABLE_TICKS) return;
        if (now < h.getLogisticsNextTick()) return;
        if (!(h.level() instanceof ServerLevel sl)) return;

        // 2. Resolve and validate the two neighbours.
        attempts++;
        AbstractMinecart nf = validNeighbour(h, sl, TrainManager.getFrontLink(h), true);
        AbstractMinecart nb = validNeighbour(h, sl, TrainManager.getBackLink(h), false);

        // 3. Grace signature.
        UUID idF = nf == null ? null : nf.getUUID();
        UUID idB = nb == null ? null : nb.getUUID();
        // A long gap between attempts means the train stood still: the 3 s of travel starts over.
        boolean pausedTravel = now - h.getLastAttemptTick() > 4L * MinecartOverhaulConfig.LOGISTICS_INTERVAL.get();
        h.setLastAttemptTick(now);
        if (pausedTravel || !Objects.equals(idF, h.getGraceFront()) || !Objects.equals(idB, h.getGraceBack())) {
            h.setGrace(idF, idB);
            h.setNeighboursStableSince(now);
        }

        if (nf != null || nb != null) {
            // 4. Ahead / behind by the stabilised travel vector (never raw velocity, never the link side).
            // A neighbour with |dot| <= epsilon is neither: it neither gives nor takes.
            AbstractMinecart ahead = null;
            AbstractMinecart behind = null;
            boolean behindIsFront = false;
            for (int i = 0; i < 2; i++) {
                AbstractMinecart n = i == 0 ? nf : nb;
                if (n == null) continue;
                double dot = (n.getX() - h.getX()) * h.getTravelX() + (n.getZ() - h.getZ()) * h.getTravelZ();
                if (dot > AHEAD_EPSILON) {
                    ahead = n;
                } else if (dot < -AHEAD_EPSILON) {
                    behind = n;
                    behindIsFront = i == 0;
                }
            }

            // 5. Push to the neighbour behind.
            if (behind != null) push(h, behind, behindIsFront, now);

            // 6. Pull from the neighbour ahead.
            if (ahead != null && MinecartOverhaulConfig.LOGISTICS_PULL_OUTPUT.get()) {
                pull(h, ahead);
            }
        }

        // 7. Next attempt, moved or not.
        h.setLogisticsNextTick(now + MinecartOverhaulConfig.LOGISTICS_INTERVAL.get());
    }

    /** A neighbour is valid only when alive, ticking, on this level and mutually linked to {@code self}. */
    @Nullable
    static AbstractMinecart validNeighbour(AbstractMinecart self, ServerLevel sl, @Nullable UUID id,
                                           boolean front) {
        if (id == null) return null;
        lookups++;
        AbstractMinecart n = TrainManager.resolve(sl, id);
        if (n == null || n == self || !n.isAlive() || n.isRemoved() || CrashHandler.isDoomed(n)) return null;
        if (n.level() != sl) return null;
        UUID back = front ? TrainManager.getBackLink(n) : TrainManager.getFrontLink(n);
        if (!self.getUUID().equals(back)) return null;
        if (!sl.isPositionEntityTicking(n.blockPosition())) return null;
        return n;
    }

    /** Gives one item to the cart BEHIND the hopper: first slot (from the cursor) that the cart takes. */
    private static void push(OOHopperMinecart h, AbstractMinecart behind, boolean behindIsFront, long now) {
        int size = h.getContainerSize();
        int cursor = h.getPushCursor();
        for (int k = 0; k < size; k++) {
            int slot = (cursor + k) % size;
            ItemStack stack = h.getItem(slot);
            if (stack.isEmpty()) continue;

            Cls cls = CartEndpoints.classify(stack, h.level());
            if (cls == Cls.IGNITER) {
                if (!(behind instanceof OOTNTMinecart tnt) || tnt.isPrimed()) {
                    cls = Cls.PLAIN; // no unprimed TNT cart behind us: just an item
                } else {
                    if (TntIgnition.tryPrime(h, slot, tnt, now)) {
                        h.setPushCursor((slot + 1) % size);
                        moves++;
                        return;
                    }
                    continue; // waits in the hopper through the grace
                }
            }

            if (!CartEndpoints.accepts(h, behind, behindIsFront, stack, cls)) continue;
            if (CartEndpoints.move(h, slot, stack, behind, cls)) {
                h.setPushCursor((slot + 1) % size);
                moves++;
                return;
            }
        }
    }

    /**
     * The cart AHEAD gives one item into the hopper: furnace output (DOWN face) from a furnace cart, else one raw
     * item from a cargo cart's hold. Never from a chest or another hopper.
     */
    private static void pull(OOHopperMinecart h, AbstractMinecart ahead) {
        if (ahead instanceof OOFurnaceMinecart f) {
            for (int slot : f.getSlotsForFace(Direction.DOWN)) {
                ItemStack st = f.getItem(slot);
                if (st.isEmpty() || !f.canTakeItemThroughFace(slot, st, Direction.DOWN)) continue;
                if (!CartEndpoints.hasContainerRoom(h, st)) return; // hopper full: pull nothing
                net.minecraft.world.item.Item pulled = st.getItem(); // st may be emptied by the split
                if (CartEndpoints.move(f, slot, st, h, Cls.PLAIN)) {
                    moves++;
                    h.setLastPulled(f.getUUID(), pulled);
                }
                return;
            }
            return;
        }
        if (ahead instanceof OORideableMinecart rc) pullCargo(h, rc);
    }

    /** A cargo cart ahead of the hopper gives one raw item per attempt. */
    private static void pullCargo(OOHopperMinecart h, OORideableMinecart rc) {
        if (!CargoRules.enabled() || !MinecartOverhaulConfig.CARGO_HOPPER_PULL.get()) return;
        CargoHold hold = rc.getCargo();
        if (hold.kind() != CargoKind.SOLID || hold.item() == null || hold.amount() <= 0) return;
        ItemStack probe = new ItemStack(hold.item());
        if (!CartEndpoints.hasContainerRoom(h, probe)) return; // hopper full: pull nothing
        net.minecraft.world.item.Item pulled = hold.item();
        if (CartEndpoints.moveFromCargo(rc, h)) {
            moves++;
            h.setLastPulled(rc.getUUID(), pulled);
        }
    }
}
