package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.OOGovernorHolder;
import com.google.common.collect.Maps;
import com.mojang.datafixers.util.Pair;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionLockable;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TensionFeedback;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Blast Furnace Minecart — acts as a locomotive engine for trains.
 * <p>
 * <b>Fuel system:</b>
 * <ul>
 *   <li>Engine speed follows fuel <b>quality</b>: the highest-quality fuel (burn
 *       time) added since the engine was last empty sets the cruise target, as
 *       {@code BASE_ENGINE_BPS + burnTime / BURN_SCALE_DIVISOR} (clipped by the
 *       configured engine power speed and max speed).</li>
 *   <li>Fuel does <b>not</b> stack speed. More fuel of the same or a lower
 *       quality only extends the burn duration; a higher-quality fuel raises
 *       the speed. The speed holds until the engine runs completely dry.</li>
 *   <li>Each item adds {@code burnTime * BURN_TIME_SCALE} ticks of burn
 *       ({@link ForgeHooks#getBurnTime} gives the vanilla burn time). The burn
 *       timer drains by the configured amount per tick, and pauses while the
 *       cart is walled in, held on an unpowered rail or braked by a rider
 *       (unless the burn-while-stopped option is on).</li>
 *   <li>When the burn timer reaches 0 the engine dies and the speed is lost
 *       until it is re-fueled.</li>
 *   <li>Fuel can be added by: right-click, hopper, dropper, or throwing
 *       {@link ItemEntity}s onto the cart. Tools, enchanted and renamed items
 *       are ignored by the hand and pickup paths.</li>
 * </ul>
 * <p>
 * Implements {@link WorldlyContainer} + Forge {@code ITEM_HANDLER} capability
 * so hoppers and automation work automatically.
 */
public class BlastFurnaceMinecartEntity extends AbstractMinecart implements WorldlyContainer, DirectionLockable, OOGovernorHolder {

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

    // ─── Synched data ─────────────────────────────────────────────────

    /** Remaining burn ticks — synched for the client HUD fuel bar. */
    private static final EntityDataAccessor<Integer> DATA_FUEL =
            SynchedEntityData.defineId(BlastFurnaceMinecartEntity.class, EntityDataSerializers.INT);

    /** Maximum burn ticks for the current fuel batch — for HUD proportion. */
    private static final EntityDataAccessor<Integer> DATA_MAX_FUEL =
            SynchedEntityData.defineId(BlastFurnaceMinecartEntity.class, EntityDataSerializers.INT);

    /** Engine cruise speed bonus in b/s, accumulated from fuel items. */
    private static final EntityDataAccessor<Float> DATA_ENGINE_SPEED =
            SynchedEntityData.defineId(BlastFurnaceMinecartEntity.class, EntityDataSerializers.FLOAT);

    /** Tension model: the engine is labouring (train solve limited by power); denser client smoke. Always false with the model off. */
    private static final EntityDataAccessor<Boolean> DATA_LABOUR =
            SynchedEntityData.defineId(BlastFurnaceMinecartEntity.class, EntityDataSerializers.BOOLEAN);

    /** Visual facing direction (synced to client for display block FACING). */
    private static final EntityDataAccessor<Integer> DATA_FACING =
            SynchedEntityData.defineId(BlastFurnaceMinecartEntity.class, EntityDataSerializers.INT);

    /**
     * Base engine speed in blocks/sec: what the weakest fuel gives. Better fuel
     * adds {@code burnTime / BURN_SCALE_DIVISOR} on top, and only the highest
     * quality fuel counts (no stacking). Nominal defaults (config can clip them):
     * <ul>
     *   <li>Sticks     (100 burn)   → 4.1 b/s</li>
     *   <li>Planks     (300 burn)   → 4.4 b/s</li>
     *   <li>Coal       (1600 burn)  → 6.3 b/s</li>
     *   <li>Blaze rod  (2400 burn)  → 7.4 b/s</li>
     *   <li>Coal block (16000 burn) → 26.9 b/s</li>
     *   <li>Lava bucket(20000 burn) → about 32.6, clipped to 32 by enginePowerSpeed</li>
     * </ul>
     */
    public static final float BASE_ENGINE_BPS = 4.0f;
    /** Burn-time → bonus-speed divisor: bonus b/s = burnTime / 700 (coal 1600 → +2.3).
     *  The highest quality fuel wins; bonuses never add up across items. */
    private static final float BURN_SCALE_DIVISOR = 700.0f;

    /**
     * Scales vanilla burn times into engine burn ticks (this only sets how long
     * a fuel lasts, not how fast the engine runs).
     * Coal (1600 vanilla ticks) × 0.15 = 240 engine ticks = 12 sec.
     * Planks (300) → 45 ticks, sticks (100) → 15 ticks,
     * coal block (16000) → 2400 ticks, lava bucket (20000) → 3000 ticks.
     */
    public static final float BURN_TIME_SCALE = 0.15f;

    /** Direction of push, maintained while fueled. */
    private double xPush;
    private double zPush;

    /** When true, the registered travel direction is locked by wrench and
     *  will not be updated from motion.  Reset on cart destruction. */
    private boolean directionLocked;

    @Override
    public boolean isDirectionLocked() {
        return directionLocked;
    }

    @Override
    public void setDirectionLocked(boolean locked) {
        this.directionLocked = locked;
    }

    /** Max blocks-per-tick on rails (64 b/s), same as the other OO carts. */
    private static final double MAX_BPT = 64.0 / 20.0;

    private static final Map<RailShape, Pair<Vec3i, Vec3i>> EXITS =
            Util.make(Maps.newEnumMap(RailShape.class), OOMinecartUtil::populateExits);

    /** At or above this many ticks the engine refuses further fuel (one item of overshoot is allowed below it). */
    private static final int FUEL_CAP = 32000;

    /** Auto-fuel (train logistics) only tops the engine up while its fuel is below this (~4 min of burn). */
    private static final int AUTO_FUEL_TOPUP = 4800;

    /** Dropped-item filter for fuel pickup: alive, non-empty, past pickup delay, burnable, not a tool / enchanted / renamed item. */
    private static final Predicate<ItemEntity> FUEL_ITEM_FILTER = ie ->
            ie.isAlive() && !ie.getItem().isEmpty() && !ie.hasPickUpDelay()
                    && !OOMinecartUtil.isGuiOnlyFuelStack(ie.getItem())
                    && ForgeHooks.getBurnTime(ie.getItem(), RecipeType.SMELTING) > 0;

    /** Authoritative remaining burn ticks (server). DATA_FUEL mirrors it for clients. */
    private int fuelTicks;
    /** Last value pushed to DATA_FUEL and the tick it was pushed. */
    private int lastPushedFuel;
    private int lastFuelPushTick;

    /** Last cruise value this engine wrote into persistent data (saved to NBT as "EngineCruise"). 0 = none. */
    private float lastCruiseWritten;

    /** Single-slot automation handler: each insert consumes one burnable item. */
    private final IItemHandler fuelHandler = new FuelItemHandler();

    /** Forge capability handlers per face, in {@link Direction} enum order. */
    private LazyOptional<IItemHandler>[] itemHandlers = createHandlers();

    @SuppressWarnings("unchecked")
    private LazyOptional<IItemHandler>[] createHandlers() {
        Direction[] dirs = Direction.values();
        LazyOptional<IItemHandler>[] arr = new LazyOptional[dirs.length];
        for (int i = 0; i < dirs.length; i++) {
            arr[i] = LazyOptional.of(() -> fuelHandler);
        }
        return arr;
    }

    // ─── Constructors ─────────────────────────────────────────────────

    public BlastFurnaceMinecartEntity(EntityType<?> type, Level level) {
        super(type, level);
    }

    public BlastFurnaceMinecartEntity(Level level, double x, double y, double z) {
        super(OOEntities.BLAST_FURNACE_MINECART.get(), level);
        this.setPos(x, y, z);
        this.xo = x;
        this.yo = y;
        this.zo = z;
    }

    // ─── Synched data setup ───────────────────────────────────────────

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_FUEL, 0);
        this.entityData.define(DATA_MAX_FUEL, 1);
        this.entityData.define(DATA_ENGINE_SPEED, 0.0f);
        this.entityData.define(DATA_FACING, Direction.SOUTH.get2DDataValue());
        this.entityData.define(DATA_LABOUR, false);
    }

    // ─── Fuel accessors ───────────────────────────────────────────────

    /** Server-accurate on the server; the synced value on the client. */
    public int getFuel() {
        return this.level().isClientSide() ? this.entityData.get(DATA_FUEL) : this.fuelTicks;
    }

    /** Sets the authoritative fuel and pushes it to clients immediately. */
    public void setFuel(int ticks) {
        this.fuelTicks = Math.max(0, ticks);
        this.pushFuel();
    }

    /** Writes the authoritative fuel into DATA_FUEL now. */
    private void pushFuel() {
        this.entityData.set(DATA_FUEL, this.fuelTicks);
        this.lastPushedFuel = this.fuelTicks;
        this.lastFuelPushTick = this.tickCount;
    }

    /**
     * Rate-limited push of the authoritative fuel: only when it moved by about
     * one HUD pixel ({@code max(1, maxFuel / 182)}) or 10 ticks have passed
     * (never more often than every 4 ticks), and immediately on zero/non-zero edges.
     */
    private void syncFuelThrottled() {
        if (this.fuelTicks == this.lastPushedFuel) return;
        boolean edge = (this.fuelTicks > 0) != (this.lastPushedFuel > 0);
        if (edge) {
            this.pushFuel();
            return;
        }
        int sincePush = this.tickCount - this.lastFuelPushTick;
        if (sincePush < 4) return;
        int threshold = Math.max(1, this.getMaxFuelDisplay() / 182);
        if (Math.abs(this.fuelTicks - this.lastPushedFuel) >= threshold || sincePush >= 10) {
            this.pushFuel();
        }
    }

    /** Server-accurate: DATA_MAX_FUEL is written immediately on the server. */
    public int getMaxFuelDisplay() {
        return Math.max(this.entityData.get(DATA_MAX_FUEL), 1);
    }

    public void setMaxFuelDisplay(int ticks) {
        this.entityData.set(DATA_MAX_FUEL, Math.max(1, ticks));
    }

    public float getEngineSpeed() {
        return this.entityData.get(DATA_ENGINE_SPEED);
    }

    public void setEngineSpeed(float bps) {
        double maxCruise = MinecartOverhaulConfig.MAX_SPEED.get();
        this.entityData.set(DATA_ENGINE_SPEED, Math.min(bps, (float) maxCruise));
    }

    public boolean isFueled() {
        return getFuel() > 0;
    }

    public Direction getVisualFacing() {
        return Direction.from2DDataValue(this.entityData.get(DATA_FACING));
    }

    public void setVisualFacing(Direction dir) {
        this.entityData.set(DATA_FACING, dir.get2DDataValue());
    }

    // ─── NBT ──────────────────────────────────────────────────────────

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.fuelTicks = Math.max(0, tag.getInt("Fuel"));
        this.pushFuel();
        this.setMaxFuelDisplay(tag.getInt("MaxFuel"));
        this.setEngineSpeed(tag.getFloat("EngineSpeed"));
        this.xPush = tag.getDouble("PushX");
        this.zPush = tag.getDouble("PushZ");
        this.directionLocked = tag.getBoolean("DirectionLocked");
        this.lastCruiseWritten = tag.getFloat("EngineCruise");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("Fuel", this.getFuel());
        tag.putInt("MaxFuel", this.getMaxFuelDisplay());
        tag.putFloat("EngineSpeed", this.getEngineSpeed());
        tag.putDouble("PushX", this.xPush);
        tag.putDouble("PushZ", this.zPush);
        tag.putBoolean("DirectionLocked", this.directionLocked);
        tag.putFloat("EngineCruise", this.lastCruiseWritten);
    }

    // ─── Type ─────────────────────────────────────────────────────────

    @Override
    public Type getMinecartType() {
        return Type.FURNACE;
    }

    @Override
    protected Item getDropItem() {
        return OOEntities.BLAST_FURNACE_MINECART_ITEM.get();
    }

    @Override
    public BlockState getDefaultDisplayBlockState() {
        BlockState state = Blocks.BLAST_FURNACE.defaultBlockState();
        if (state.hasProperty(HorizontalDirectionalBlock.FACING)) {
            state = state.setValue(HorizontalDirectionalBlock.FACING, this.getVisualFacing());
        }
        if (state.hasProperty(BlockStateProperties.LIT)) {
            state = state.setValue(BlockStateProperties.LIT, this.isFueled());
        }
        return state;
    }

    @Override
    public int getDefaultDisplayOffset() {
        return 6;
    }

    // ─── Fuel consumption: core method ────────────────────────────────

    /**
     * Try to consume ONE fuel item from a stack.
     * <p>
     * <b>Fuel-quality speed model (documented, intentional):</b> the highest
     * quality (burn time) fuel added since the engine was last empty sets the
     * engine speed, and that speed holds until the fuel runs out completely.
     * Adding more of the same fuel only extends the burn duration - it does
     * not make the train go faster, and adding a lower-quality fuel never
     * lowers the speed. A higher-tier fuel raises the speed.
     * <p>
     * Container remainders (e.g. the empty bucket from lava) go to the hand
     * that held the stack when it is emptied; otherwise to the inventory, and
     * failing that they are dropped at the cart. Creative players are not charged.
     *
     * @param stack  the fuel stack (shrunk in-place)
     * @param player the player feeding fuel, or null
     * @param hand   the hand the stack came from
     * @return number of items consumed
     */
    public int consumeFuel(ItemStack stack, @Nullable Player player, InteractionHand hand) {
        if (stack.isEmpty()) return 0;
        int burnTime = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
        if (burnTime <= 0) return 0;
        if (this.getFuel() >= FUEL_CAP) {
            if (player instanceof ServerPlayer sp) {
                sp.displayClientMessage(Component.translatable("message.overdueoverhauls.minecart.engine_full"), true);
            }
            return 0;
        }

        // Set push direction if stationary
        if (this.xPush == 0.0 && this.zPush == 0.0 && player != null) {
            float yaw = player.getYRot();
            double rad = Math.toRadians(yaw);
            this.xPush = -Math.sin(rad);
            this.zPush = Math.cos(rad);
        }

        addFuelFor(burnTime);

        boolean creative = player != null && player.getAbilities().instabuild;
        if (!creative) {
            ItemStack remainder = stack.getCraftingRemainingItem();
            stack.shrink(1);
            if (!remainder.isEmpty()) {
                if (stack.isEmpty() && player != null) {
                    // Remainder goes back to THAT hand, not always the main hand
                    player.setItemInHand(hand, remainder);
                } else if (player == null || !player.getInventory().add(remainder)) {
                    this.spawnAtLocation(remainder);
                }
            }
        }

        return 1;
    }

    /**
     * Automation-friendly fuel consumption (no player context).
     * Uses same fuel-quality speed model as {@link #consumeFuel}. Any
     * container remainder is spawned at the cart.
     */
    public int consumeFuelAuto(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        int burnTime = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
        if (burnTime <= 0) return 0;
        if (this.getFuel() >= FUEL_CAP) return 0;

        addFuelFor(burnTime);

        ItemStack remainder = stack.getCraftingRemainingItem();
        stack.shrink(1);
        if (!remainder.isEmpty()) {
            this.spawnAtLocation(remainder);
        }
        return 1;
    }

    /** True when any cart of this engine's train is on a rider-brake ramp (OO_BrakeTicks > 0). */
    private boolean isTrainBraking() {
        for (AbstractMinecart c : TrainManager.getTrainCarts(this)) {
            if (c.getPersistentData().getInt(TrainManager.BRAKE_TICKS) > 0) return true;
        }
        return false;
    }

    /** Adds one item's worth of burn to the engine and pushes the new fuel at once. */
    private void addFuelFor(int burnTime) {
        float speedForFuel = fuelBurnTimeToSpeed(burnTime);
        int scaledBurn = Math.max((int) (burnTime * BURN_TIME_SCALE), 1);

        // Speed: take the HIGHER of current speed or new fuel quality
        setEngineSpeed(Math.max(getEngineSpeed(), speedForFuel));
        // Bar maximum: a fresh start shows the single item; refuelling a running
        // engine grows it so the bar (and smoke fade) keep a sensible ratio.
        int before = getFuel();
        setMaxFuelDisplay(before <= 0 ? scaledBurn : Math.max(getMaxFuelDisplay(), before + scaledBurn));
        setFuel(before + scaledBurn); // pushes immediately (refuel)
    }

    /** Convert a vanilla burn time to engine speed in b/s (capped by engine power and max speed). */
    private static float fuelBurnTimeToSpeed(int burnTime) {
        float bonus = burnTime / BURN_SCALE_DIVISOR;
        double cap = Math.min(MinecartOverhaulConfig.ENGINE_POWER_SPEED.get(),
                MinecartOverhaulConfig.MAX_SPEED.get());
        return (float) Math.min(BASE_ENGINE_BPS + bonus, cap);
    }

    /**
     * Engine speed (b/s) a lava bucket gives, with the same engine-power and max-speed clipping as real fuel.
     * The tension model uses it as the rating of every engine in {@code fuelPowerMode = duration_only}.
     */
    public static float lavaRatedBps() {
        return fuelBurnTimeToSpeed(20000);
    }

    /** Supplementaries wrench — suppress fuel consumption when held so the rotation handler takes over. */
    private static final ResourceLocation WRENCH_ID = new ResourceLocation("supplementaries", "wrench");

    // ─── Rail physics (same as other OO carts) ────────────────────────

    @Override
    protected double getMaxSpeed() {
        return this.isInWater() ? 0.2 : MAX_BPT;
    }

    @Override
    public double getMaxSpeedWithRail() {
        return this.isInWater() ? 0.2 : MAX_BPT;
    }

    @Override
    public float getMaxCartSpeedOnRail() {
        return (float) MAX_BPT;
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

    // ─── Interaction ──────────────────────────────────────────────────

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // Sneaking right-click is reserved for chain linking / suppresses other interactions
        if (player.isShiftKeyDown()) return InteractionResult.PASS;

        ItemStack held = player.getItemInHand(hand);

        // Wrench: suppress fuel logic so the rotation handler in MinecartInteractionHandler takes over
        if (!held.isEmpty() && WRENCH_ID.equals(net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(held.getItem()))) {
            return InteractionResult.SUCCESS;
        }

        if (this.level().isClientSide()) {
            // Swing the arm for fuel and for the status read-out
            return InteractionResult.sidedSuccess(true);
        }

        boolean fuelItem = !held.isEmpty() && !OOMinecartUtil.isGuiOnlyFuelStack(held)
                && ForgeHooks.getBurnTime(held, RecipeType.SMELTING) > 0;

        if (fuelItem) {
            int consumed = consumeFuel(held, player, hand);
            if (consumed > 0) {
                this.level().playSound(null, this.blockPosition(),
                        SoundEvents.BLASTFURNACE_FIRE_CRACKLE, SoundSource.BLOCKS, 1.0f, 1.0f);
            }
            // consumed == 0 means the engine is full (consumeFuel already told the player)
            return InteractionResult.sidedSuccess(false);
        }

        // Empty hand or non-fuel item: report the engine state on the action bar
        if (player instanceof ServerPlayer sp) {
            int fuel = this.getFuel();
            if (fuel > 0) {
                int burnPerTick = Math.max(1, MinecartOverhaulConfig.ENGINE_FUEL_BURN_PER_TICK.get().intValue());
                int secs = (int) Math.ceil(fuel / 20.0 / burnPerTick);
                String bps = String.format(Locale.ROOT, "%.1f", this.getEngineSpeed());
                sp.displayClientMessage(Component.translatable(
                        "message.overdueoverhauls.minecart.engine_fuel", secs, bps), true);
            } else {
                sp.displayClientMessage(Component.translatable("message.overdueoverhauls.minecart.engine_empty"), true);
            }
        }
        return InteractionResult.sidedSuccess(false);
    }

    // ─── Tick ─────────────────────────────────────────────────────────

    @Override
    public void tick() {
        super.tick();

        if (!this.level().isClientSide()) {
            // ── Server-side: sync visual facing from registered direction ──
            Direction regDir = DirectionController.getRegisteredDirection(this);
            if (regDir != this.getVisualFacing()) {
                this.setVisualFacing(regDir);
            }

            // ── Server-side: fuel burn + engine cruise ──

            // A doomed cart (queued for a staggered crash break) neither burns nor kickstarts nor cruises.
            if (this.isFueled() && !com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler.isDoomed(this)) {
                // When the BF cart is blocked by a wall (not a slope), stop
                // re-applying cruise so TrainManager's wall-collision code
                // takes effect and the engine doesn't squish carriages.
                boolean blockedByWall = this.horizontalCollision
                        && !com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler.isNearRailElevation(this);
                // Suppress kickstart and cruise setting when the train is held on an unpowered
                // powered rail (this cart or any other cart of the train: the station brake is train-wide)
                boolean heldByRail = TrainBoostState.isOnUnpoweredPoweredRail(this)
                        || TrainBoostState.isBrakeHold(this);
                // A rider braking the engine train (the brake ramp lives on the controller cart,
                // which need not be this one): no cruise re-arm, no kickstart
                boolean braking = isTrainBraking();

                if (!MinecartOverhaulConfig.ENGINE_BURN_WHILE_STOPPED.get()
                        && (blockedByWall || heldByRail || braking)) {
                    // Stalled (walled in, train held on an unpowered rail or braked): the fire holds
                    this.syncFuelThrottled();
                } else {
                    // Burn fuel - configured decrement per game tick while the engine is running
                    Number burnCfg = MinecartOverhaulConfig.ENGINE_FUEL_BURN_PER_TICK.get();
                    this.fuelTicks = Math.max(0, this.fuelTicks - Math.max(1, burnCfg.intValue()));

                    // When fuel runs out, kill engine speed entirely
                    if (this.fuelTicks <= 0) {
                        this.setEngineSpeed(0);
                        this.pushFuel(); // zero edge: push immediately
                        onBurnOut();
                    } else {
                        this.syncFuelThrottled();
                    }
                }

                tickCrackle();
                this.entityData.set(DATA_LABOUR, TensionFeedback.powerLimited(this));

                // Track push direction from actual movement (for kickstart).
                // Skip update when on an ascending rail — backward slide from
                // gravity should not flip the push direction.
                float engineBps = this.getEngineSpeed();
                if (engineBps > 0 && !blockedByWall && !heldByRail && !braking) {
                    Vec3 motion = this.getDeltaMovement();
                    double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

                    if (hSpeed > 0.001 && !DirectionController.isOnAscendingRail(this)) {
                        this.xPush = motion.x / hSpeed;
                        this.zPush = motion.z / hSpeed;
                    }

                    // Kickstart only: a tiny nudge when nearly stationary so
                    // the TrainManager cruise system has a direction to work with.
                    // Always use the registered direction (wrench can flip this).
                    if (hSpeed < 0.005 && tensionAllowsKick()) {
                        net.minecraft.core.Direction kickDir = DirectionController.getRegisteredDirection(this);
                        this.xPush = kickDir.getStepX();
                        this.zPush = kickDir.getStepZ();
                        // getStepX/Z for cardinal directions are always 0 or ±1 — len is always 1.0
                        this.setDeltaMovement(this.xPush * 0.01, motion.y, this.zPush * 0.01);
                    } else if (hSpeed < 0.005 && TensionFeedback.active()) {
                        // Tension model: the solve cannot move this train from (near) rest.
                        TensionFeedback.cannotStart(TrainManager.getTrainCarts(this));
                    }

                    // Set engine-desired cruise speed — TrainManager's
                    // updateAcceleration uses this as the target, with
                    // direction-lock still enforced.  We do NOT set
                    // CRUISE_ACTIVE here — that is managed by TrainManager
                    // so the direction-lock mechanism stays consistent.
                    CompoundTag data = this.getPersistentData();
                    double effectiveBps = engineBps;
                    // Underwater penalty: engine is less effective in water
                    if (this.isInWater()) {
                        effectiveBps *= MinecartOverhaulConfig.ENGINE_UNDERWATER_SPEED_MULT.get();
                    }
                    double engineBpt = effectiveBps / 20.0;
                    float existingCruise = data.getFloat(TrainManager.CRUISE_SPEED);
                    // Raise the cruise target freely; it is only lowered below, for
                    // trains with no player aboard (braking and lock are handled in updateAcceleration)
                    if (engineBpt > existingCruise) {
                        data.putFloat(TrainManager.CRUISE_SPEED, (float) engineBpt);
                        this.lastCruiseWritten = (float) engineBpt;
                    } else if (existingCruise > engineBpt + 0.01f && !trainHasPlayerPassenger()) {
                        // Unattended train: no driver holds the throttle, so the cruise
                        // target follows the engine back down (weaker fuel / water / etc.)
                        data.putFloat(TrainManager.CRUISE_SPEED, (float) engineBpt);
                        this.lastCruiseWritten = (float) engineBpt;
                    } else if (this.lastCruiseWritten <= 0f && existingCruise > 0f
                            && Math.abs(existingCruise - engineBpt) < 1e-4) {
                        // Legacy saves (no EngineCruise tag): a cruise equal to the engine's
                        // target is engine-owned, so burn-out can still release it.
                        this.lastCruiseWritten = existingCruise;
                    }
                    data.putBoolean(TrainManager.CRUISE_ACTIVE, true);
                }
            } else if (!this.isFueled()) {
                // No fuel - sync any pending change, drop an engine-owned cruise
                this.syncFuelThrottled();
                clearEngineCruise();
            }

            // Pick up nearby fuel items
            pickUpFuelItems();

        } else {
            // ── Client-side: campfire smoke particles when fueled + moving ──
            spawnSmokeParticles();
        }
    }

    /**
     * Tension model: a linked train only gets the engine's start kick when the solve can move it
     * (acceleration at 0.5 b/s above zero). Disabled model, solo engine: always true.
     */
    private boolean tensionAllowsKick() {
        if (!com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainPhysicsRegistry.tensionEnabled()) return true;
        List<AbstractMinecart> train = TrainManager.getTrainCarts(this);
        if (train.size() < 2) return true;
        return com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainTension
                .solveTrain(train, this, 0.0).a05() > 0.0;
    }

    /** Burn-out feedback: hiss and smoke, then release the engine-owned cruise. */
    private void onBurnOut() {
        this.level().playSound(null, this.blockPosition(),
                SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.4f, 1.0f);
        if (this.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.SMOKE, this.getX(), this.getY() + 1.0, this.getZ(),
                    8, 0.2, 0.2, 0.2, 0.02);
        }
        OOMinecartUtil.notifyTrainOutOfFuel(this);
        clearEngineCruise();
    }

    /** Server: occasional blast-furnace crackle while the engine is fueled and the cart moves. */
    private void tickCrackle() {
        if (this.fuelTicks <= 0) return;
        Vec3 motion = this.getDeltaMovement();
        if (motion.x * motion.x + motion.z * motion.z <= 0.01 * 0.01) return;
        // Tension model: a labouring engine (solve limited by power) crackles twice as often.
        double crackleChance = TensionFeedback.powerLimited(this) ? 0.2 : 0.1;
        if (this.random.nextDouble() >= crackleChance) return;
        this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                SoundEvents.BLASTFURNACE_FIRE_CRACKLE, SoundSource.BLOCKS,
                0.4f, 0.9f + this.random.nextFloat() * 0.2f);
    }

    /** True when any cart of this engine's train carries a player. */
    private boolean trainHasPlayerPassenger() {
        for (AbstractMinecart c : TrainManager.getTrainCarts(this)) {
            for (Entity rider : c.getPassengers()) {
                if (rider instanceof Player) return true;
            }
        }
        return false;
    }

    /**
     * Clears CRUISE_SPEED / CRUISE_ACTIVE only if the cruise value still equals
     * the one this engine wrote (a driver-set cruise is left alone), even with a rider.
     */
    private void clearEngineCruise() {
        if (this.lastCruiseWritten <= 0f) return;
        CompoundTag data = this.getPersistentData();
        if (Math.abs(data.getFloat(TrainManager.CRUISE_SPEED) - this.lastCruiseWritten) < 1e-4) {
            data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
            data.putFloat(TrainManager.CRUISE_SPEED, 0f);
        }
        this.lastCruiseWritten = 0f;
    }

    /**
     * Client-side: spawn campfire-style smoke particles from the top of the
     * cart when fueled and in motion. Particle rate scales down as fuel
     * runs low (below 25% of max fuel display).
     */
    private void spawnSmokeParticles() {
        if (!this.isFueled()) return;

        // Only emit when the cart has some horizontal velocity
        Vec3 motion = this.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.01) return;

        boolean underwater = this.isInWater();

        // Particle rate based on fuel remaining
        float fuelFraction = Mth.clamp((float) this.getFuel() / Math.max(this.getMaxFuelDisplay(), 1), 0.0f, 1.0f);
        // Smoke: one puff every 3 ticks while above 25% fuel, thinning out to every
        // 6th tick at empty.  Underwater bubbles: every 2 ticks.
        int interval;
        if (underwater) {
            interval = 2;
        } else if (fuelFraction > 0.25f) {
            interval = 3;
        } else {
            // At 25% → interval=3, at 0% → interval=6
            interval = 3 + Math.round((1.0f - fuelFraction / 0.25f) * 3);
        }
        // Tension model: a labouring engine (synced flag) smokes denser.
        boolean labouring = this.entityData.get(DATA_LABOUR);
        if (labouring) interval = Math.max(1, (interval + 1) / 2);
        if (this.tickCount % interval != 0) return;

        // Spawn position: top of cart with slight random offset
        double px = this.getX() + (this.random.nextDouble() - 0.5) * 0.4;
        double py = this.getY() + 1.2; // above the blast furnace block
        double pz = this.getZ() + (this.random.nextDouble() - 0.5) * 0.4;

        if (underwater) {
            // Underwater: emit bubble particles instead of smoke
            double vx = (this.random.nextDouble() - 0.5) * 0.02;
            double vy = 0.1 + this.random.nextDouble() * 0.05;
            double vz = (this.random.nextDouble() - 0.5) * 0.02;

            this.level().addParticle(
                    net.minecraft.core.particles.ParticleTypes.BUBBLE,
                    px, py, pz, vx, vy, vz
            );
            // Extra bubbles at high fuel (same cadence)
            if (fuelFraction > 0.75f) {
                double px2 = this.getX() + (this.random.nextDouble() - 0.5) * 0.3;
                double pz2 = this.getZ() + (this.random.nextDouble() - 0.5) * 0.3;
                this.level().addParticle(
                        net.minecraft.core.particles.ParticleTypes.BUBBLE_COLUMN_UP,
                        px2, py, pz2, vx, vy, vz
                );
            }
        } else {
            // Normal: campfire-style smoke
            double vx = (this.random.nextDouble() - 0.5) * 0.01;
            double vy = 0.05 + this.random.nextDouble() * 0.02;
            double vz = (this.random.nextDouble() - 0.5) * 0.01;

            this.level().addParticle(
                    net.minecraft.core.particles.ParticleTypes.CAMPFIRE_COSY_SMOKE,
                    px, py, pz, vx, vy, vz
            );

            // Extra particle at high fuel for thicker smoke (same cadence)
            if (fuelFraction > 0.75f || labouring) {
                double px2 = this.getX() + (this.random.nextDouble() - 0.5) * 0.3;
                double pz2 = this.getZ() + (this.random.nextDouble() - 0.5) * 0.3;
                this.level().addParticle(
                        net.minecraft.core.particles.ParticleTypes.CAMPFIRE_COSY_SMOKE,
                        px2, py + 0.1, pz2, vx, vy * 0.8, vz
                );
            }
        }
    }

    /**
     * Scan for dropped {@link ItemEntity}s within 1 block that are valid
     * fuel and consume them automatically.
     */
    private void pickUpFuelItems() {
        // Only pick up every 4 ticks (staggered per cart) for performance
        if ((this.tickCount + this.getId()) % 4 != 0) return;
        if (this.getFuel() >= FUEL_CAP) return;

        AABB pickupBox = this.getBoundingBox().inflate(1.0, 0.5, 1.0);
        List<ItemEntity> items = this.level().getEntitiesOfClass(ItemEntity.class, pickupBox, FUEL_ITEM_FILTER);

        for (ItemEntity ie : items) {
            if (this.getFuel() >= FUEL_CAP) break;
            ItemStack stack = ie.getItem();
            int consumed = consumeFuelAuto(stack);
            if (consumed > 0) {
                if (stack.isEmpty()) {
                    ie.discard();
                } else {
                    ie.setItem(stack.copy()); // update the entity's stack
                }
                // Play fuel sound
                this.level().playSound(null, this.blockPosition(),
                        SoundEvents.BLASTFURNACE_FIRE_CRACKLE,
                        SoundSource.BLOCKS, 1.0f, 1.0f);
            }
        }
    }

    // ─── Drops ────────────────────────────────────────────────────────

    @Override
    public void destroy(net.minecraft.world.damagesource.DamageSource source) {
        this.kill();
        if (this.level().getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOENTITYDROPS)) {
            this.spawnAtLocation(this.makeItemStack());
        }
    }

    @Override
    public ItemStack getPickResult() {
        return this.makeItemStack();
    }

    /** The cart item, carrying the custom name if one was set. */
    private ItemStack makeItemStack() {
        ItemStack stack = new ItemStack(OOEntities.BLAST_FURNACE_MINECART_ITEM.get());
        if (this.hasCustomName()) {
            stack.setHoverName(this.getCustomName());
        }
        return stack;
    }

    // ════════════════════════════════════════════════════════════════════
    //  WorldlyContainer — single fuel slot for hopper/automation access
    // ════════════════════════════════════════════════════════════════════

    /** Temporary slot used for hopper transfers. Not persisted. */
    private ItemStack fuelSlot = ItemStack.EMPTY;

    @Override
    public int getContainerSize() {
        return 1;
    }

    @Override
    public boolean isEmpty() {
        return fuelSlot.isEmpty();
    }

    @Override
    public ItemStack getItem(int slot) {
        return slot == 0 ? fuelSlot : ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        // We immediately consume fuel, so extraction returns nothing
        return ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return ItemStack.EMPTY;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot != 0) return;
        if (!this.level().isClientSide()) {
            consumeFuelAuto(stack);
        }
        // Don't actually hold the item — it's consumed immediately
        this.fuelSlot = ItemStack.EMPTY;
    }

    /**
     * Train logistics: keeps the engine topped up to ~4 min; never overshoots FUEL_CAP;
     * remainder fuels refused.
     */
    public boolean canAcceptAutoFuel(ItemStack stack) {
        if (stack.isEmpty() || OOMinecartUtil.isGuiOnlyFuelStack(stack)
                || !stack.getCraftingRemainingItem().isEmpty()) return false;
        int burn = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
        if (burn <= 0) return false;
        int per = Math.max((int) (burn * BURN_TIME_SCALE), 1);
        int f = getFuel();
        return f < AUTO_FUEL_TOPUP && f + per <= FUEL_CAP;
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        if (slot != 0) return false;
        if (this.getFuel() >= FUEL_CAP) return false;
        int burnTime = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
        return burnTime > 0 && !OOMinecartUtil.isGuiOnlyFuelStack(stack); // any plain fuel is acceptable
    }

    @Override
    public void setChanged() {
        // No-op; entity data is authoritative
    }

    @Override
    public boolean stillValid(Player player) {
        return this.isAlive() && this.distanceTo(player) < 8.0;
    }

    @Override
    public void clearContent() {
        this.fuelSlot = ItemStack.EMPTY;
    }

    // ─── WorldlyContainer sided access ────────────────────────────────

    private static final int[] SLOTS = { 0 };

    @Override
    public int[] getSlotsForFace(Direction face) {
        return SLOTS;
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction face) {
        return canPlaceItem(slot, stack);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction face) {
        return false; // fuel is consumed, not extractable
    }

    // ─── Forge capabilities ───────────────────────────────────────────

    @Override
    @Nonnull
    public <T> LazyOptional<T> getCapability(@Nonnull Capability<T> cap, @Nullable Direction facing) {
        if (this.isAlive() && cap == ForgeCapabilities.ITEM_HANDLER) {
            // Handlers are in Direction enum order; null facing = the fuel handler too
            int idx = facing == null ? 0 : facing.ordinal();
            return itemHandlers[idx].cast();
        }
        return super.getCapability(cap, facing);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        for (LazyOptional<IItemHandler> handler : itemHandlers) {
            handler.invalidate();
        }
    }

    @Override
    public void reviveCaps() {
        super.reviveCaps();
        this.itemHandlers = createHandlers();
    }

    // ─── Automation fuel handler ──────────────────────────────────────

    /**
     * Single-slot, insert-only handler. Each insert consumes ONE burnable item
     * and returns the rest; fuel is never stored, so extraction yields nothing.
     */
    private final class FuelItemHandler implements IItemHandler {

        @Override
        public int getSlots() {
            return 1;
        }

        @Nonnull
        @Override
        public ItemStack getStackInSlot(int slot) {
            return ItemStack.EMPTY;
        }

        @Nonnull
        @Override
        public ItemStack insertItem(int slot, @Nonnull ItemStack stack, boolean simulate) {
            if (slot != 0 || stack.isEmpty()) return stack;
            if (OOMinecartUtil.isGuiOnlyFuelStack(stack)) return stack;
            if (BlastFurnaceMinecartEntity.this.level().isClientSide()) return stack;
            if (BlastFurnaceMinecartEntity.this.getFuel() >= FUEL_CAP) return stack;
            if (ForgeHooks.getBurnTime(stack, RecipeType.SMELTING) <= 0) return stack;

            ItemStack rest = stack.copy();
            if (simulate) {
                rest.shrink(1);
            } else {
                BlastFurnaceMinecartEntity.this.consumeFuelAuto(rest);
            }
            return rest;
        }

        @Nonnull
        @Override
        public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return ItemStack.EMPTY;
        }

        @Override
        public int getSlotLimit(int slot) {
            return 1;
        }

        @Override
        public boolean isItemValid(int slot, @Nonnull ItemStack stack) {
            return slot == 0 && !OOMinecartUtil.isGuiOnlyFuelStack(stack)
                    && ForgeHooks.getBurnTime(stack, RecipeType.SMELTING) > 0;
        }
    }

}
