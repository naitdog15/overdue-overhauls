package com.temog.notminelegacy.overdueoverhauls.minecart.entity;


import com.temog.notminelegacy.overdueoverhauls.minecart.logistics.TrainLogistics;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.OOGovernorHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.MinecartHopper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.UUID;


/**
 * OO replacement for the vanilla Hopper Minecart.
 * Raises all hidden speed caps so the cart can reach 64 b/s in a train.
 */
public class OOHopperMinecart extends MinecartHopper implements OOGovernorHolder {

    /** Motion-governor state, held on the instance (transient: not saved, not synced). */
    private MotionGovernorFinalizer.GovernorState ooGovernorState;

    @Override
    public MotionGovernorFinalizer.GovernorState oo$getGovernorState() {
        return ooGovernorState;
    }

    @Override
    public void oo$setGovernorState(MotionGovernorFinalizer.GovernorState state) {
        this.ooGovernorState = state;
    }

    // ── Train logistics state (transient: not saved, not synced; logic lives in TrainLogistics) ──

    private long logisticsNextTick;
    private int pushCursor;
    @Nullable private UUID graceFront;
    @Nullable private UUID graceBack;
    private long neighboursStableSince;
    private long lastAttemptTick;
    @Nullable private UUID lastReceivedFrom;
    @Nullable private Item lastReceivedItem;
    /** True when the last hopper-to-hopper item came from the cart behind (relative to travel). */
    private boolean lastReceivedFromBehind;
    @Nullable private UUID lastPulledFrom;
    @Nullable private Item lastPulledItem;

    /** Last non-zero horizontal travel direction and when it last reversed (direction hysteresis). */
    private double travelX, travelZ;
    private long travelStableSince;

    public double getTravelX() { return travelX; }
    public double getTravelZ() { return travelZ; }
    public long getTravelStableSince() { return travelStableSince; }
    public void setTravel(double x, double z) { this.travelX = x; this.travelZ = z; }
    public void setTravelStableSince(long tick) { this.travelStableSince = tick; }

    public long getLogisticsNextTick() { return logisticsNextTick; }
    public void setLogisticsNextTick(long tick) { this.logisticsNextTick = tick; }

    public int getPushCursor() { return pushCursor; }
    public void setPushCursor(int cursor) { this.pushCursor = cursor; }

    @Nullable public UUID getGraceFront() { return graceFront; }
    @Nullable public UUID getGraceBack() { return graceBack; }
    public void setGrace(@Nullable UUID front, @Nullable UUID back) {
        this.graceFront = front;
        this.graceBack = back;
    }

    public long getNeighboursStableSince() { return neighboursStableSince; }
    public void setNeighboursStableSince(long tick) { this.neighboursStableSince = tick; }

    public long getLastAttemptTick() { return lastAttemptTick; }
    public void setLastAttemptTick(long tick) { this.lastAttemptTick = tick; }

    @Nullable public UUID getLastReceivedFrom() { return lastReceivedFrom; }
    @Nullable public Item getLastReceivedItem() { return lastReceivedItem; }
    public boolean isLastReceivedFromBehind() { return lastReceivedFromBehind; }
    public void setLastReceived(@Nullable UUID from, @Nullable Item item, boolean fromBehind) {
        this.lastReceivedFrom = from;
        this.lastReceivedItem = item;
        this.lastReceivedFromBehind = fromBehind;
    }

    /** What this hopper last pulled out of a furnace cart (never pushed straight back into it). */
    @Nullable public UUID getLastPulledFrom() { return lastPulledFrom; }
    @Nullable public Item getLastPulledItem() { return lastPulledItem; }
    public void setLastPulled(@Nullable UUID from, @Nullable Item item) {
        this.lastPulledFrom = from;
        this.lastPulledItem = item;
    }

    public OOHopperMinecart(EntityType<? extends MinecartHopper> type, Level level) {
        super(type, level);
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide() && this.isAlive() && !this.isRemoved()) {
            TrainLogistics.tickHopper(this);
        }
    }

    @Override
    protected Item getDropItem() {
        return Items.HOPPER_MINECART;
    }

    // ── Speed overrides ────────────────────────────────────────────────

    @Override
    protected double getMaxSpeed() {
        return this.isInWater() ? OOMinecartUtil.WATER_BPT : OOMinecartUtil.MAX_BPT;
    }

    @Override
    public double getMaxSpeedWithRail() {
        return this.isInWater() ? OOMinecartUtil.WATER_BPT : OOMinecartUtil.MAX_BPT;
    }

    @Override
    public void moveMinecartOnRail(BlockPos pos) {
        Vec3 vel = this.getDeltaMovement();
        this.move(MoverType.SELF, new Vec3(
                Mth.clamp(vel.x, -OOMinecartUtil.MAX_BPT, OOMinecartUtil.MAX_BPT),
                0.0,
                Mth.clamp(vel.z, -OOMinecartUtil.MAX_BPT, OOMinecartUtil.MAX_BPT)));
    }

    @Override
    protected void moveAlongTrack(BlockPos pos, BlockState state) {
        OOMinecartUtil.moveAlongTrack(this, pos, state, OOMinecartUtil.EXITS, OOMinecartUtil.MAX_BPT, this::applyNaturalSlowdown);
    }
}
