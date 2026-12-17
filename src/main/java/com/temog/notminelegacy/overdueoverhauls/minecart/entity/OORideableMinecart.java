package com.temog.notminelegacy.overdueoverhauls.minecart.entity;


import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoGeometry;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoHold;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoInteraction;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoKind;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoRules;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoSpill;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoTick;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.OOGovernorHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Minecart;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;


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
 * <p>
 * <b>Cargo hold:</b> every OO rideable cart is open-topped and carries a {@link CargoHold} (raw ores or one
 * cauldron-style fluid). It is deliberately NOT a {@code Container} and exposes no capability, so block hoppers
 * cannot drain it, {@code CartMass} cannot count it twice and no container drop path fires. The hold is saved
 * under {@code OOCargo} and mirrored to clients through three synced values.
 */
public class OORideableMinecart extends Minecart implements OOGovernorHolder {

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

    // ── Cargo hold ─────────────────────────────────────────────────────

    /** Synced hold: kind ordinal, amount (items or levels) and carried item id (empty when none). */
    private static final EntityDataAccessor<Byte> DATA_CARGO_KIND =
            SynchedEntityData.defineId(OORideableMinecart.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<Byte> DATA_CARGO_AMOUNT =
            SynchedEntityData.defineId(OORideableMinecart.class, EntityDataSerializers.BYTE);
    private static final EntityDataAccessor<String> DATA_CARGO_ITEM =
            SynchedEntityData.defineId(OORideableMinecart.class, EntityDataSerializers.STRING);

    /** Server: the real hold. Client: a mirror of the synced values, so both sides decide alike. */
    private final CargoHold cargo = new CargoHold();

    /** The hold. Contents are kept even when {@code cargo.enabled} is off; every consumer checks the switch. */
    public CargoHold getCargo() {
        return cargo;
    }

    /** Server: call after every change to the hold. Writes the synced values only when they differ. */
    public void cargoChanged() {
        if (this.level().isClientSide) return;
        byte kind = cargo.syncedKind();
        byte amount = cargo.syncedAmount();
        String item = cargo.syncedItem();
        if (this.entityData.get(DATA_CARGO_KIND) != kind) this.entityData.set(DATA_CARGO_KIND, kind);
        if (this.entityData.get(DATA_CARGO_AMOUNT) != amount) this.entityData.set(DATA_CARGO_AMOUNT, amount);
        if (!this.entityData.get(DATA_CARGO_ITEM).equals(item)) this.entityData.set(DATA_CARGO_ITEM, item);
    }

    /** Detector rail gauge for this cart: 0 when cargo or the gauge is switched off or the cart is empty. */
    public int comparatorSignal() {
        if (!CargoRules.enabled() || !MinecartOverhaulConfig.CARGO_COMPARATOR.get()) return 0;
        return cargo.comparatorSignal();
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_CARGO_KIND, (byte) 0);
        this.entityData.define(DATA_CARGO_AMOUNT, (byte) 0);
        this.entityData.define(DATA_CARGO_ITEM, "");
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (this.level().isClientSide
                && (DATA_CARGO_KIND.equals(key) || DATA_CARGO_AMOUNT.equals(key) || DATA_CARGO_ITEM.equals(key))) {
            cargo.copyFrom(readSyncedCargo());
        }
    }

    /** The hold as the synced values describe it (what a client mirror holds). */
    public CargoHold readSyncedCargo() {
        return CargoHold.fromSynced(this.entityData.get(DATA_CARGO_KIND),
                this.entityData.get(DATA_CARGO_AMOUNT), this.entityData.get(DATA_CARGO_ITEM));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (!cargo.isEmpty()) tag.put("OOCargo", cargo.save());
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        // A missing or unreadable key loads as empty, so old saves and replaced vanilla carts come out empty.
        cargo.copyFrom(CargoHold.load(tag.contains("OOCargo", Tag.TAG_COMPOUND) ? tag.getCompound("OOCargo") : null));
        cargoChanged();
    }

    /** Set by {@link CargoSpill#release} before anything is spawned, so a re-entrant destroy cannot drop twice. */
    private boolean cargoReleased;

    public boolean isCargoReleased() {
        return cargoReleased;
    }

    public void markCargoReleased() {
        this.cargoReleased = true;
    }

    // Pending dripstone drip (transient: never saved, never synced). One at a time per cart, like the single
    // scheduled tick a cauldron holds; applied by CargoDripstone#tickPending once its vanilla delay is up.
    private CargoKind pendingDripKind = CargoKind.NONE;
    private BlockPos pendingDripTip;
    private long pendingDripAt;

    public boolean hasPendingDrip() {
        return pendingDripKind != CargoKind.NONE;
    }

    /** Queues a drip when none is pending; returns whether it was queued. */
    public boolean queueDrip(CargoKind kind, BlockPos tip, long applyAtGameTime) {
        if (hasPendingDrip() || !kind.isFluid()) return false;
        this.pendingDripKind = kind;
        this.pendingDripTip = tip.immutable();
        this.pendingDripAt = applyAtGameTime;
        return true;
    }

    public CargoKind pendingDripKind() {
        return pendingDripKind;
    }

    public BlockPos pendingDripTip() {
        return pendingDripTip;
    }

    public long pendingDripAt() {
        return pendingDripAt;
    }

    public void clearPendingDrip() {
        this.pendingDripKind = CargoKind.NONE;
        this.pendingDripTip = null;
        this.pendingDripAt = 0L;
    }

    /** A destroyed cart (crash, explosion, creative or named break) hands its cargo back before it goes. */
    @Override
    public void destroy(DamageSource source) {
        CargoSpill.release(this);
        super.destroy(source);
    }

    /** A heap standing above the cart's model (solid render states 3 and 4) grows the culling box upward so it is not cut at the screen edge. */
    @Override
    public AABB getBoundingBoxForCulling() {
        AABB box = super.getBoundingBoxForCulling();
        if (cargo.kind() != CargoKind.SOLID || !CargoRules.enabled()) return box;
        double grow = CargoGeometry.cullingGrowBlocks(cargo.renderState());
        return grow > 0.0 ? box.expandTowards(0.0, grow, 0.0) : box;
    }

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide && this.isAlive() && !this.isRemoved()) {
            CargoTick.tick(this);
        }
    }

    /** Cargo first (empty-hand take), so a ridden or loaded cart can still be serviced; otherwise vanilla (mount). */
    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        InteractionResult result = CargoInteraction.interact(this, player, hand);
        return result != null ? result : super.interact(player, hand);
    }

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
        return this.isInWater() ? OOMinecartUtil.WATER_BPT : OOMinecartUtil.MAX_BPT;
    }

    /**
     * Overrides Forge's on-rail speed cap. Vanilla returns
     * {@code Math.min(railMaxSpeed=0.4, cartCap=1.2)} → 0.4 bpt.
     * We return 3.2 bpt (64 b/s).
     */
    @Override
    public double getMaxSpeedWithRail() {
        return this.isInWater() ? OOMinecartUtil.WATER_BPT : OOMinecartUtil.MAX_BPT;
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
                Mth.clamp(vel.x, -OOMinecartUtil.MAX_BPT, OOMinecartUtil.MAX_BPT),
                0.0,
                Mth.clamp(vel.z, -OOMinecartUtil.MAX_BPT, OOMinecartUtil.MAX_BPT)
        ));
    }

    // ── moveAlongTrack: delegates to shared OOMinecartUtil ────────────

    @Override
    protected void moveAlongTrack(BlockPos p_38156_, BlockState p_38157_) {
        OOMinecartUtil.moveAlongTrack(this, p_38156_, p_38157_, OOMinecartUtil.EXITS, OOMinecartUtil.MAX_BPT, this::applyNaturalSlowdown);
    }
}
