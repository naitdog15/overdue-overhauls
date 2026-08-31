package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.google.common.collect.Maps;
import com.mojang.datafixers.util.Pair;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;

import java.util.Map;

/**
 * Custom rideable minecart entity that replaces vanilla {@link Minecart}.
 * <p>
 * Extends {@code Minecart} so passenger riding, drop item, and activation
 * rail behaviour are all inherited. Overrides the Forge speed pipeline
 * methods directly (Java polymorphism — guaranteed to work, unlike Mixins
 * on Forge binary-patched methods).
 * <p>
 * <b>Speed pipeline changes:</b>
 * <ol>
 *   <li>{@link #getMaxSpeed()} — 3.2 bpt (64 b/s) ceiling instead of 0.4</li>
 *   <li>{@link #getMaxSpeedWithRail()} — 3.2 bpt, bypasses rail-type cap</li>
 *   <li>{@link #moveMinecartOnRail(BlockPos)} — no 0.75× rider penalty,
 *       clamp at 3.2 bpt</li>
 *   <li>{@link #moveAlongTrack(BlockPos, BlockState)} — delegates to
 *       {@link OOMinecartUtil#moveAlongTrack} with the 2.0 bpt
 *       direction-alignment cap raised to 3.2 bpt</li>
 * </ol>
 * The result: physical on-rail movement scales linearly from 0 to 64 b/s
 * with no hidden caps or rider penalties.
 */
public class OORideableMinecart extends Minecart {

    /** Absolute physical speed ceiling in b/s. */
    private static final double ABSOLUTE_MAX_BPS = 64.0;

    /** 64 b/s expressed as blocks-per-tick. */
    private static final double MAX_BPT = ABSOLUTE_MAX_BPS / 20.0;

    // ── Rail-shape exit vectors (shared via OOMinecartUtil) ────────────

    private static final Map<RailShape, Pair<Vec3i, Vec3i>> EXITS =
            Util.make(Maps.newEnumMap(RailShape.class), OOMinecartUtil::populateExits);

    // ── Constructors ───────────────────────────────────────────────────

    public OORideableMinecart(EntityType<?> type, Level level) {
        super(type, level);
    }

    public OORideableMinecart(Level level, double x, double y, double z) {
        super(level, x, y, z);
    }

    // ── Drop item: regular minecart ────────────────────────────────────

    @Override
    protected Item getDropItem() {
        return Items.MINECART;
    }

    @Override
    public AbstractMinecart.Type getMinecartType() {
        return AbstractMinecart.Type.RIDEABLE;
    }

    // ── Speed overrides ────────────────────────────────────────────────

    @Override
    protected double getMaxSpeed() {
        return this.isInWater() ? 0.2 : MAX_BPT;
    }

    /**
     * Overrides Forge's on-rail speed cap. Vanilla returns
     * {@code Math.min(railMaxSpeed=0.4, cartCap=1.2)} → 0.4 bpt.
     * We return 3.2 bpt (64 b/s).
     */
    @Override
    public double getMaxSpeedWithRail() {
        return this.isInWater() ? 0.2 : MAX_BPT;
    }

    /**
     * Overrides Forge's physical on-rail movement. Vanilla applies a
     * {@code 0.75×} rider penalty and clamps to {@code getMaxSpeedWithRail}
     * (0.4 bpt). We remove the rider penalty and clamp at 3.2 bpt.
     */
    @Override
    public void moveMinecartOnRail(BlockPos pos) {
        Vec3 vel = this.getDeltaMovement();
        this.move(MoverType.SELF, new Vec3(
                Mth.clamp(vel.x, -MAX_BPT, MAX_BPT),
                0.0,
                Mth.clamp(vel.z, -MAX_BPT, MAX_BPT)
        ));
    }

    // ── moveAlongTrack: delegates to shared OOMinecartUtil ────────────

    @Override
    protected void moveAlongTrack(BlockPos p_38156_, BlockState p_38157_) {
        OOMinecartUtil.moveAlongTrack(this, p_38156_, p_38157_, EXITS, MAX_BPT, this::applyNaturalSlowdown);
    }
}
