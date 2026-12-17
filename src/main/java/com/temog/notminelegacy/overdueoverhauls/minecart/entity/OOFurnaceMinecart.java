package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.google.common.collect.Maps;
import com.mojang.datafixers.util.Pair;
import com.mojang.logging.LogUtils;
import com.temog.notminelegacy.overdueoverhauls.minecart.DirectionController;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.MotionGovernorFinalizer;
import com.temog.notminelegacy.overdueoverhauls.minecart.physics.OOGovernorHolder;
import com.temog.notminelegacy.overdueoverhauls.registry.OOEntities;

import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Vec3i;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.StackedContents;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StackedContentsCompatible;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FurnaceBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.items.IItemHandlerModifiable;
import net.minecraftforge.items.wrapper.SidedInvWrapper;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * OO Furnace Minecart v3, "motion is the fuel".
 * <p>
 * A plain wagon (no push, no cruise writes, vanilla-style friction) that smelts on a
 * <b>distance clock</b> and needs no fuel at all: one vanilla 200-tick smelt per
 * {@code blocksPerSmelt} blocks of rail travel, never faster than {@code maxSmeltRate} cook-ticks
 * per server tick, and only while the cart's horizontal speed is at least {@code minSmeltSpeed}
 * blocks per second. Slower or stopped, the progress freezes (it is kept, not lost).
 * <p>
 * The inventory keeps the vanilla furnace slot layout (input, fuel, result) but the fuel slot is
 * dead: nothing can be placed in it, and its GUI ({@link OOFurnaceMenu}) shows no fuel slot at all,
 * only input, output and a cart + flame icon lit while cooking. Smelting XP is banked and released
 * by a slot-2 watcher.
 * <p>
 * Saves from the old kinetic smelter, the vanilla furnace minecart, the earlier fuel-burning v2
 * and fresh carts all load through one path; anything that was fuel (a stack in slot 1, the old
 * engine fuel, vanilla {@code Fuel}) and any overflow is refunded once through
 * {@link #flushPendingRefund()}.
 */
public class OOFurnaceMinecart extends AbstractMinecart
        implements WorldlyContainer, StackedContentsCompatible, OOGovernorHolder {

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

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final double MAX_BPT = 64.0 / 20.0;

    private static final Map<RailShape, Pair<Vec3i, Vec3i>> EXITS =
            Util.make(Maps.newEnumMap(RailShape.class), OOMinecartUtil::populateExits);

    // ─── Slots (vanilla furnace layout) ────────────────────────────────
    public static final int SLOT_INPUT = 0;
    public static final int SLOT_FUEL = 1;
    public static final int SLOT_RESULT = 2;
    public static final int SLOT_COUNT = 3;

    // ─── NBT / migration constants ─────────────────────────────────────
    public static final int NBT_VERSION = 2;
    public static final int LEGACY_SLOT_COUNT = 6;
    /** Old engine fuel ticks were vanilla burn ticks times this scale. (Read only, for the refund.) */
    public static final double LEGACY_PUSH_BURN_SCALE = 0.15;
    /** One coal in a vanilla furnace minecart gave this many fuel ticks. */
    public static final int VANILLA_FUEL_PER_COAL = 3600;
    public static final int MAX_LIT_TICKS = 32000;
    /** One coal is this many cook-ticks (vanilla burn ticks), for refunding old engine fuel. */
    public static final int COAL_COOK_TICKS = 1600;
    /** Flame gauge value reported while the cart is cooking (the GUI only needs lit/unlit). */
    private static final int GAUGE_LIT = 100;

    // ─── Distance-clock path guard ─────────────────────────────────────
    /** Absolute ceiling for a counted per-tick path: top cart speed plus slack. */
    public static final double PATH_ABS_MAX = MAX_BPT + 0.5;
    public static final double PATH_SLACK = 0.5;
    public static final double PATH_VEL_FACTOR = 1.5;

    // ─── Synched data ──────────────────────────────────────────────────
    /** True while the cart is cooking this tick (display LIT, particles). */
    private static final EntityDataAccessor<Boolean> DATA_SMELTING =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.BOOLEAN);
    /** Visual facing direction (synced to client for display block FACING). */
    private static final EntityDataAccessor<Integer> DATA_FACING =
            SynchedEntityData.defineId(OOFurnaceMinecart.class, EntityDataSerializers.INT);

    // ─── Server-side state (persisted in NBT) ──────────────────────────
    private NonNullList<ItemStack> items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY);
    /** True while the cart cooked on the last server tick (drives the flame gauge and LIT). */
    private boolean cookingNow;
    /** Cook progress of the current item, in cook-ticks. */
    private float cookingProgress;
    /** Smelting XP waiting to be released when the output is taken. */
    private float storedXp;
    /** Recipe the current progress belongs to; progress resets when it changes. */
    @Nullable
    private ResourceLocation progressRecipeId;
    /** Cooking time of the current recipe (for the menu arrow). */
    private int cookingTotal = 200;

    /** Items that did not fit the new layout on load; spawned once by {@link #flushPendingRefund()}. */
    private final List<ItemStack> pendingRefund = new ArrayList<>();
    /** Old engine cruise value this cart owned, to clear once, or -1. */
    private float legacyCruiseOwned = -1f;

    // ─── Transient state ───────────────────────────────────────────────
    /** Slot-2 count at the end of the last tick, or -1 before it is known. */
    private int lastOutputCount = -1;
    private boolean pathSeeded;

    // ─── Recipe lookup (cached; reused container, no per-tick allocation) ─
    private final RecipeManager.CachedCheck<Container, SmeltingRecipe> recipeCheck =
            RecipeManager.createCheck(RecipeType.SMELTING);
    private final SimpleContainer recipeContainer = new SimpleContainer(1);

    /** GUI sync: [lit time, lit duration, cook progress, cook total]; lit reads "full" while cooking. */
    private final ContainerData dataAccess = new ContainerData() {
        @Override
        public int get(int index) {
            return switch (index) {
                case 0 -> cookingNow ? GAUGE_LIT : 0;
                case 1 -> GAUGE_LIT;
                case 2 -> Math.round(cookingProgress);
                case 3 -> cookingTotal;
                default -> 0;
            };
        }

        @Override
        public void set(int index, int value) {
            // server-authoritative; the menu never writes back
        }

        @Override
        public int getCount() {
            return 4;
        }
    };

    // ─── Forge capability ──────────────────────────────────────────────
    // Built in Direction.values() order so facing.ordinal() indexes the right handler.
    private LazyOptional<IItemHandlerModifiable>[] itemHandlers =
            SidedInvWrapper.create(this, Direction.values());

    /** Supplementaries wrench: suppress the GUI when held so the rotation handler takes over. */
    private static final ResourceLocation WRENCH_ID = new ResourceLocation("supplementaries", "wrench");

    // ─── Constructors ──────────────────────────────────────────────────

    public OOFurnaceMinecart(EntityType<? extends AbstractMinecart> type, Level level) {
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
        this.entityData.define(DATA_SMELTING, false);
        this.entityData.define(DATA_FACING, Direction.SOUTH.get2DDataValue());
    }

    public Direction getVisualFacing() {
        return Direction.from2DDataValue(this.entityData.get(DATA_FACING));
    }

    public void setVisualFacing(Direction dir) {
        this.entityData.set(DATA_FACING, dir.get2DDataValue());
    }

    // ─── Test / tool accessors ─────────────────────────────────────────

    /** True while the cart is cooking (the synced flag). */
    public boolean isSmeltingActive() { return this.entityData.get(DATA_SMELTING); }

    /** True when the cart cooked on its last server tick (server side). */
    public boolean isCookingNow() { return this.cookingNow; }

    public float getCookingProgress() { return this.cookingProgress; }
    public void setCookingProgress(float v) { this.cookingProgress = Float.isFinite(v) ? Math.max(0f, v) : 0f; }

    public int getCookingTotal() { return this.cookingTotal; }

    /** Returns the amount of stored smelting XP. */
    public float getStoredXp() { return this.storedXp; }
    public void setStoredXp(float v) { this.storedXp = Float.isFinite(v) ? Math.max(0f, v) : 0f; }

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
                .setValue(FurnaceBlock.LIT, this.isSmeltingActive());
    }

    @Override
    public ItemStack getPickResult() {
        return new ItemStack(Items.FURNACE_MINECART);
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

    // ─── Interaction ───────────────────────────────────────────────────

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        // Sneaking right-click is reserved for chain linking
        if (player.isShiftKeyDown()) return InteractionResult.PASS;

        ItemStack held = player.getItemInHand(hand);

        // Wrench: no GUI, the rotation handler in MinecartInteractionHandler takes over
        if (!held.isEmpty() && WRENCH_ID.equals(ForgeRegistries.ITEMS.getKey(held.getItem()))) {
            return InteractionResult.SUCCESS;
        }

        if (!this.level().isClientSide()) {
            player.openMenu(new SimpleMenuProvider(
                    (id, inv, p) -> new OOFurnaceMenu(id, inv, this, this.dataAccess),
                    this.getDisplayName()));
        }
        return InteractionResult.sidedSuccess(this.level().isClientSide());
    }

    // ─── Tick ──────────────────────────────────────────────────────────

    /**
     * Counted path of one tick. A path above the velocity-relative limit, below 0 or NaN
     * counts as 0 (teleports, coupling snaps and glitch moves never cook).
     */
    public static double countedPath(double path, double vBefore, double vAfter) {
        double limit = Math.min(PATH_ABS_MAX, PATH_VEL_FACTOR * Math.max(vBefore, vAfter) + PATH_SLACK);
        // NaN in any input makes one of these comparisons false and returns 0.
        return (path >= 0.0 && path <= limit) ? path : 0.0;
    }

    @Override
    public void tick() {
        if (this.level().isClientSide()) {
            super.tick();
            tickClientParticles();
            return;
        }

        // 1. Deferred migration refund (idempotent)
        if (hasPendingMigration()) {
            flushPendingRefund();
        }
        // The fuel slot is dead: anything that ends up there (a command, another mod) is ejected
        ItemStack stray = this.items.get(SLOT_FUEL);
        if (!stray.isEmpty()) {
            this.items.set(SLOT_FUEL, ItemStack.EMPTY);
            this.spawnAtLocation(stray);
        }

        // 2. Speed and position before the move
        Vec3 before = this.getDeltaMovement();
        double vBefore = Math.sqrt(before.x * before.x + before.z * before.z);
        double startX = this.getX();
        double startZ = this.getZ();

        // 3. Vanilla rail movement and the OO train code
        super.tick();
        if (this.isRemoved()) return;

        // 4. XP watcher: a drop in the result count since last tick releases the banked XP
        int outputNow = this.items.get(SLOT_RESULT).getCount();
        if (this.lastOutputCount < 0) {
            this.lastOutputCount = outputNow;
        } else if (outputNow < this.lastOutputCount) {
            releaseStoredXp();
        }

        // 5. Distance clock
        Vec3 after = this.getDeltaMovement();
        double vAfter = Math.sqrt(after.x * after.x + after.z * after.z);
        double path = 0.0;
        if (this.pathSeeded && this.isOnRails()) {
            path = countedPath(Math.hypot(this.getX() - startX, this.getZ() - startZ), vBefore, vAfter);
        }
        this.pathSeeded = true;

        double step = 0.0;
        if (path > 0.0) {
            step = Math.min(path * (200.0 / MinecartOverhaulConfig.FURNACE_BLOCKS_PER_SMELT.get()),
                    MinecartOverhaulConfig.FURNACE_MAX_SMELT_RATE.get());
        }
        boolean smelting = false;
        if (step > 0.0 && Math.max(vBefore, vAfter) * 20.0 >= MinecartOverhaulConfig.FURNACE_MIN_SMELT_SPEED.get()) {
            smelting = runFurnace((float) step);
        }
        this.cookingNow = smelting;

        // 6. Synced state
        if (smelting != this.entityData.get(DATA_SMELTING)) {
            this.entityData.set(DATA_SMELTING, smelting);
        }
        // Facing follows travel only while rolling; at rest a wrench turn holds
        if (vAfter > 0.01) {
            Direction reg = DirectionController.getRegisteredDirection(this);
            if (reg != this.getVisualFacing()) {
                this.setVisualFacing(reg);
            }
        }

        // 7. Remember the result count for the next watcher compare
        this.lastOutputCount = this.items.get(SLOT_RESULT).getCount();

        // 8. Crackle
        if (smelting && this.random.nextFloat() < 0.1f) {
            this.level().playSound(null, this.getX(), this.getY(), this.getZ(),
                    SoundEvents.FURNACE_FIRE_CRACKLE, SoundSource.BLOCKS,
                    0.4f, 0.9f + this.random.nextFloat() * 0.2f);
        }
    }

    /** One fast-enough moving tick of the furnace rule, {@code step} cook-ticks; true when it cooked. */
    private boolean runFurnace(float step) {
        ItemStack input = this.items.get(SLOT_INPUT);

        SmeltingRecipe recipe = null;
        if (!input.isEmpty()) {
            this.recipeContainer.setItem(0, input);
            Optional<SmeltingRecipe> found = this.recipeCheck.getRecipeFor(this.recipeContainer, this.level());
            this.recipeContainer.setItem(0, ItemStack.EMPTY);
            recipe = found.orElse(null);
        }

        // Progress belongs to one recipe: empty input, no recipe or a different recipe restarts it
        if (recipe == null) {
            this.cookingProgress = 0f;
            this.progressRecipeId = null;
        } else {
            ResourceLocation id = recipe.getId();
            if (this.progressRecipeId == null) {
                this.progressRecipeId = id;
            } else if (!this.progressRecipeId.equals(id)) {
                this.progressRecipeId = id;
                this.cookingProgress = 0f;
            }
            this.cookingTotal = Math.max(1, recipe.getCookingTime());
        }

        if (recipe == null || !canSmelt(recipe)) return false;

        this.cookingProgress += step;
        if (this.cookingProgress >= this.cookingTotal) {
            completeSmelt(recipe, input);
            this.cookingProgress = Math.max(0f, this.cookingProgress - this.cookingTotal); // keep the overshoot
        }
        return true;
    }

    private boolean canSmelt(SmeltingRecipe recipe) {
        ItemStack result = recipe.getResultItem(this.level().registryAccess());
        if (result.isEmpty()) return false;
        ItemStack out = this.items.get(SLOT_RESULT);
        if (out.isEmpty()) return true;
        if (!ItemStack.isSameItemSameTags(out, result)) return false;
        int total = out.getCount() + result.getCount();
        return total <= this.getMaxStackSize() && total <= out.getMaxStackSize();
    }

    private void completeSmelt(SmeltingRecipe recipe, ItemStack input) {
        ItemStack result = recipe.getResultItem(this.level().registryAccess());
        ItemStack out = this.items.get(SLOT_RESULT);
        if (out.isEmpty()) {
            this.items.set(SLOT_RESULT, result.copy());
        } else {
            out.grow(result.getCount());
        }
        input.shrink(1);
        float xp = recipe.getExperience();
        if (xp > 0f) {
            this.storedXp += xp;
        }
    }

    // ── Client particles ───────────────────────────────────────────────

    private void tickClientParticles() {
        if (!this.isSmeltingActive()) return;

        Vec3 motion = this.getDeltaMovement();
        double hSpeed = Math.sqrt(motion.x * motion.x + motion.z * motion.z);
        if (hSpeed < 0.01) return;

        if (this.random.nextInt(4) == 0) {
            double px = this.getX() + (this.random.nextDouble() - 0.5) * 0.4;
            double py = this.getY() + 0.8;
            double pz = this.getZ() + (this.random.nextDouble() - 0.5) * 0.4;
            this.level().addParticle(ParticleTypes.LARGE_SMOKE, px, py, pz, 0, 0, 0);
        }
    }

    // ─── NBT ───────────────────────────────────────────────────────────

    /** True while a refund or a stale-cruise clear is waiting for {@link #flushPendingRefund()}. */
    public boolean hasPendingMigration() {
        return !this.pendingRefund.isEmpty() || this.legacyCruiseOwned >= 0f;
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);

        // Assign-not-append: a repeated load never adds to an earlier one
        this.items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY);
        this.pendingRefund.clear();
        this.legacyCruiseOwned = -1f;
        this.cookingNow = false;
        this.cookingProgress = 0f;
        this.storedXp = 0f;
        this.progressRecipeId = null;
        this.cookingTotal = 200;
        this.lastOutputCount = -1;

        int version = tag.getInt("OOFurnaceVer");
        boolean v2 = version >= NBT_VERSION;
        if (version > NBT_VERSION) {
            LOGGER.warn("[OO] Furnace minecart {} has save version {} (newer than {}); reading it as version {}",
                    this.getUUID(), version, NBT_VERSION, NBT_VERSION);
        }

        // Raw decode of the Items list (the vanilla bulk loader is deliberately not used)
        int limit = v2 ? SLOT_COUNT : LEGACY_SLOT_COUNT;
        ItemStack[] raw = new ItemStack[limit];
        ListTag list = tag.getList("Items", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            int slot = entry.getByte("Slot") & 255;
            ItemStack stack = ItemStack.of(entry);
            if (stack.isEmpty()) {
                LOGGER.warn("[OO] Furnace minecart {}: skipped an unknown or empty item in slot {}", this.getUUID(), slot);
                continue;
            }
            if (slot >= limit || raw[slot] != null) {
                this.pendingRefund.add(stack);
            } else {
                raw[slot] = stack;
            }
        }

        if (v2) {
            for (int i = 0; i < SLOT_COUNT; i++) {
                if (raw[i] == null) continue;
                // The fuel slot is dead now: a stack saved there is refunded, never kept
                if (i == SLOT_FUEL) this.pendingRefund.add(raw[i]);
                else this.items.set(i, raw[i]);
            }
            // LitTime / LitDuration from earlier saves are ignored
            this.cookingProgress = tag.getFloat("CookTime");
            if (tag.contains("OOLegacyCruiseOwned")) {
                this.legacyCruiseOwned = tag.getFloat("OOLegacyCruiseOwned");
            }
            ListTag refund = tag.getList("OOPendingRefund", Tag.TAG_COMPOUND);
            for (int i = 0; i < refund.size(); i++) {
                ItemStack stack = ItemStack.of(refund.getCompound(i));
                if (!stack.isEmpty()) this.pendingRefund.add(stack);
            }
        } else {
            readLegacy(tag, raw);
        }

        // Both paths
        float xp = tag.getFloat("StoredXp");
        this.storedXp = Float.isFinite(xp) ? Math.max(0f, xp) : 0f;
        if (!Float.isFinite(this.cookingProgress) || this.cookingProgress < 0f) this.cookingProgress = 0f;
        if (!Float.isFinite(this.legacyCruiseOwned)) this.legacyCruiseOwned = -1f;
        this.progressRecipeId = tag.contains("SmeltKey", Tag.TAG_STRING)
                ? ResourceLocation.tryParse(tag.getString("SmeltKey")) : null;
        this.lastOutputCount = this.items.get(SLOT_RESULT).getCount();
    }

    /** Old kinetic-smelter, vanilla-swap and fresh tags: one path. */
    private void readLegacy(CompoundTag tag, ItemStack[] raw) {
        // slot 0 -> input
        if (raw[0] != null) this.items.set(SLOT_INPUT, raw[0]);

        // slot 5 (old push fuel) -> refunded (the fuel slot is dead)
        if (raw[5] != null) this.pendingRefund.add(raw[5]);

        // slots 1-4 (old 2x2 output) -> result slot, same item+tags only; the rest is refunded
        for (int slot = 1; slot <= 4; slot++) {
            ItemStack stack = raw[slot];
            if (stack == null) continue;
            ItemStack out = this.items.get(SLOT_RESULT);
            if (out.isEmpty()) {
                int n = Math.min(stack.getCount(), stack.getMaxStackSize());
                this.items.set(SLOT_RESULT, stack.split(n));
            } else if (ItemStack.isSameItemSameTags(out, stack)) {
                int n = Math.min(out.getMaxStackSize() - out.getCount(), stack.getCount());
                if (n > 0) {
                    out.grow(n);
                    stack.shrink(n);
                }
            }
            if (!stack.isEmpty()) this.pendingRefund.add(stack);
        }

        // Vanilla furnace-minecart fuel -> coal, refunded
        int fuelTicks = Mth.clamp(tag.getInt("Fuel"), 0, MAX_LIT_TICKS);
        if (fuelTicks > 0) {
            this.pendingRefund.add(new ItemStack(Items.COAL, Mth.ceil(fuelTicks / (double) VANILLA_FUEL_PER_COAL)));
        }

        // Cook progress rescaled onto the 200-tick scale
        int total = tag.contains("SmeltTotal") ? Math.max(1, tag.getInt("SmeltTotal")) : 200;
        int progress = Mth.clamp(tag.getInt("SmeltProgress"), 0, total);
        this.cookingProgress = progress * 200f / total;

        // Old engine fuel -> the equivalent coal (1600 cook-ticks each), refunded
        int lit = scaleLegacyFuel(tag.getInt("PushFuel"));
        if (lit > 0) {
            this.pendingRefund.add(new ItemStack(Items.COAL, Mth.ceil(lit / (double) COAL_COOK_TICKS)));
        }

        // Engine cruise value this cart wrote, cleared on the first tick if still unchanged
        if (tag.contains("OOCruiseOwned")) {
            this.legacyCruiseOwned = tag.getFloat("OOCruiseOwned");
        }
    }

    /** Old engine fuel ticks back to cook-ticks, clamped to 0..MAX_LIT_TICKS without int overflow. */
    private static int scaleLegacyFuel(int legacyTicks) {
        long scaled = Math.round(legacyTicks / LEGACY_PUSH_BURN_SCALE);
        return (int) Math.max(0L, Math.min((long) MAX_LIT_TICKS, scaled));
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("OOFurnaceVer", NBT_VERSION);
        ContainerHelper.saveAllItems(tag, this.items);
        tag.putFloat("CookTime", this.cookingProgress);
        tag.putFloat("StoredXp", this.storedXp);
        if (this.progressRecipeId != null) tag.putString("SmeltKey", this.progressRecipeId.toString());
        if (!this.pendingRefund.isEmpty()) {
            ListTag refund = new ListTag();
            for (ItemStack stack : this.pendingRefund) {
                if (!stack.isEmpty()) refund.add(stack.save(new CompoundTag()));
            }
            tag.put("OOPendingRefund", refund);
        }
        if (this.legacyCruiseOwned >= 0f) tag.putFloat("OOLegacyCruiseOwned", this.legacyCruiseOwned);
    }

    /**
     * Spawns the pending refund once (copy, clear, spawn) and clears the stale engine cruise
     * this cart owned. Server only; safe to call repeatedly.
     */
    public void flushPendingRefund() {
        if (this.level().isClientSide()) return;

        if (!this.pendingRefund.isEmpty()) {
            List<ItemStack> refund = new ArrayList<>(this.pendingRefund);
            this.pendingRefund.clear();
            for (ItemStack stack : refund) {
                if (!stack.isEmpty()) this.spawnAtLocation(stack);
            }
        }
        if (this.legacyCruiseOwned >= 0f) {
            CompoundTag data = this.getPersistentData();
            if (Math.abs(data.getFloat(TrainManager.CRUISE_SPEED) - this.legacyCruiseOwned) < 1e-4f) {
                data.putBoolean(TrainManager.CRUISE_ACTIVE, false);
                data.putFloat(TrainManager.CRUISE_SPEED, 0f);
            }
            this.legacyCruiseOwned = -1f;
        }
    }

    // ─── Drops ─────────────────────────────────────────────────────────

    @Override
    public void destroy(DamageSource source) {
        if (!this.level().isClientSide()) {
            this.flushPendingRefund();
            this.releaseStoredXp();
            // Contents always drop (vanilla container carts drop them in remove() too).
            // Clear after dropping so remove() cannot drop them twice.
            if (!this.isEmpty()) {
                Containers.dropContents(this.level(), this, this);
                this.clearContent();
            }
            if (this.level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)) {
                ItemStack cart = new ItemStack(Items.FURNACE_MINECART);
                if (this.hasCustomName()) {
                    cart.setHoverName(this.getCustomName());
                }
                this.spawnAtLocation(cart);
            }
        }
        this.kill();
    }

    /** /kill, discard and other destroying removals: never lose contents, refunds or XP. Nothing on unload. */
    @Override
    public void remove(Entity.RemovalReason reason) {
        if (!this.level().isClientSide() && reason.shouldDestroy() && !this.isRemoved()) {
            this.flushPendingRefund();
            this.releaseStoredXp();
            if (!this.isEmpty()) {
                Containers.dropContents(this.level(), this, this);
                this.clearContent();
            }
        }
        super.remove(reason);
    }

    // ─── Stored XP ─────────────────────────────────────────────────────

    /**
     * Releases all banked smelting XP as experience orbs at the cart (vanilla rounding), then
     * zeroes it. Called by the slot-2 watcher, destroy, remove(KILLED) and dropReplacementLoot.
     */
    public void releaseStoredXp() {
        if (!(this.level() instanceof ServerLevel serverLevel) || !(this.storedXp > 0f)) return;

        int amount = Mth.floor(this.storedXp);
        float frac = Mth.frac(this.storedXp);
        if (frac != 0f && this.random.nextFloat() < frac) {
            amount++;
        }
        this.storedXp = 0f;
        if (amount > 0) {
            ExperienceOrb.award(serverLevel, this.position().add(0, 0.5, 0), amount);
        }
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
        for (ItemStack s : this.items) {
            if (!s.isEmpty()) return false;
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        return slot >= 0 && slot < this.items.size() ? this.items.get(slot) : ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        return ContainerHelper.removeItem(this.items, slot, amount);
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        return ContainerHelper.takeItem(this.items, slot);
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot >= 0 && slot < this.items.size()) {
            this.items.set(slot, stack);
            if (!stack.isEmpty() && stack.getCount() > this.getMaxStackSize()) {
                stack.setCount(this.getMaxStackSize());
            }
        }
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        // The fuel slot is dead (motion is the fuel) and the result slot is output only
        return slot == SLOT_INPUT;
    }

    @Override
    public void setChanged() {}

    @Override
    public boolean stillValid(Player player) {
        return this.isAlive() && player.distanceToSqr(this) <= 64.0;
    }

    @Override
    public void clearContent() {
        // NonNullList.clear() would empty the list itself; reset the slots instead
        for (int i = 0; i < this.items.size(); i++) {
            this.items.set(i, ItemStack.EMPTY);
        }
    }

    @Override
    public void fillStackedContents(StackedContents contents) {
        for (ItemStack stack : this.items) {
            contents.accountStack(stack);
        }
    }

    // ─── WorldlyContainer sided access (the fuel slot is never exposed) ───

    private static final int[] SLOTS_UP = { SLOT_INPUT };
    private static final int[] SLOTS_DOWN = { SLOT_RESULT };
    private static final int[] SLOTS_SIDE = {};

    @Override
    public int[] getSlotsForFace(Direction face) {
        if (face == Direction.UP) return SLOTS_UP;
        if (face == Direction.DOWN) return SLOTS_DOWN;
        return SLOTS_SIDE;
    }

    @Override
    public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction face) {
        return canPlaceItem(slot, stack);
    }

    @Override
    public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction face) {
        // Only the result comes out through a face
        return slot == SLOT_RESULT;
    }

    // ─── Forge capabilities ───────────────────────────────────────────

    @Override
    @Nonnull
    public <T> LazyOptional<T> getCapability(@Nonnull Capability<T> cap, @Nullable Direction facing) {
        if (this.isAlive() && facing != null && cap == ForgeCapabilities.ITEM_HANDLER) {
            return itemHandlers[facing.ordinal()].cast();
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
        this.itemHandlers = SidedInvWrapper.create(this, Direction.values());
    }
}
