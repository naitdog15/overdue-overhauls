package com.temog.notminelegacy.overdueoverhauls.minecart.entity;


import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.OOGovernorHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.MinecartTNT;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;


/**
 * OO replacement for the vanilla TNT Minecart.
 * Raises all hidden speed caps so the cart can reach 64 b/s in a train.
 * <p>
 * TNT-specific behaviour (explosion on collision, fire arrow priming,
 * activator rail priming) is inherited from {@link MinecartTNT}.
 */
public class OOTNTMinecart extends MinecartTNT implements OOGovernorHolder {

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

    public OOTNTMinecart(EntityType<? extends MinecartTNT> type, Level level) {
        super(type, level);
    }

    @Override
    protected Item getDropItem() {
        return Items.TNT_MINECART;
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
