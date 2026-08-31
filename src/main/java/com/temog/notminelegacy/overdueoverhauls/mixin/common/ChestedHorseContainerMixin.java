package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import com.temog.notminelegacy.overdueoverhauls.horse.ChestedHorseContainerAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.horse.AbstractChestedHorse;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;

/**
 * Adds ender-chest / shulker-box container state to donkeys and mules. Pure state
 * + persistence only — equip/shear/swap gameplay logic lives in
 * {@code overdueoverhauls.events.DonkeyChestHandler}, matching how the existing
 * wooden/variant chest feature is split.
 *
 * <p>Vanilla's own {@code hasChest()} stays the single source of truth for whether
 * the chest-bag geometry renders at all ({@code ChestedHorseModel} only shows the
 * bag boxes when {@code hasChest()} is true) — so donkeys equip an ender chest or
 * shulker box by toggling {@code hasChest()} on exactly like a vanilla chest (via
 * the existing {@code getSlot(499)} accessor), then this mixin's container-type
 * field records which of the three kinds ("plain/variant chest", "ender chest",
 * "shulker box") it actually is. The vanilla 15-slot chest cargo inventory that
 * comes along for the ride in ender/shulker mode is simply never surfaced to the
 * player (DonkeyChestHandler routes interaction to a different menu entirely), so
 * it stays permanently empty rather than becoming an orphaned/inaccessible stash.
 */
@Mixin(AbstractChestedHorse.class)
public abstract class ChestedHorseContainerMixin extends AbstractHorse implements ChestedHorseContainerAccess {

    @Unique
    private static final EntityDataAccessor<Integer> OVERDUEOVERHAULS_CONTAINER_TYPE =
            SynchedEntityData.defineId(AbstractChestedHorse.class, EntityDataSerializers.INT);
    @Unique
    private static final EntityDataAccessor<Integer> OVERDUEOVERHAULS_SHULKER_COLOR =
            SynchedEntityData.defineId(AbstractChestedHorse.class, EntityDataSerializers.INT);

    @Unique
    private static final String OVERDUEOVERHAULS_CONTAINER_TYPE_TAG = "OverdueOverhaulsContainerType";
    @Unique
    private static final String OVERDUEOVERHAULS_SHULKER_COLOR_TAG = "OverdueOverhaulsShulkerColor";
    @Unique
    private static final String OVERDUEOVERHAULS_SHULKER_ITEMS_TAG = "OverdueOverhaulsShulkerItems";
    @Unique
    private static final int OVERDUEOVERHAULS_SHULKER_SLOTS = 27;

    @Unique
    @Nullable
    private SimpleContainer overdueoverhauls$shulkerInventory;

    protected ChestedHorseContainerMixin(EntityType<? extends AbstractHorse> entityType, Level level) {
        super(entityType, level);
    }

    @Inject(method = "defineSynchedData", at = @At("TAIL"))
    private void overdueoverhauls$defineContainerData(CallbackInfo ci) {
        this.entityData.define(OVERDUEOVERHAULS_CONTAINER_TYPE, CONTAINER_NONE);
        this.entityData.define(OVERDUEOVERHAULS_SHULKER_COLOR, -1);
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void overdueoverhauls$saveContainerData(CompoundTag tag, CallbackInfo ci) {
        tag.putInt(OVERDUEOVERHAULS_CONTAINER_TYPE_TAG, overdueoverhauls$getContainerType());
        tag.putInt(OVERDUEOVERHAULS_SHULKER_COLOR_TAG, overdueoverhauls$getShulkerColor());
        if (overdueoverhauls$shulkerInventory != null) {
            ListTag items = new ListTag();
            for (int i = 0; i < overdueoverhauls$shulkerInventory.getContainerSize(); i++) {
                ItemStack stack = overdueoverhauls$shulkerInventory.getItem(i);
                if (!stack.isEmpty()) {
                    CompoundTag slotTag = new CompoundTag();
                    slotTag.putByte("Slot", (byte) i);
                    stack.save(slotTag);
                    items.add(slotTag);
                }
            }
            tag.put(OVERDUEOVERHAULS_SHULKER_ITEMS_TAG, items);
        }
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void overdueoverhauls$readContainerData(CompoundTag tag, CallbackInfo ci) {
        overdueoverhauls$setContainerType(tag.getInt(OVERDUEOVERHAULS_CONTAINER_TYPE_TAG));
        overdueoverhauls$setShulkerColor(
                tag.contains(OVERDUEOVERHAULS_SHULKER_COLOR_TAG) ? tag.getInt(OVERDUEOVERHAULS_SHULKER_COLOR_TAG) : -1);
        if (overdueoverhauls$getContainerType() == CONTAINER_SHULKER_BOX
                && tag.contains(OVERDUEOVERHAULS_SHULKER_ITEMS_TAG)) {
            SimpleContainer inventory = overdueoverhauls$getOrCreateShulkerInventory();
            ListTag items = tag.getList(OVERDUEOVERHAULS_SHULKER_ITEMS_TAG, 10);
            for (int i = 0; i < items.size(); i++) {
                CompoundTag slotTag = items.getCompound(i);
                int slot = slotTag.getByte("Slot") & 255;
                if (slot < inventory.getContainerSize()) {
                    inventory.setItem(slot, ItemStack.of(slotTag));
                }
            }
        }
    }

    @Override
    public int overdueoverhauls$getContainerType() {
        return this.entityData.get(OVERDUEOVERHAULS_CONTAINER_TYPE);
    }

    @Override
    public void overdueoverhauls$setContainerType(int type) {
        this.entityData.set(OVERDUEOVERHAULS_CONTAINER_TYPE, type);
        if (type != CONTAINER_SHULKER_BOX) {
            overdueoverhauls$shulkerInventory = null;
        }
    }

    @Override
    public int overdueoverhauls$getShulkerColor() {
        return this.entityData.get(OVERDUEOVERHAULS_SHULKER_COLOR);
    }

    @Override
    public void overdueoverhauls$setShulkerColor(int color) {
        this.entityData.set(OVERDUEOVERHAULS_SHULKER_COLOR, color);
    }

    @Override
    @Nullable
    public SimpleContainer overdueoverhauls$getShulkerInventory() {
        return overdueoverhauls$shulkerInventory;
    }

    @Override
    public SimpleContainer overdueoverhauls$getOrCreateShulkerInventory() {
        if (overdueoverhauls$shulkerInventory == null) {
            overdueoverhauls$shulkerInventory = new SimpleContainer(OVERDUEOVERHAULS_SHULKER_SLOTS);
        }
        return overdueoverhauls$shulkerInventory;
    }

    @Override
    public void overdueoverhauls$clearShulkerInventory() {
        overdueoverhauls$shulkerInventory = null;
    }
}
