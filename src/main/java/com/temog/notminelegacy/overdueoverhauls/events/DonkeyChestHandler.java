package com.temog.notminelegacy.overdueoverhauls.events;

import com.temog.notminelegacy.compat.DonkeyChestBridge;
import com.temog.notminelegacy.overdueoverhauls.horse.ChestedHorseContainerAccess;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.animal.horse.AbstractChestedHorse;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.Tags;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.fml.ModList;

/**
 * QOL overhaul: chest management on donkeys and mules (vanilla offers no way to
 * remove or exchange an equipped chest short of killing the animal), extended to
 * cover ender chests and shulker boxes as full alternative container kinds.
 *
 * <p><b>Shears</b> on a chested/containered donkey/mule (wolf-armor style,
 * mirroring {@code ShibaWolfArmorHandler}): drops whatever is equipped — cargo +
 * shell for a plain/variant chest, a bare ender chest (it never carries contents
 * of its own), or a shulker box with its contents embedded in the dropped item's
 * NBT exactly like vanilla shulker boxes — un-equips via the public
 * {@code getSlot(499)} accessor, damages the shears and plays the shear sound.
 * Shears on a donkey with nothing equipped are untouched — the event is not
 * cancelled, so generic/vanilla interaction behaviour proceeds.
 *
 * <p><b>Fresh equip</b> of an ender chest or shulker box onto a chestless tamed
 * donkey/mule mirrors Quark's own wooden-chest equip (which remains untouched and
 * handles plain/variant chests as before): toggles vanilla's {@code hasChest()} on
 * via the same accepted {@code getSlot(499)} path so the chest-bag geometry
 * renders, then records the container kind via {@link ChestedHorseContainerAccess}.
 *
 * <p><b>Container swap</b>: right-clicking an already-containered donkey/mule with
 * a different equippable container (vanilla/variant wooden chest, ender chest, or
 * shulker box) exchanges it. Same-category chest-for-a-different-chest stays
 * shell-only (cargo preserved, unchanged behaviour). Any other combination is a
 * full swap: the old container (and its own contents, per its own rules) drops,
 * then the held item is equipped fresh. Holding an identical container (an ender
 * chest over an ender chest, or a same-colour shulker box over a same-colour
 * shulker box) is a deliberate no-op, matching vanilla's own "can't merge two
 * shulker boxes" behaviour — but the interaction is still consumed on both sides
 * (the client can't read server-only state), so it never falls through to a mount.
 *
 * <p><b>Opening the container</b>: shift-right-click on a tamed adult opens the
 * relevant screen — vanilla's own horse-inventory screen for a plain/variant
 * chest (untouched), the interacting player's own ender chest for ender-chest
 * mode, or this donkey's own 27-slot inventory for shulker-box mode. Both new
 * menus are opened before vanilla's {@code openCustomInventoryScreen} ever runs
 * (this handler cancels the interact event first), so no mixin is needed there.
 *
 * <p><b>Module boundary</b>: this class never references Building Bridges. Its
 * shears/swap logic just serializes and restores whatever {@link ItemStack} was
 * equipped — it doesn't need to know what a "variant" chest even is. The one place
 * it touches an external format is {@link DonkeyChestBridge#QUARK_DONK_CHEST_KEY},
 * Quark's own persistent-NBT key for its variant chests — read from NML (shared
 * with Building Bridges the same way), never imported from Building Bridges
 * directly. Building Bridges independently watches the exact same public
 * interaction event to render the wooden-variant overlay and re-sync it — it is
 * never told to do so from here. The ender-chest/shulker-box overlays render
 * straight off {@link ChestedHorseContainerAccess}'s own synced entity data
 * (vanilla's own entity tracking, not a custom packet), via this module's own
 * {@code OverdueOverhaulsClientEvents} render layer.
 */
public final class DonkeyChestHandler {

    /** Chest inventory slots are 2..16, exposed publicly as getSlot(500+i), i=0..14. */
    private static final int CHEST_SLOT_COUNT = 15;

    private DonkeyChestHandler() {}

    public static void register() {
        MinecraftForge.EVENT_BUS.register(DonkeyChestHandler.class);
    }

    @SubscribeEvent
    public static void onChestedHorseInteract(PlayerInteractEvent.EntityInteractSpecific event) {
        if (!(event.getTarget() instanceof AbstractChestedHorse horse) || !isDonkeyOrMule(horse)) return;

        Player player = event.getEntity();
        ItemStack held = event.getItemStack();
        boolean serverSide = event.getSide() == LogicalSide.SERVER;

        // Vanilla routes secondary-use (crouch) on tamed adults to the inventory
        // screen. For a plain/variant chest that's still vanilla's own screen; for
        // our two container kinds we open our own menu instead and never let
        // vanilla's screen run at all.
        if (!horse.isBaby() && horse.isTamed() && player.isSecondaryUseActive()) {
            int type = containerType(horse);
            if (type != ChestedHorseContainerAccess.CONTAINER_NONE) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.sidedSuccess(!serverSide));
                if (serverSide) openContainerMenu(horse, player, type);
            }
            return;
        }

        if (!horse.hasChest()) {
            // Fresh equip of an ender chest / shulker box. Quark's own wooden-chest
            // equip is a separate mechanic and is untouched.
            if (horse.isTamed() && !horse.isVehicle() && tryEquipFreshContainer(horse, player, held)) {
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.sidedSuccess(!serverSide));
            }
            return; // no chest and nothing of ours to equip → generic behaviour
        }

        // ── Shears: remove whatever is equipped ──────────────────────────
        if (held.is(Items.SHEARS)) {
            event.setCanceled(true);
            event.setCancellationResult(InteractionResult.sidedSuccess(!serverSide));
            if (serverSide) {
                removeContainer(horse, player, held, event.getHand());
            }
            return;
        }

        // ── Different container: swap the equipped shell ─────────────────
        if (!isContainerItem(held) || !horse.isTamed() || horse.isVehicle()) return;

        // Consume on both sides (conditions above are all synced); the server
        // decides whether the container actually differs.
        event.setCanceled(true);
        event.setCancellationResult(InteractionResult.sidedSuccess(!serverSide));
        if (!serverSide) return;
        trySwapContainer(horse, player, held);
    }

    // ------------------------------------------------------------------
    // Fresh equip (chestless donkey)
    // ------------------------------------------------------------------

    private static boolean tryEquipFreshContainer(AbstractChestedHorse horse, Player player, ItemStack held) {
        if (held.is(Items.ENDER_CHEST)) {
            horse.getSlot(499).set(new ItemStack(Items.CHEST)); // setChest(true) + createInventory()
            containerAccess(horse).overdueoverhauls$setContainerType(ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST);
            consumeAndSound(horse, player, held);
            return true;
        }
        if (isShulkerBox(held)) {
            horse.getSlot(499).set(new ItemStack(Items.CHEST));
            equipShulker(horse, held);
            consumeAndSound(horse, player, held);
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Swap (already containered donkey)
    // ------------------------------------------------------------------

    private static void trySwapContainer(AbstractChestedHorse horse, Player player, ItemStack held) {
        int currentType = containerType(horse);

        if (currentType == ChestedHorseContainerAccess.CONTAINER_NONE
                && (held.is(Items.CHEST) || held.is(Tags.Items.CHESTS_WOODEN))) {
            // Same-category wooden/vanilla chest shell swap — cargo preserved (unchanged behaviour).
            ItemStack current = readStoredChest(horse);
            if (current.is(held.getItem())) return; // same shell → deliberate no-op
            horse.spawnAtLocation(current);
            writeStoredChest(horse, held);
            consumeAndSound(horse, player, held);
            return;
        }

        if (isNoOpReplace(horse, currentType, held)) return;

        // Any other combination — cross-category, or a different-coloured shulker box —
        // is a full swap: drop whatever is equipped now (with its own contents), then
        // equip the held item fresh.
        dropCurrentContainer(horse);
        equipFreshContainer(horse, held);
        consumeAndSound(horse, player, held);
    }

    private static boolean isNoOpReplace(AbstractChestedHorse horse, int currentType, ItemStack held) {
        if (currentType == ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST) {
            return held.is(Items.ENDER_CHEST);
        }
        if (currentType == ChestedHorseContainerAccess.CONTAINER_SHULKER_BOX && isShulkerBox(held)) {
            return shulkerColorId(held) == containerAccess(horse).overdueoverhauls$getShulkerColor();
        }
        return false;
    }

    private static void equipFreshContainer(AbstractChestedHorse horse, ItemStack held) {
        if (held.is(Items.CHEST) || held.is(Tags.Items.CHESTS_WOODEN)) {
            writeStoredChest(horse, held);
        } else if (held.is(Items.ENDER_CHEST)) {
            containerAccess(horse).overdueoverhauls$setContainerType(ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST);
        } else if (isShulkerBox(held)) {
            equipShulker(horse, held);
        }
    }

    private static void equipShulker(AbstractChestedHorse horse, ItemStack held) {
        ChestedHorseContainerAccess access = containerAccess(horse);
        access.overdueoverhauls$setContainerType(ChestedHorseContainerAccess.CONTAINER_SHULKER_BOX);
        access.overdueoverhauls$setShulkerColor(shulkerColorId(held));
        loadShulkerContents(horse, held);
    }

    // ------------------------------------------------------------------
    // Shears removal
    // ------------------------------------------------------------------

    private static void removeContainer(AbstractChestedHorse horse, Player player, ItemStack shears, InteractionHand hand) {
        dropCurrentContainer(horse);
        horse.getSlot(499).set(ItemStack.EMPTY); // setChest(false) + createInventory()
        shears.hurtAndBreak(1, player, p -> p.broadcastBreakEvent(hand));
        horse.playSound(SoundEvents.SHEEP_SHEAR, 1.0f, 1.0f);
    }

    /**
     * Drops whatever is currently equipped — cargo + shell for a plain/variant
     * chest, a bare ender chest, or a shulker box with its contents folded into
     * the dropped item's NBT — and resets the container-kind state to NONE.
     * Leaves {@code hasChest()} untouched; callers decide whether to un-equip
     * (shears) or immediately re-equip something else (swap).
     */
    private static void dropCurrentContainer(AbstractChestedHorse horse) {
        ChestedHorseContainerAccess access = containerAccess(horse);
        switch (access.overdueoverhauls$getContainerType()) {
            case ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST -> horse.spawnAtLocation(Items.ENDER_CHEST);
            case ChestedHorseContainerAccess.CONTAINER_SHULKER_BOX -> {
                horse.spawnAtLocation(buildShulkerItemStack(access));
                access.overdueoverhauls$clearShulkerInventory();
            }
            default -> {
                // Drop cargo first — un-equipping shrinks the inventory to 2 slots and
                // would silently delete anything left in slots 2..16.
                for (int i = 0; i < CHEST_SLOT_COUNT; i++) {
                    SlotAccess slot = horse.getSlot(500 + i);
                    ItemStack stack = slot.get();
                    if (!stack.isEmpty()) {
                        horse.spawnAtLocation(stack.copy());
                        slot.set(ItemStack.EMPTY);
                    }
                }
                horse.spawnAtLocation(readStoredChest(horse));
                horse.getPersistentData().remove(DonkeyChestBridge.QUARK_DONK_CHEST_KEY);
            }
        }
        access.overdueoverhauls$setContainerType(ChestedHorseContainerAccess.CONTAINER_NONE);
        access.overdueoverhauls$setShulkerColor(-1);
    }

    // ------------------------------------------------------------------
    // Menu opening (shift-right-click)
    // ------------------------------------------------------------------

    private static void openContainerMenu(AbstractChestedHorse horse, Player player, int type) {
        if (type == ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST) {
            player.openMenu(new SimpleMenuProvider(
                    (id, inv, p) -> ChestMenu.threeRows(id, inv, p.getEnderChestInventory()),
                    Component.translatable("container.enderchest")));
        } else if (type == ChestedHorseContainerAccess.CONTAINER_SHULKER_BOX) {
            SimpleContainer inventory = containerAccess(horse).overdueoverhauls$getOrCreateShulkerInventory();
            player.openMenu(new SimpleMenuProvider(
                    (id, inv, p) -> ChestMenu.threeRows(id, inv, inventory),
                    Component.translatable("container.shulkerBox")));
        }
    }

    // ------------------------------------------------------------------
    // Shulker box content transfer (mirrors capybara_uam's Capybara loadShulkerContents /
    // buildShulkerItemStack — contents travel with the item's NBT, not scattered)
    // ------------------------------------------------------------------

    private static void loadShulkerContents(AbstractChestedHorse horse, ItemStack shulkerStack) {
        CompoundTag blockEntityTag = BlockItem.getBlockEntityData(shulkerStack);
        SimpleContainer inventory = containerAccess(horse).overdueoverhauls$getOrCreateShulkerInventory();
        if (blockEntityTag != null) {
            NonNullList<ItemStack> items = NonNullList.withSize(inventory.getContainerSize(), ItemStack.EMPTY);
            ContainerHelper.loadAllItems(blockEntityTag, items);
            for (int i = 0; i < items.size(); i++) {
                inventory.setItem(i, items.get(i));
            }
        }
    }

    private static ItemStack buildShulkerItemStack(ChestedHorseContainerAccess access) {
        int colorId = access.overdueoverhauls$getShulkerColor();
        Block block = ShulkerBoxBlock.getBlockByColor(colorId < 0 ? null : DyeColor.byId(colorId));
        ItemStack stack = new ItemStack(block);
        SimpleContainer inventory = access.overdueoverhauls$getShulkerInventory();
        if (inventory != null) {
            NonNullList<ItemStack> items = NonNullList.withSize(inventory.getContainerSize(), ItemStack.EMPTY);
            boolean hasItems = false;
            for (int i = 0; i < items.size(); i++) {
                ItemStack slot = inventory.getItem(i);
                items.set(i, slot);
                if (!slot.isEmpty()) hasItems = true;
            }
            if (hasItems) {
                CompoundTag blockEntityTag = new CompoundTag();
                ContainerHelper.saveAllItems(blockEntityTag, items);
                BlockItem.setBlockEntityData(stack, BlockEntityType.SHULKER_BOX, blockEntityTag);
            }
        }
        return stack;
    }

    private static int shulkerColorId(ItemStack shulkerStack) {
        DyeColor color = ShulkerBoxBlock.getColorFromItem(shulkerStack.getItem());
        return color == null ? -1 : color.getId();
    }

    // ------------------------------------------------------------------
    // Plain/variant chest storage (unchanged from the original wooden-chest-only feature)
    // ------------------------------------------------------------------

    /**
     * The item the horse is actually wearing: the stack Quark (or the swap above)
     * recorded in persistent NBT, or a vanilla chest. A stored stack whose item no
     * longer exists (source mod removed) deserializes empty → vanilla chest.
     */
    private static ItemStack readStoredChest(AbstractChestedHorse horse) {
        CompoundTag tag = horse.getPersistentData().getCompound(DonkeyChestBridge.QUARK_DONK_CHEST_KEY);
        if (!tag.isEmpty()) {
            ItemStack stored = ItemStack.of(tag);
            if (!stored.isEmpty()) return stored;
        }
        return new ItemStack(Items.CHEST);
    }

    private static void writeStoredChest(AbstractChestedHorse horse, ItemStack held) {
        if (held.is(Items.CHEST)) {
            horse.getPersistentData().remove(DonkeyChestBridge.QUARK_DONK_CHEST_KEY);
        } else {
            // Same storage format as Quark's VariantChestsModule, so Quark's own
            // death-drop restoration keeps working for swapped-in chests.
            ItemStack copy = held.copy();
            copy.setCount(1);
            horse.getPersistentData().put(DonkeyChestBridge.QUARK_DONK_CHEST_KEY, copy.save(new CompoundTag()));
        }
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------

    private static int containerType(AbstractChestedHorse horse) {
        return containerAccess(horse).overdueoverhauls$getContainerType();
    }

    private static ChestedHorseContainerAccess containerAccess(AbstractChestedHorse horse) {
        return (ChestedHorseContainerAccess) horse;
    }

    private static boolean isShulkerBox(ItemStack stack) {
        return stack.getItem() instanceof BlockItem blockItem && blockItem.getBlock() instanceof ShulkerBoxBlock;
    }

    private static boolean isContainerItem(ItemStack stack) {
        return stack.is(Items.CHEST) || stack.is(Tags.Items.CHESTS_WOODEN)
                || stack.is(Items.ENDER_CHEST) || isShulkerBox(stack);
    }

    private static void consumeAndSound(AbstractChestedHorse horse, Player player, ItemStack held) {
        if (!player.getAbilities().instabuild) held.shrink(1);
        horse.playSound(SoundEvents.DONKEY_CHEST, 1.0f,
                (horse.getRandom().nextFloat() - horse.getRandom().nextFloat()) * 0.2f + 1.0f);
    }

    private static boolean isDonkeyOrMule(AbstractChestedHorse horse) {
        return horse.getType() == EntityType.DONKEY || horse.getType() == EntityType.MULE;
    }

    /**
     * Death-drop parity when Quark is absent: Quark normally swaps the dropped
     * vanilla chest back into the stored variant itself; without Quark the only
     * way a variant got equipped is the swap above, so restore it here instead.
     * Gated to avoid double-handling next to Quark's own listener. Ender chest and
     * shulker box drops are already correct as native LivingEntity.dropEquipment
     * never runs container-specific logic — death goes through
     * {@link #onChestedHorseDeathContainer} instead.
     */
    @SubscribeEvent
    public static void onChestedHorseDrops(LivingDropsEvent event) {
        if (ModList.get().isLoaded("quark")) return;
        if (!(event.getEntity() instanceof AbstractChestedHorse horse) || !isDonkeyOrMule(horse)) return;
        if (containerType(horse) != ChestedHorseContainerAccess.CONTAINER_NONE) return;
        CompoundTag tag = horse.getPersistentData().getCompound(DonkeyChestBridge.QUARK_DONK_CHEST_KEY);
        if (tag.isEmpty()) return;
        ItemStack stored = ItemStack.of(tag);
        if (stored.isEmpty()) return;
        for (ItemEntity drop : event.getDrops()) {
            ItemStack stack = drop.getItem();
            if (stack.is(Items.CHEST) && stack.getCount() == 1) {
                drop.setItem(stored.copy());
                return;
            }
        }
    }

    /**
     * Death while an ender chest or shulker box is equipped: vanilla's own
     * {@code AbstractChestedHorse.dropEquipment()} just spawns a bare
     * {@code Blocks.CHEST} whenever {@code hasChest()} is true, regardless of what
     * we're actually representing. Swap that single dropped chest for the correct
     * item (embedding shulker contents), mirroring the shears-removal drop.
     */
    @SubscribeEvent
    public static void onChestedHorseDeathContainer(LivingDropsEvent event) {
        if (!(event.getEntity() instanceof AbstractChestedHorse horse) || !isDonkeyOrMule(horse)) return;
        ChestedHorseContainerAccess access = containerAccess(horse);
        int type = access.overdueoverhauls$getContainerType();
        if (type == ChestedHorseContainerAccess.CONTAINER_NONE) return;
        ItemStack replacement = type == ChestedHorseContainerAccess.CONTAINER_ENDER_CHEST
                ? new ItemStack(Items.ENDER_CHEST)
                : buildShulkerItemStack(access);
        for (ItemEntity drop : event.getDrops()) {
            ItemStack stack = drop.getItem();
            if (stack.is(Items.CHEST) && stack.getCount() == 1) {
                drop.setItem(replacement);
                return;
            }
        }
    }
}
