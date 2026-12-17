package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.mojang.datafixers.util.Pair;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.GravityCoordinator;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Shared speed-uncapped {@code moveAlongTrack} implementation
 * and the EXITS map used by all OO minecart replacement entities.
 * <p>
 * This is a direct copy of vanilla's {@code AbstractMinecart.moveAlongTrack}
 * with the {@code Math.min(2.0D, ...)} direction-alignment cap raised to
 * the provided {@code maxBpt} value.  Vanilla player-push is removed —
 * direction changes are handled by the OO cruise system.
 */
public final class OOMinecartUtil {

    /** Max blocks-per-tick on rails (64 b/s), shared by the OO carts. */
    public static final double MAX_BPT = 64.0 / 20.0;

    /** Max blocks-per-tick while in water. */
    public static final double WATER_BPT = 0.2;

    /** Shared rail-shape exit-vector map. */
    public static final Map<RailShape, Pair<Vec3i, Vec3i>> EXITS = buildExits();

    private OOMinecartUtil() {}

    private static Map<RailShape, Pair<Vec3i, Vec3i>> buildExits() {
        Map<RailShape, Pair<Vec3i, Vec3i>> m = new EnumMap<>(RailShape.class);
        populateExits(m);
        return Collections.unmodifiableMap(m);
    }

    /** Populates the rail-shape exit-vector map (same as vanilla's private EXITS). */
    public static void populateExits(Map<RailShape, Pair<Vec3i, Vec3i>> m) {
        Vec3i W  = Direction.WEST.getNormal();
        Vec3i E  = Direction.EAST.getNormal();
        Vec3i N  = Direction.NORTH.getNormal();
        Vec3i S  = Direction.SOUTH.getNormal();
        Vec3i Wd = W.below();
        Vec3i Ed = E.below();
        Vec3i Nd = N.below();
        Vec3i Sd = S.below();
        m.put(RailShape.NORTH_SOUTH,     Pair.of(N,  S));
        m.put(RailShape.EAST_WEST,       Pair.of(W,  E));
        m.put(RailShape.ASCENDING_EAST,  Pair.of(Wd, E));
        m.put(RailShape.ASCENDING_WEST,  Pair.of(W,  Ed));
        m.put(RailShape.ASCENDING_NORTH, Pair.of(N,  Sd));
        m.put(RailShape.ASCENDING_SOUTH, Pair.of(Nd, S));
        m.put(RailShape.SOUTH_EAST,      Pair.of(S,  E));
        m.put(RailShape.SOUTH_WEST,      Pair.of(S,  W));
        m.put(RailShape.NORTH_WEST,      Pair.of(N,  W));
        m.put(RailShape.NORTH_EAST,      Pair.of(N,  E));
    }

    /**
     * Speed-uncapped {@code moveAlongTrack} implementation.
     * Call this from each OO entity's override.
     *
     * @param cart              the minecart entity (must have already called resetFallDistance)
     * @param p_pos             the rail block position
     * @param p_state           the rail block state
     * @param exits             the EXITS map for this entity
     * @param maxBpt            the maximum blocks-per-tick speed cap
     * @param applySlowdown     callback to invoke {@code applyNaturalSlowdown()} (protected)
     */
    public static void moveAlongTrack(AbstractMinecart cart, BlockPos p_pos,
                                       BlockState p_state,
                                       Map<RailShape, Pair<Vec3i, Vec3i>> exits,
                                       double maxBpt,
                                       Runnable applySlowdown) {
        if (TrainManager.isRailDetached(cart)) {
            // Retain inertia/gravity after departure; a rail in this column cannot reattach the cart.
            cart.move(net.minecraft.world.entity.MoverType.SELF, cart.getDeltaMovement());
            cart.setDeltaMovement(cart.getDeltaMovement().scale(cart.onGround() ? 0.5 : 0.95));
            return;
        }
        if (RailWalker.move(cart, p_pos, maxBpt, applySlowdown)) return;
        cart.resetFallDistance();
        double d0 = cart.getX();
        double d1 = cart.getY();
        double d2 = cart.getZ();
        Vec3 vec3 = cart.getPos(d0, d1, d2);
        d1 = (double) p_pos.getY();
        boolean flag  = false;
        boolean flag1 = false;
        BaseRailBlock baserailblock = (BaseRailBlock) p_state.getBlock();
        if (baserailblock instanceof PoweredRailBlock prb && !prb.isActivatorRail()) {
            flag  = p_state.getValue(PoweredRailBlock.POWERED);
            flag1 = !flag;
        }

        // OO: vanilla getSlopeAdjustment() removed — GravityCoordinator is
        // the sole slope authority (applied in TrainManager step B1e).

        RailShape railshape = baserailblock.getRailDirection(p_state, cart.level(), p_pos, cart);
        if (railshape == RailShape.ASCENDING_EAST || railshape == RailShape.ASCENDING_WEST
                || railshape == RailShape.ASCENDING_NORTH || railshape == RailShape.ASCENDING_SOUTH) {
            ++d1;
        }

        Vec3 vec31 = cart.getDeltaMovement();
        Pair<Vec3i, Vec3i> pair = exits.get(railshape);
        Vec3i vec3i  = pair.getFirst();
        Vec3i vec3i1 = pair.getSecond();
        double d4 = (double) (vec3i1.getX() - vec3i.getX());
        double d5 = (double) (vec3i1.getZ() - vec3i.getZ());
        double d6 = Math.sqrt(d4 * d4 + d5 * d5);
        double d7 = vec31.x * d4 + vec31.z * d5;
        if (d7 < 0.0) { d4 = -d4; d5 = -d5; }

        //  *** THE FIX: 2.0 → maxBpt ***
        double d8 = Math.min(maxBpt, vec31.horizontalDistance());
        vec31 = new Vec3(d8 * d4 / d6, vec31.y, d8 * d5 / d6);
        cart.setDeltaMovement(vec31);

        if (flag1 && cart.shouldDoRailFunctions()) {
            double d22 = cart.getDeltaMovement().horizontalDistance();
            if (d22 < 0.03) {
                cart.setDeltaMovement(Vec3.ZERO);
            } else {
                cart.setDeltaMovement(cart.getDeltaMovement().multiply(0.5, 0, 0.5));
            }
        }

        double d23 = (double) p_pos.getX() + 0.5 + (double) vec3i.getX() * 0.5;
        double d10 = (double) p_pos.getZ() + 0.5 + (double) vec3i.getZ() * 0.5;
        double d12 = (double) p_pos.getX() + 0.5 + (double) vec3i1.getX() * 0.5;
        double d13 = (double) p_pos.getZ() + 0.5 + (double) vec3i1.getZ() * 0.5;
        d4 = d12 - d23;
        d5 = d13 - d10;
        double d14;
        if (d4 == 0.0) {
            d14 = d2 - (double) p_pos.getZ();
        } else if (d5 == 0.0) {
            d14 = d0 - (double) p_pos.getX();
        } else {
            double d15 = d0 - d23;
            double d16 = d2 - d10;
            d14 = (d15 * d4 + d16 * d5) * 2.0;
        }

        d0 = d23 + d4 * d14;
        d2 = d10 + d5 * d14;
        cart.setPos(d0, d1, d2);
        cart.moveMinecartOnRail(p_pos);

        if (vec3i.getY() != 0
                && Mth.floor(cart.getX()) - p_pos.getX() == vec3i.getX()
                && Mth.floor(cart.getZ()) - p_pos.getZ() == vec3i.getZ()) {
            cart.setPos(cart.getX(), cart.getY() + (double) vec3i.getY(), cart.getZ());
        } else if (vec3i1.getY() != 0
                && Mth.floor(cart.getX()) - p_pos.getX() == vec3i1.getX()
                && Mth.floor(cart.getZ()) - p_pos.getZ() == vec3i1.getZ()) {
            cart.setPos(cart.getX(), cart.getY() + (double) vec3i1.getY(), cart.getZ());
        }

        applySlowdown.run();

        Vec3 vec33 = cart.getPos(cart.getX(), cart.getY(), cart.getZ());
        if (vec33 != null && vec3 != null) {
            double d17 = (vec3.y - vec33.y) * 0.05;
            Vec3 vec34 = cart.getDeltaMovement();
            double d18 = vec34.horizontalDistance();
            if (d18 > 0.0) {
                if (TrainManager.hasFrontLink(cart) || TrainManager.hasBackLink(cart)) {
                    GravityCoordinator.recordHeightEnergy(cart, d17);
                } else {
                    cart.setDeltaMovement(vec34.multiply((d18 + d17) / d18, 1.0, (d18 + d17) / d18));
                }
            }
            cart.setPos(cart.getX(), vec33.y, cart.getZ());
        }

        int j = Mth.floor(cart.getX());
        int i = Mth.floor(cart.getZ());
        if (j != p_pos.getX() || i != p_pos.getZ()) {
            Vec3 vec35 = cart.getDeltaMovement();
            double d26 = vec35.horizontalDistance();
            // Legacy fallback also preserves magnitude at diagonal block crossings.
            double axisX = Integer.signum(j - p_pos.getX());
            double axisZ = Integer.signum(i - p_pos.getZ());
            double length = Math.sqrt(axisX * axisX + axisZ * axisZ);
            cart.setDeltaMovement(d26 * axisX / length, vec35.y, d26 * axisZ / length);
        }

        if (cart.shouldDoRailFunctions()) {
            baserailblock.onMinecartPass(p_state, cart.level(), p_pos, cart);
        }

        // OO: vanilla powered-rail +0.06 nudge removed — TrainManager.
        // applyPoweredRailBoost() is the sole powered-rail authority.
        // Only the redstone-conductor ±0.02 kick for stationary carts survives.
        if (flag && cart.shouldDoRailFunctions()) {
            double d27 = cart.getDeltaMovement().horizontalDistance();
            if (d27 <= 0.01) {
                Vec3 vec37 = cart.getDeltaMovement();
                double d20 = vec37.x;
                double d21 = vec37.z;
                if (railshape == RailShape.EAST_WEST) {
                    if (isRedstoneConductor(cart, p_pos.west()))  d20 =  0.02;
                    else if (isRedstoneConductor(cart, p_pos.east())) d20 = -0.02;
                } else if (railshape == RailShape.NORTH_SOUTH) {
                    if (isRedstoneConductor(cart, p_pos.north())) d21 =  0.02;
                    else if (isRedstoneConductor(cart, p_pos.south())) d21 = -0.02;
                } else {
                    return;
                }
                cart.setDeltaMovement(d20, vec37.y, d21);
            }
        }
    }

    /**
     * Stacks that must not be swallowed by the non-GUI fuel paths (hand
     * interact, dropped-item pickup, automation): damageable tools, enchanted or renamed items.
     */
    public static boolean isGuiOnlyFuelStack(ItemStack stack) {
        return stack.isDamageableItem() || stack.isEnchanted() || stack.hasCustomHoverName();
    }

    /** Tells every player riding any cart of {@code cart}'s train that the engine ran dry. */
    public static void notifyTrainOutOfFuel(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return;
        Component msg = Component.translatable("message.overdueoverhauls.minecart.engine_out_of_fuel");
        for (AbstractMinecart c : TrainManager.getTrainCarts(cart)) {
            for (Entity rider : c.getPassengers()) {
                if (rider instanceof ServerPlayer sp) sp.displayClientMessage(msg, true);
            }
        }
    }

    private static boolean isRedstoneConductor(AbstractMinecart cart, BlockPos pos) {
        return cart.level().getBlockState(pos).isRedstoneConductor(cart.level(), pos);
    }
}
