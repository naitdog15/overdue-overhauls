package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.google.common.collect.Maps;
import com.mojang.datafixers.util.Pair;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.MinecartTNT;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;

import java.util.Map;

/**
 * OO replacement for the vanilla TNT Minecart.
 * Raises all hidden speed caps so the cart can reach 64 b/s in a train.
 * <p>
 * TNT-specific behaviour (explosion on collision, fire arrow priming,
 * activator rail priming) is inherited from {@link MinecartTNT}.
 */
public class OOTNTMinecart extends MinecartTNT {

    private static final double MAX_BPT = 64.0 / 20.0;

    private static final Map<RailShape, Pair<Vec3i, Vec3i>> EXITS =
            Util.make(Maps.newEnumMap(RailShape.class), OOMinecartUtil::populateExits);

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
        return this.isInWater() ? 0.2 : MAX_BPT;
    }

    @Override
    public double getMaxSpeedWithRail() {
        return this.isInWater() ? 0.2 : MAX_BPT;
    }

    @Override
    public void moveMinecartOnRail(BlockPos pos) {
        Vec3 vel = this.getDeltaMovement();
        this.move(MoverType.SELF, new Vec3(
                Mth.clamp(vel.x, -MAX_BPT, MAX_BPT),
                0.0,
                Mth.clamp(vel.z, -MAX_BPT, MAX_BPT)));
    }

    @Override
    protected void moveAlongTrack(BlockPos pos, BlockState state) {
        OOMinecartUtil.moveAlongTrack(this, pos, state, EXITS, MAX_BPT, this::applyNaturalSlowdown);
    }
}
