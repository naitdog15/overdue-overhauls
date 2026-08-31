package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.google.common.collect.Maps;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionLockable;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;
import com.temog.notminelegacy.overdueoverhauls.registry.OOMenus;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.MinecartFurnace;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.wrapper.SidedInvWrapper;
import net.minecraftforge.network.NetworkHooks;
import org.slf4j.Logger;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * OO replacement for the vanilla Furnace Minecart — reworked into a kinetic smelter.
 * <p>
 * Smelts items only while the cart is moving above a configurable speed threshold.
 * Has a 2x2 output grid, push-fuel slot, and raw ore bonus mechanic.
 */
public class OOFurnaceMinecart extends MinecartFurnace implements WorldlyContainer, net.minecraft.world.MenuProvider, DirectionLockable {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final double MAX_BPT = 64.0 / 20.0;

    private static final Map<RailShape, Pair<Vec3i, Vec3i>> EXITS =
            Util.make(Maps.newEnumMap(RailShape.class), OOMinecartUtil::populateExits);

    // ─── Slot indices ──────────────────────────────────────────────────
    public static final int SLOT_INPUT = 0;
    public static final int SLOT_OUTPUT_TL = 1;
    public static final int SLOT_OUTPUT_TR = 2;
    public static final int SLOT_OUTPUT_BL = 3;
    public static final int SLOT_OUTPUT_BR = 4;
    public static final int SLOT_PUSH_FUEL = 5;
    public static final int SLOT_COUNT = 6;

    // ─── Synched data ──────────────────────────────────────────────────
    private static final EntityDataAccessor<Integer> DATA_SMELT_PROGRESS =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_SMELT_TOTAL =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_PUSH_FUEL =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_PUSH_MAX_FUEL =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> DATA_SMELTING_ACTIVE =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.BOOLEAN);
    /** Visual facing direction (synced to client for display block FACING). */
    private static final EntityDataAccessor<Integer> DATA_FACING =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.INT);

    // ─── Inventory ─────────────────────────────────────────────────────
    private NonNullList<ItemStack> items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY);

    // ─── Push fuel engine ──────────────────────────────────────────────
    private double pushX;
    private double pushZ;

    // ─── Wrench direction lock ─────────────────────────────────────────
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

    // ─── Anti-exploit: displacement tracking for kinetic smelting ───────
    private double kineticCheckX;
    private double kineticCheckZ;
    private boolean kineticStuck;

    // ─── Stored smelting XP (released when outputs are taken) ───────────
    private float storedXp;

    // ─── Forge capability ──────────────────────────────────────────────
    private LazyOptional<IItemHandlerModifiable>[] itemHandlers =
            SidedInvWrapper.create(this, Direction.DOWN, Direction.UP,
                    Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST);

    // ─── Raw ore tag ───────────────────────────────────────────────────
    private static final TagKey<Item> RAW_MATERIALS_TAG =
            ItemTags.create(new net.minecraft.resources.ResourceLocation("forge", "raw_materials"));

    // ─── Constructors ──────────────────────────────────────────────────

    public OOFurnaceMinecart(EntityType<? extends MinecartFurnace> type, Level level) {
        super(type, level);
    }

    public OOFurnaceMinecart(Level level, double x, double y, double z) {
        super(OOEntities.OO_FURNACE_MINECART.get(), level);
        this.setPos(x, y, z);
        this.xo = x;
        this.yo = y;
        this.zo = z;
    }

    // ─── Synched data setup ────────────────────────────────────────────

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(DATA_SMELT_PROGRESS, 0);
        this.entityData.define(DATA_SMELT_TOTAL, 200);
        this.entityData.define(DATA_PUSH_FUEL, 0);
        this.entityData.define(DATA_PUSH_MAX_FUEL, 1);
        this.entityData.define(DATA_SMELTING_ACTIVE, false);
        this.entityData.define(DATA_FACING, Direction.SOUTH.get2DDataValue());
    }

    // ─── Data accessors ────────────────────────────────────────────────

    public int getSmeltProgress() { return this.entityData.get(DATA_SMELT_PROGRESS); }
    public void setSmeltProgress(int v) { this.entityData.set(DATA_SMELT_PROGRESS, Math.max(0, v)); }

    public int getSmeltTotal() { return this.entityData.get(DATA_SMELT_TOTAL); }
    public void setSmeltTotal(int v) { this.entityData.set(DATA_SMELT_TOTAL, Math.max(1, v)); }

    public int getPushFuel() { return this.entityData.get(DATA_PUSH_FUEL); }
    public void setPushFuel(int v) { this.entityData.set(DATA_PUSH_FUEL, Math.max(0, v)); }

    public int getPushMaxFuel() { return this.entityData.get(DATA_PUSH_MAX_FUEL); }
    public void setPushMaxFuel(int v) { this.entityData.set(DATA_PUSH_MAX_FUEL, Math.max(1, v)); }

    public boolean isSmeltingActive() { return this.entityData.get(DATA_SMELTING_ACTIVE); }
    public void setSmeltingActive(boolean v) { this.entityData.set(DATA_SMELTING_ACTIVE, v); }

    public boolean isPushFueled() { return getPushFuel() > 0; }

    public Direction getVisualFacing() {
        return Direction.from2DDataValue(this.entityData.get(DATA_FACING));
    }

    public void setVisualFacing(Direction dir) {
        this.entityData.set(DATA_FACING, dir.get2DDataValue());
    }

    // ─── Type / display ────────────────────────────────────────────────

    @Override
    public Type getMinecartType() {
        return Type.FURNACE;
    }

    @Override
    protected Item getDropItem() {
        return Items.FURNACE_MINECART;
    }

    @Override
    public BlockState getDefaultDisplayBlockState() {
        return Blocks.FURNACE.defaultBlockState()
                .setValue(FurnaceBlock.FACING, this.getVisualFacing())
                .setValue(FurnaceBlock.LIT, this.isSmeltingActive() || this.isPushFueled());
    }

    // ─── Speed overrides (same as other OO carts) ──────────────────────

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

    /** Supplementaries wrench — suppress GUI when held so the rotation handler takes over. */
    private static final ResourceLocation WRENCH_ID = new ResourceLocation("supplementaries", "wrench");

    // ─── Interaction: open GUI (sneak = chain / suppress) ─────────

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // Sneaking right-click is reserved for chain linking / suppresses GUI
        if (player.isShiftKeyDown()) return InteractionResult.PASS;

        // Wrench: suppress GUI so the rotation handler in MinecartInteractionHandler takes over
        ItemStack held = player.getItemInHand(hand);
        if (!held.isEmpty() && WRENCH_ID.equals(net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(held.getItem()))) {
            return InteractionResult.SUCCESS;
        }

        // Fuel auto-insert: right-clicking with a fuel item puts it directly
        // into the movement slot instead of opening the GUI.  Stackable.
        if (!held.isEmpty() && !this.level().isClientSide()) {
            int burnTime = ForgeHooks.getBurnTime(held, RecipeType.SMELTING);
            if (burnTime > 0 && tryInsertFuel(held)) {
                return InteractionResult.SUCCESS;
            }
        }
        if (!held.isEmpty() && this.level().isClientSide()) {
            int burnTime = ForgeHooks.getBurnTime(held, RecipeType.SMELTING);
            if (burnTime > 0) return InteractionResult.SUCCESS;
        }

        if (!this.level().isClientSide() && player instanceof ServerPlayer sp) {
            NetworkHooks.openScreen(sp, this, buf -> buf.writeVarInt(this.getId()));
        }
        return InteractionResult.sidedSuccess(this.level().isClientSide());
    }

    // ─── MenuProvider ──────────────────────────────────────────────────

    public Component getDisplayName() {
        return Component.translatable("entity.overdueoverhauls.furnace_minecart");
    }

    @Nullable
    public AbstractContainerMenu createMenu(int containerId, Inventory playerInv, Player player) {
        return new FurnaceMinecartMenu(containerId, playerInv, this);
    }

    // ─── Tick ──────────────────────────────────────────────────────────

    @Override
    public void tick() {
        super.tick();

        if (!this.level().isClientSide()) {
            // Sync visual facing from registered direction
            Direction regDir = DirectionController.getRegisteredDirection(this);
            if (regDir != this.getVisualFacing()) {
                this.setVisualFacing(regDir);
            }

            tickKineticSmelting();
            tickPushFuel();
            pickUpFuelItems();
            tickHopperExchange();
        } else {
            tickClientParticles();
        }
    }

    // ── Kinetic smelting ───────────────────────────────────────────────

    private void tickKineticSmelting() {
        if (!MinecartOverhaulConfig.ENABLE_KINETIC_SMELTING.get()) return;

        Vec3 motion = this.getDeltaMovement();
        double speedBps = Math.sqrt(motion.x * motion.x + motion.z * motion.z) * 20.0;
        double threshold = MinecartOverhaulConfig.KINETIC_SPEED_THRESHOLD.get();

        // Anti-exploit: check actual displacement every 20 ticks.
        // Prevents smelting when cart bounces against a wall without moving.
        if (this.tickCount % 20 == 0) {
            double dx = this.getX() - kineticCheckX;
            double dz = this.getZ() - kineticCheckZ;
            double displacementBps = Math.sqrt(dx * dx + dz * dz); // distance over 1 second
            kineticStuck = displacementBps < threshold * 0.5;
            kineticCheckX = this.getX();
            kineticCheckZ = this.getZ();
        }

        boolean isMoving = speedBps >= threshold && !kineticStuck;

        ItemStack input = this.items.get(SLOT_INPUT);
        if (input.isEmpty()) {
            setSmeltProgress(0);
            setSmeltingActive(false);
            return;
        }

        Optional<SmeltingRecipe> recipe = this.level().getRecipeManager()
                .getRecipeFor(RecipeType.SMELTING, new SimpleContainer(input), this.level());

        if (recipe.isEmpty()) {
            setSmeltProgress(0);
            setSmeltingActive(false);
            return;
        }

        ItemStack result = recipe.get().getResultItem(this.level().registryAccess());
        if (result.isEmpty()) {
            setSmeltProgress(0);
            setSmeltingActive(false);
            return;
        }

        // Check if we can insert the result into any output slot
        boolean canInsert = canInsertResult(result);

        if (!isMoving || !canInsert) {
            setSmeltingActive(false);
            // Progress preserved but paused
            return;
        }

        // Actively smelting
        setSmeltingActive(true);
        int total = MinecartOverhaulConfig.SMELT_TIME_TICKS.get();
        setSmeltTotal(total);
        int progress = getSmeltProgress() + 1;

        if (progress >= total) {
            // Smelt complete
            setSmeltProgress(0);

            // Save input item type BEFORE shrinking (shrink may empty the stack)
            boolean wasRawOre = isRawOre(input);
            input.shrink(1);

            insertResult(result.copy());

            // Accumulate XP from the smelting recipe (released when
            // output items are taken from the slots, like a real furnace)
            float xp = recipe.get().getExperience();
            if (xp > 0) {
                storedXp += xp;
            }

            // Raw ore bonus: every raw ore smelt has a chance for bonus nuggets
            if (wasRawOre && MinecartOverhaulConfig.ENABLE_RAW_ORE_BONUS.get()) {
                tryRawOreBonus(input, result);
            }
        } else {
            setSmeltProgress(progress);
        }
    }

    private boolean isRawOre(ItemStack stack) {
        if (stack.isEmpty()) return false;
        return stack.is(RAW_MATERIALS_TAG);
    }

    private void tryRawOreBonus(ItemStack originalInput, ItemStack smeltResult) {
        // Determine nugget type from smelt result
        Item nugget = getNuggetForIngot(smeltResult.getItem());
        if (nugget == null) return;

        int min = MinecartOverhaulConfig.RAW_ORE_BONUS_MIN.get();
        int max = MinecartOverhaulConfig.RAW_ORE_BONUS_MAX.get();
        int bonus = min + this.random.nextInt(Math.max(1, max - min + 1));

        ItemStack nuggetStack = new ItemStack(nugget, bonus);
        // Try to insert nuggets; remainder drops
        for (int slot = SLOT_OUTPUT_TL; slot <= SLOT_OUTPUT_BR; slot++) {
            if (nuggetStack.isEmpty()) break;
            ItemStack existing = items.get(slot);
            if (existing.isEmpty()) {
                items.set(slot, nuggetStack.copy());
                nuggetStack = ItemStack.EMPTY;
            } else if (ItemStack.isSameItemSameTags(existing, nuggetStack)
                    && existing.getCount() < existing.getMaxStackSize()) {
                int space = existing.getMaxStackSize() - existing.getCount();
                int transfer = Math.min(space, nuggetStack.getCount());
                existing.grow(transfer);
                nuggetStack.shrink(transfer);
            }
        }
        // If couldn't fit, drop remainder
        if (!nuggetStack.isEmpty()) {
            this.spawnAtLocation(nuggetStack);
        }
    }

    @Nullable
    private static Item getNuggetForIngot(Item ingot) {
        if (ingot == Items.IRON_INGOT) return Items.IRON_NUGGET;
        if (ingot == Items.GOLD_INGOT) return Items.GOLD_NUGGET;
        if (ingot == Items.COPPER_INGOT) return Items.RAW_COPPER; // copper has no nugget in vanilla; give raw copper
        // For modded: try nugget registry lookup
        var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(ingot);
        if (key != null) {
            String path = key.getPath();
            if (path.endsWith("_ingot")) {
                String nuggetPath = path.replace("_ingot", "_nugget");
                var nuggetRL = new net.minecraft.resources.ResourceLocation(key.getNamespace(), nuggetPath);
                if (net.minecraftforge.registries.ForgeRegistries.ITEMS.containsKey(nuggetRL)) {
                    return net.minecraftforge.registries.ForgeRegistries.ITEMS.getValue(nuggetRL);
                }
            }
        }
        return null;
    }

    private boolean canInsertResult(ItemStack result) {
        // Require at least 2 available output slots (room for ingot + potential nuggets)
        int available = 0;
        for (int slot = SLOT_OUTPUT_TL; slot <= SLOT_OUTPUT_BR; slot++) {
            ItemStack existing = items.get(slot);
            if (existing.isEmpty()) {
                available++;
            } else if (ItemStack.isSameItemSameTags(existing, result)
                    && existing.getCount() < existing.getMaxStackSize()) {
                available++;
            }
        }
        return available >= 2;
    }

    private boolean areAllOutputsFull() {
        for (int slot = SLOT_OUTPUT_TL; slot <= SLOT_OUTPUT_BR; slot++) {
            ItemStack s = items.get(slot);
            if (s.isEmpty() || s.getCount() < s.getMaxStackSize()) return false;
        }
        return true;
    }

    private void insertResult(ItemStack result) {
        // Strictly sequential: fill TL completely, then TR, then BL, then BR.
        // Each slot is filled to its max before moving to the next.
        for (int slot = SLOT_OUTPUT_TL; slot <= SLOT_OUTPUT_BR; slot++) {
            if (result.isEmpty()) return;
            ItemStack existing = items.get(slot);
            if (existing.isEmpty()) {
                items.set(slot, result.copy());
                return;
            } else if (ItemStack.isSameItemSameTags(existing, result)) {
                int space = existing.getMaxStackSize() - existing.getCount();
                int transfer = Math.min(space, result.getCount());
                if (transfer > 0) {
                    existing.grow(transfer);
                    result.shrink(transfer);
                    if (result.isEmpty()) return;
                }
            }
            // Slot is full or has a different item — move to next
        }
    }

    // ── Push fuel ──────────────────────────────────────────────────────

    private void tickPushFuel() {
        if (!MinecartOverhaulConfig.ENABLE_PUSH_FUEL_PUSHER.get()) return;

        // Try to consume fuel from push slot
        if (getPushFuel() <= 0) {
            ItemStack fuelStack = items.get(SLOT_PUSH_FUEL);
            if (!fuelStack.isEmpty()) {
                int burnTime = ForgeHooks.getBurnTime(fuelStack, RecipeType.SMELTING);
                if (burnTime > 0) {
                    int scaled = Math.max((int)(burnTime * BlastFurnaceMinecartEntity.BURN_TIME_SCALE), 1);
                    setPushFuel(scaled);
                    setPushMaxFuel(scaled);
                    Item remainder = fuelStack.getItem().getCraftingRemainingItem();
                    fuelStack.shrink(1);
                    if (fuelStack.isEmpty() && remainder != null) {
                        items.set(SLOT_PUSH_FUEL, new ItemStack(remainder));
                    }
                }
            }
        }

        if (isPushFueled()) {
            setPushFuel(getPushFuel() - 1);

            // Determine push direction from movement.
            // Skip update when on an ascending rail — backward slide from
            // gravity should not flip the push direction.
            Vec3 motion = this.getDeltaMovement();
            double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
            if (hSpeed > 0.001 && !DirectionController.isOnAscendingRail(this)) {
                this.pushX = motion.x / hSpeed;
                this.pushZ = motion.z / hSpeed;
            } else if (Math.abs(pushX) < 0.001 && Math.abs(pushZ) < 0.001) {
                // No direction yet — initialize from registered travel direction
                Direction dir = DirectionController.getRegisteredDirection(this);
                this.pushX = dir.getStepX();
                this.pushZ = dir.getStepZ();
            }

            // Apply push force via the TrainManager cruise system
            if (hSpeed < 0.005 && (Math.abs(pushX) > 0.001 || Math.abs(pushZ) > 0.001)) {
                double pushForce = 0.01;
                double len = Math.sqrt(pushX * pushX + pushZ * pushZ);
                if (len > 0.001) {
                    this.setDeltaMovement(
                            (pushX / len) * pushForce,
                            motion.y,
                            (pushZ / len) * pushForce
                    );
                }
            }

            // Set cruise speed for TrainManager
            float pushSpeed = BlastFurnaceMinecartEntity.BASE_ENGINE_BPS;
            // Apply front-of-train penalty: furnace carts are weak at
            // pulling.  When at the rear (pushing) they operate at full
            // efficiency — that's what they're built for.
            if (isFrontOfTrain()) {
                pushSpeed *= (float) MinecartOverhaulConfig.REAR_PUSHER_EFFICIENCY.get().doubleValue();
            }

            CompoundTag data = this.getPersistentData();
            double pushBpt = pushSpeed / 20.0;
            float existing = data.getFloat(TrainManager.CRUISE_SPEED);
            if (pushBpt > existing) {
                data.putFloat(TrainManager.CRUISE_SPEED, (float) pushBpt);
            }
            data.putBoolean(TrainManager.CRUISE_ACTIVE, true);
        } else {
            // No fuel — clear cruise if no passenger driving
            if (this.getFirstPassenger() == null) {
                CompoundTag data = this.getPersistentData();
                // Only clear if this cart set the cruise (don't override BF engine)
                float current = data.getFloat(TrainManager.CRUISE_SPEED);
                if (current <= BlastFurnaceMinecartEntity.BASE_ENGINE_BPS / 20.0 + 0.001) {
                    data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
                    data.putFloat(TrainManager.CRUISE_SPEED, 0f);
                }
            }
        }
    }

    // ── Fuel auto-insert helpers ───────────────────────────────────────

    /**
     * Try to insert a fuel item into the push-fuel slot.  Transfers as many
     * items as will fit (stackable).  Returns true if any items were moved.
     */
    private boolean tryInsertFuel(ItemStack held) {
        ItemStack fuelSlot = items.get(SLOT_PUSH_FUEL);
        if (fuelSlot.isEmpty()) {
            items.set(SLOT_PUSH_FUEL, held.copy());
            held.setCount(0);
            return true;
        } else if (ItemStack.isSameItemSameTags(fuelSlot, held)) {
            int space = fuelSlot.getMaxStackSize() - fuelSlot.getCount();
            if (space > 0) {
                int transfer = Math.min(space, held.getCount());
                fuelSlot.grow(transfer);
                held.shrink(transfer);
                return true;
            }
        }
        return false;
    }

    /**
     * Scan for dropped {@link ItemEntity}s within 1 block that are valid
     * fuel and insert them into the push-fuel slot automatically.
     */
    private void pickUpFuelItems() {
        if (this.tickCount % 4 != 0) return;

        AABB pickupBox = this.getBoundingBox().inflate(1.0, 0.5, 1.0);
        List<ItemEntity> nearbyItems = this.level().getEntitiesOfClass(ItemEntity.class, pickupBox,
                ie -> ie.isAlive() && !ie.getItem().isEmpty());

        for (ItemEntity ie : nearbyItems) {
            ItemStack stack = ie.getItem();
            int burnTime = ForgeHooks.getBurnTime(stack, RecipeType.SMELTING);
            if (burnTime <= 0) continue;

            if (tryInsertFuel(stack)) {
                if (stack.isEmpty()) {
                    ie.discard();
                } else {
                    ie.setItem(stack.copy());
                }
                this.level().playSound(null, this.blockPosition(),
                        SoundEvents.FURNACE_FIRE_CRACKLE,
                        SoundSource.BLOCKS, 1.0f, 1.0f);
            }
        }
    }

    // ── High-speed hopper exchange ─────────────────────────────────────

    /**
     * Speed buffer: actively pushes output items into containers (hoppers,
     * chests, etc.) below the cart's travel path.  At high speeds vanilla
     * hoppers fail to detect the cart — the cart compensates by pushing
     * items itself.  One item per 8-tick sweep, matching vanilla hopper rate.
     */
    private void tickHopperExchange() {
        if (this.tickCount % 8 != 0) return;
        if (areAllOutputsEmpty()) return;

        double dx = this.getX() - this.xo;
        double dz = this.getZ() - this.zo;
        double dist = Math.sqrt(dx * dx + dz * dz);

        // At low speeds, vanilla hoppers work fine — skip the buffer
        if (dist < 0.5) return;

        int steps = Math.max(1, (int) Math.ceil(dist));
        for (int i = 0; i <= steps; i++) {
            double t = steps > 0 ? (double) i / steps : 0;
            double ix = this.xo + dx * t;
            double iz = this.zo + dz * t;
            BlockPos cartPos = BlockPos.containing(ix, this.getY(), iz);

            // Check for a container below (hopper, chest, barrel, etc.)
            BlockPos below = cartPos.below();
            if (this.level().getBlockEntity(below) instanceof Container target) {
                if (pushOutputToContainer(target)) return;
            }
        }
    }

    private boolean areAllOutputsEmpty() {
        for (int slot = SLOT_OUTPUT_TL; slot <= SLOT_OUTPUT_BR; slot++) {
            if (!items.get(slot).isEmpty()) return false;
        }
        return true;
    }

    /**
     * Push one item from the first non-empty output slot into the target
     * container (sequential: TL→TR→BL→BR).  Returns true if transferred.
     */
    private boolean pushOutputToContainer(Container target) {
        for (int slot : SLOTS_OUTPUT) {
            ItemStack stack = this.getItem(slot);
            if (stack.isEmpty()) continue;

            // Try stacking into existing matching slots first
            for (int tSlot = 0; tSlot < target.getContainerSize(); tSlot++) {
                ItemStack tStack = target.getItem(tSlot);
                if (!tStack.isEmpty() && ItemStack.isSameItemSameTags(tStack, stack)
                        && tStack.getCount() < tStack.getMaxStackSize()
                        && target.canPlaceItem(tSlot, stack)) {
                    tStack.grow(1);
                    stack.shrink(1);
                    releaseStoredXp();
                    target.setChanged();
                    return true;
                }
            }
            // Then try empty slots
            for (int tSlot = 0; tSlot < target.getContainerSize(); tSlot++) {
                if (target.getItem(tSlot).isEmpty() && target.canPlaceItem(tSlot, stack)) {
                    ItemStack single = stack.copy();
                    single.setCount(1);
                    target.setItem(tSlot, single);
                    stack.shrink(1);
                    releaseStoredXp();
                    target.setChanged();
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Returns true if this cart is the physically frontmost cart in the
     * train's direction of travel.  Furnace carts at the front are
     * "pulling" — their weakness.
     */
    private boolean isFrontOfTrain() {
        java.util.List<AbstractMinecart> train = TrainManager.getTrainCarts(this);
        if (train.size() <= 1) return false;
        Vec3 travelDir = null;
        for (AbstractMinecart c : train) {
            Vec3 m = c.getDeltaMovement();
            double s = Math.sqrt(m.x * m.x + m.z * m.z);
            if (s > 0.005) {
                travelDir = new Vec3(m.x / s, 0, m.z / s);
                break;
            }
        }
        if (travelDir == null) return false;
        AbstractMinecart frontmost = train.get(0);
        double maxProj = frontmost.getX() * travelDir.x + frontmost.getZ() * travelDir.z;
        for (int i = 1; i < train.size(); i++) {
            AbstractMinecart c = train.get(i);
            double proj = c.getX() * travelDir.x + c.getZ() * travelDir.z;
            if (proj > maxProj) {
                maxProj = proj;
                frontmost = c;
            }
        }
        return frontmost.getUUID().equals(this.getUUID());
    }

    // ── Client particles ───────────────────────────────────────────────

    private void tickClientParticles() {
        if (!this.isSmeltingActive()) return;

        Vec3 motion = this.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.01) return;

        if (this.tickCount % 2 == 0) {
            double px = this.getX() + (this.random.nextDouble() - 0.5) * 0.4;
            double py = this.getY() + 0.8;
            double pz = this.getZ() + (this.random.nextDouble() - 0.5) * 0.4;
            this.level().addParticle(ParticleTypes.LARGE_SMOKE, px, py, pz, 0, 0, 0);
        }
    }

    // ─── NBT ───────────────────────────────────────────────────────────

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY);
        ContainerHelper.loadAllItems(tag, this.items);
        setSmeltProgress(tag.getInt("SmeltProgress"));
        setSmeltTotal(tag.getInt("SmeltTotal"));
        setPushFuel(tag.getInt("PushFuel"));
        setPushMaxFuel(tag.getInt("PushMaxFuel"));
        this.pushX = tag.getDouble("OOPushX");
        this.pushZ = tag.getDouble("OOPushZ");
        this.storedXp = tag.getFloat("StoredXp");
        this.directionLocked = tag.getBoolean("DirectionLocked");
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        ContainerHelper.saveAllItems(tag, this.items);
        tag.putInt("SmeltProgress", getSmeltProgress());
        tag.putInt("SmeltTotal", getSmeltTotal());
        tag.putInt("PushFuel", getPushFuel());
        tag.putInt("PushMaxFuel", getPushMaxFuel());
        tag.putDouble("OOPushX", this.pushX);
        tag.putDouble("OOPushZ", this.pushZ);
        tag.putFloat("StoredXp", this.storedXp);
        tag.putBoolean("DirectionLocked", this.directionLocked);
    }

    // ─── Drops ─────────────────────────────────────────────────────────

    @Override
    public void destroy(net.minecraft.world.damagesource.DamageSource source) {
        this.kill();
        if (this.level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)) {
            this.spawnAtLocation(Items.FURNACE_MINECART);
            for (ItemStack stack : this.items) {
                if (!stack.isEmpty()) {
                    this.spawnAtLocation(stack);
                }
            }
        }
    }

    @Override
    public ItemStack getPickResult() {
        return new ItemStack(Items.FURNACE_MINECART);
    }

    // ════════════════════════════════════════════════════════════════════
    //  WorldlyContainer
    // ════════════════════════════════════════════════════════════════════

    @Override
    public int getContainerSize() {
        return SLOT_COUNT;
    }

    @Override
    public boolean isEmpty() {
        for (ItemStack s : items) {
            if (!s.isEmpty()) return false;
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        return slot >= 0 && slot < items.size() ? items.get(slot) : ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        ItemStack removed = ContainerHelper.removeItem(items, slot, amount);
        // Release stored smelting XP when items are taken from output slots
        if (!removed.isEmpty() && isOutputSlot(slot)) {
            releaseStoredXp();
        }
        return removed;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        ItemStack removed = ContainerHelper.takeItem(items, slot);
        if (!removed.isEmpty() && isOutputSlot(slot)) {
            releaseStoredXp();
        }
        return removed;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot >= 0 && slot < items.size()) {
            items.set(slot, stack);
            if (!stack.isEmpty() && stack.getCount() > this.getMaxStackSize()) {
                stack.setCount(this.getMaxStackSize());
            }
        }
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        if (slot == SLOT_INPUT) return true;
        if (slot == SLOT_PUSH_FUEL) {
            return ForgeHooks.getBurnTime(stack, RecipeType.SMELTING) > 0;
        }
        return false; // output slots
    }

    @Override
    public void setChanged() {}

    @Override
    public boolean stillValid(Player player) {
        return this.isAlive() && this.distanceTo(player) < 8.0;
    }

    @Override
    public void clearContent() {
        this.items.clear();
    }

    // ─── Stored XP helpers ─────────────────────────────────────────────

    private static boolean isOutputSlot(int slot) {
        return slot == SLOT_OUTPUT_TL || slot == SLOT_OUTPUT_TR
            || slot == SLOT_OUTPUT_BL || slot == SLOT_OUTPUT_BR;
    }

    /**
     * Release all stored smelting XP as experience orbs at the cart's
     * position.  Called when items are taken from output slots — same
     * behaviour as a vanilla furnace.
     */
    public void releaseStoredXp() {
        if (this.level().isClientSide() || storedXp <= 0) return;

        int xpAmount = (int) storedXp;
        float frac = storedXp - xpAmount;
        if (frac > 0 && this.random.nextFloat() < frac) {
            xpAmount++;
        }
        if (xpAmount > 0) {
            ExperienceOrb.award(
                    (net.minecraft.server.level.ServerLevel) this.level(),
                    this.position().add(0, 0.5, 0), xpAmount);
        }
        storedXp = 0;
    }

    /** Returns the amount of stored smelting XP (for display or debug). */
    public float getStoredXp() {
        return storedXp;
    }

    // ─── WorldlyContainer sided access ────────────────────────────────

    private static final int[] SLOTS_INPUT = { SLOT_INPUT };
    private static final int[] SLOTS_FUEL = { SLOT_PUSH_FUEL };
    private static final int[] SLOTS_OUTPUT = { SLOT_OUTPUT_TL, SLOT_OUTPUT_TR, SLOT_OUTPUT_BL, SLOT_OUTPUT_BR };

    @Override
    public int[] getSlotsForFace(Direction face) {
        if (face == Direction.UP) return SLOTS_INPUT;
        if (face == Direction.DOWN) return SLOTS_OUTPUT;
        return SLOTS_FUEL; // sides feed fuel
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction face) {
        return canPlaceItem(slot, stack);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction face) {
        // Only allow extraction from output slots
        return slot >= SLOT_OUTPUT_TL && slot <= SLOT_OUTPUT_BR;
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
