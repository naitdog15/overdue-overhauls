package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionLockable;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.TrainBoostState;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;

import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.EntityType;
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
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.wrapper.SidedInvWrapper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * Blast Furnace Minecart — acts as a locomotive engine for trains.
 * <p>
 * <b>Fuel system:</b>
 * <ul>
 *   <li>Each fuel item adds 4 b/s to the engine's cruise target (stacking up
 *       to the configured max cruise speed, default 36 b/s).</li>
 *   <li>Adding fuel <b>resets</b> the burn timer to the new item's vanilla
 *       burn time ({@link ForgeHooks#getBurnTime}). Different fuel types use
 *       their respective burn durations (sticks, coal, blaze rods etc.).</li>
 *   <li>When the burn timer reaches 0 the engine dies and all speed bonus
 *       is lost until re-fueled.</li>
 *   <li>Fuel can be added by: right-click, hopper, dropper, or throwing
 *       {@link ItemEntity}s onto the cart.</li>
 * </ul>
 * <p>
 * Implements {@link WorldlyContainer} + Forge {@code ITEM_HANDLER} capability
 * so hoppers and automation work automatically.
 */
public class BlastFurnaceMinecartEntity extends AbstractMinecart implements WorldlyContainer, DirectionLockable {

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

    /** Visual facing direction (synced to client for display block FACING). */
    private static final EntityDataAccessor<Integer> DATA_FACING =
            SynchedEntityData.defineId(BlastFurnaceMinecartEntity.class, EntityDataSerializers.INT);

    /**
     * Base engine speed in blocks/sec for the lowest-tier fuels (sticks,
     * saplings, etc — burn time ~100).  Better fuels scale linearly:
     * <ul>
     *   <li>Sticks    (100 burn)  → 4 b/s</li>
     *   <li>Planks    (300 burn)  → 6 b/s</li>
     *   <li>Coal      (1600 burn) → 12 b/s</li>
     *   <li>Blaze rod (2400 burn) → 16 b/s</li>
     *   <li>Coal block(16000 burn)→ 28 b/s</li>
     *   <li>Lava bucket(20000 burn)→ 32 b/s</li>
     * </ul>
     * Formula: {@code BASE_ENGINE_BPS + (burnTime / BURN_SCALE_DIVISOR)}
     */
    public static final float BASE_ENGINE_BPS = 4.0f;
    /** Burn‑time → bonus-speed divisor. 800 → coal (1600) adds 2 bps bonus → total ~6.
     *  Tuned so lava bucket reaches ~32 b/s total. */
    private static final float BURN_SCALE_DIVISOR = 700.0f;

    /**
     * Scales vanilla burn times into engine burn ticks.
     * Coal (1600 vanilla ticks) × 0.15 = 240 engine ticks = 12 sec = 48 blocks at 4 b/s.
     * Wood planks (300) → 45 ticks = 9 blocks.  Sticks (100) → 15 ticks = 3 blocks.
     * Coal block (16000) → 2400 ticks = 480 blocks.  Lava bucket (20000) → 3000 = 600 blocks.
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

    /** Forge capability wrapper for hopper/automation access. */
    private LazyOptional<IItemHandlerModifiable>[] itemHandlers =
            SidedInvWrapper.create(this, Direction.DOWN, Direction.UP,
                    Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST);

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
    }

    // ─── Fuel accessors ───────────────────────────────────────────────

    public int getFuel() {
        return this.entityData.get(DATA_FUEL);
    }

    public void setFuel(int ticks) {
        this.entityData.set(DATA_FUEL, Math.max(0, ticks));
    }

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
        this.setFuel(tag.getInt("Fuel"));
        this.setMaxFuelDisplay(tag.getInt("MaxFuel"));
        this.setEngineSpeed(tag.getFloat("EngineSpeed"));
        this.xPush = tag.getDouble("PushX");
        this.zPush = tag.getDouble("PushZ");
        this.directionLocked = tag.getBoolean("DirectionLocked");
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
     * Try to consume a fuel ItemStack.
     * <p>
     * <b>Fuel-quality speed model:</b> the engine speed is set entirely by
     * the quality (burn time) of the fuel, NOT by stacking many items.
     * Adding more of the same fuel only extends the burn duration — it does
     * not make the train go faster.  A higher-tier fuel replaces the speed.
     *
     * @param stack  the fuel stack (shrunk in-place)
     * @param player the player feeding fuel, or null
     * @return number of items consumed
     */
    public int consumeFuel(ItemStack stack, @Nullable Player player) {
        if (stack.isEmpty()) return 0;
        int burnTime = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
        if (burnTime <= 0) return 0;

        // Set push direction if stationary
        if (this.xPush == 0.0 && this.zPush == 0.0 && player != null) {
            float yaw = player.getYRot();
            double rad = Math.toRadians(yaw);
            this.xPush = -Math.sin(rad);
            this.zPush = Math.cos(rad);
        }

        // Consume ONE item at a time — fuel quality sets the speed,
        // not quantity.  The item's burn time becomes the burn duration.
        float speedForFuel = fuelBurnTimeToSpeed(burnTime);
        int scaledBurn = Math.max((int)(burnTime * BURN_TIME_SCALE), 1);

        int currentFuel = getFuel();
        int newFuel = currentFuel + scaledBurn;

        // Speed: take the HIGHER of current speed or new fuel quality
        float currentSpd = getEngineSpeed();
        setEngineSpeed(Math.max(currentSpd, speedForFuel));
        setFuel(newFuel);
        setMaxFuelDisplay(scaledBurn); // display bar shows single-item burn

        // Handle container items (e.g. lava bucket -> returns bucket)
        Item remainder = stack.getItem().getCraftingRemainingItem();
        stack.shrink(1);
        if (stack.isEmpty() && remainder != null && player != null) {
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(remainder));
        }

        return 1;
    }

    /**
     * Automation-friendly fuel consumption (no player context).
     * Uses same fuel-quality speed model as {@link #consumeFuel}.
     */
    public int consumeFuelAuto(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        int burnTime = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
        if (burnTime <= 0) return 0;

        // Consume ONE item at a time (same as manual feeding)
        float speedForFuel = fuelBurnTimeToSpeed(burnTime);
        int scaledBurn = Math.max((int)(burnTime * BURN_TIME_SCALE), 1);

        int currentFuel = getFuel();
        setFuel(currentFuel + scaledBurn);
        setMaxFuelDisplay(scaledBurn);
        setEngineSpeed(Math.max(getEngineSpeed(), speedForFuel));
        stack.shrink(1);
        return 1;
    }

    /** Convert a vanilla burn time to engine speed in b/s. */
    private static float fuelBurnTimeToSpeed(int burnTime) {
        float bonus = burnTime / BURN_SCALE_DIVISOR;
        double maxCruise = MinecartOverhaulConfig.MAX_SPEED.get();
        return (float) Math.min(BASE_ENGINE_BPS + bonus, maxCruise);
    }

    /** Supplementaries wrench — suppress fuel consumption when held so the rotation handler takes over. */
    private static final ResourceLocation WRENCH_ID = new ResourceLocation("supplementaries", "wrench");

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

        if (!held.isEmpty() && !this.level().isClientSide()) {
            int consumed = consumeFuel(held, player);
            if (consumed > 0) {
                return InteractionResult.SUCCESS;
            }
        }
        if (!held.isEmpty() && this.level().isClientSide()) {
            // Check fuel client-side for hand swing
            int burnTime = ForgeHooks.getBurnTime(held, RecipeType.SMELTING);
            if (burnTime > 0) return InteractionResult.SUCCESS;
        }

        return InteractionResult.PASS;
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

            // When the BF cart is blocked by a wall (not a slope), stop
            // re-applying cruise so TrainManager's wall-collision code
            // takes effect and the engine doesn't squish carriages.
            boolean blockedByWall = this.horizontalCollision
                    && !com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler.isNearRailElevation(this);

            if (this.isFueled()) {
                // Burn fuel - 1 tick per tick (time-based, not distance-based)
                this.setFuel(this.getFuel() - 1);

                // When fuel runs out, kill engine speed entirely
                if (!this.isFueled()) {
                    this.setEngineSpeed(0);
                }

                // Track push direction from actual movement (for kickstart).
                // Skip update when on an ascending rail — backward slide from
                // gravity should not flip the push direction.
                float engineBps = this.getEngineSpeed();
                // Suppress kickstart and cruise setting when held on unpowered powered rail
                boolean heldByRail = TrainBoostState.isOnUnpoweredPoweredRail(this);
                if (engineBps > 0 && !blockedByWall && !heldByRail) {
                    Vec3 motion = this.getDeltaMovement();
                    double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);

                    if (hSpeed > 0.001 && !DirectionController.isOnAscendingRail(this)) {
                        this.xPush = motion.x / hSpeed;
                        this.zPush = motion.z / hSpeed;
                    }

                    // Kickstart only: a tiny nudge when nearly stationary so
                    // the TrainManager cruise system has a direction to work with.
                    // Always use the registered direction (wrench can flip this).
                    if (hSpeed < 0.005) {
                        net.minecraft.core.Direction kickDir = DirectionController.getRegisteredDirection(this);
                        this.xPush = kickDir.getStepX();
                        this.zPush = kickDir.getStepZ();
                        // getStepX/Z for cardinal directions are always 0 or ±1 — len is always 1.0
                        this.setDeltaMovement(this.xPush * 0.01, motion.y, this.zPush * 0.01);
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
                    // Only raise the cruise target, never lower it
                    // (braking and lock are handled in updateAcceleration)
                    if (engineBpt > existingCruise) {
                        data.putFloat(TrainManager.CRUISE_SPEED, (float) engineBpt);
                    }
                    data.putBoolean(TrainManager.CRUISE_ACTIVE, true);
                }
            } else {
                // No fuel - clear cruise if no player is driving
                CompoundTag data = this.getPersistentData();
                if (this.getFirstPassenger() == null) {
                    data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
                    data.putFloat(TrainManager.CRUISE_SPEED, 0f);
                }
            }

            // Pick up nearby fuel items
            pickUpFuelItems();

        } else {
            // ── Client-side: campfire smoke particles when fueled + moving ──
            spawnSmokeParticles();
        }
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
        float fuelFraction = (float) this.getFuel() / Math.max(this.getMaxFuelDisplay(), 1);
        // Full fuel: emit every tick.  Below 25%: reduce linearly to every 4th tick.
        int interval;
        if (fuelFraction > 0.25f) {
            interval = 1;
        } else {
            // At 0% → interval=4, at 25% → interval=1
            interval = Math.max(1, (int) (4 - (fuelFraction / 0.25f) * 3));
        }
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
            // Extra bubbles at higher fuel
            if (fuelFraction > 0.5f) {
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

            // Extra particle at high fuel for thicker smoke
            if (fuelFraction > 0.5f) {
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
        // Only pick up every 4 ticks for performance
        if (this.tickCount % 4 != 0) return;

        AABB pickupBox = this.getBoundingBox().inflate(1.0, 0.5, 1.0);
        List<ItemEntity> items = this.level().getEntitiesOfClass(ItemEntity.class, pickupBox,
                ie -> ie.isAlive() && !ie.getItem().isEmpty());

        for (ItemEntity ie : items) {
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
                        net.minecraft.sounds.SoundEvents.BLASTFURNACE_FIRE_CRACKLE,
                        net.minecraft.sounds.SoundSource.BLOCKS, 1.0f, 1.0f);
            }
        }
    }

    // ─── Drops ────────────────────────────────────────────────────────

    @Override
    public void destroy(net.minecraft.world.damagesource.DamageSource source) {
        this.kill();
        if (this.level().getGameRules().getBoolean(net.minecraft.world.level.GameRules.RULE_DOENTITYDROPS)) {
            this.spawnAtLocation(OOEntities.BLAST_FURNACE_MINECART_ITEM.get());
        }
    }

    @Override
    public ItemStack getPickResult() {
        return new ItemStack(OOEntities.BLAST_FURNACE_MINECART_ITEM.get());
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

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        if (slot != 0) return false;
        int burnTime = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
        return burnTime > 0; // any fuel is acceptable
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
            if (facing != null) {
                int idx = facing.ordinal();
                if (idx < itemHandlers.length) {
                    return itemHandlers[idx].cast();
                }
            }
            // null facing = first handler
            return itemHandlers[0].cast();
        }
        return super.getCapability(cap, facing);
    }

    @Override
    public void invalidateCaps() {
        super.invalidateCaps();
        for (LazyOptional<IItemHandlerModifiable> handler : itemHandlers) {
            handler.invalidate();
        }
    }

    @Override
    public void reviveCaps() {
        super.reviveCaps();
        this.itemHandlers = SidedInvWrapper.create(this, Direction.DOWN, Direction.UP,
                Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST);
    }

}
