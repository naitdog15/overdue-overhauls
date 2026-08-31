package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.temog.notminelegacy.overdueoverhauls.registry.OOMenus;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.common.ForgeHooks;

/**
 * Server-side container for the Furnace Minecart kinetic smelter GUI.
 * <p>
 * Slots:
 * <ul>
 *   <li>0 = Smelt input</li>
 *   <li>1-4 = Output 2x2 (TL, TR, BL, BR)</li>
 *   <li>5 = Push fuel</li>
 * </ul>
 */
public class FurnaceMinecartMenu extends AbstractContainerMenu {

    private final Container container;
    private final ContainerData data;
    private final int entityId;

    // ─── Data indices ──────────────────────────────────────────────────
    public static final int DATA_SMELT_PROGRESS = 0;
    public static final int DATA_SMELT_TOTAL = 1;
    public static final int DATA_PUSH_FUEL = 2;
    public static final int DATA_PUSH_MAX_FUEL = 3;
    public static final int DATA_SMELTING_ACTIVE = 4;
    public static final int DATA_COUNT = 5;

    // ─── Server constructor ────────────────────────────────────────────

    public FurnaceMinecartMenu(int containerId, Inventory playerInv, OOFurnaceMinecart cart) {
        super(OOMenus.FURNACE_MINECART_MENU.get(), containerId);
        this.container = cart;
        this.entityId = cart.getId();

        // Sync entity data → container data
        this.data = new ContainerData() {
            @Override
            public int get(int index) {
                return switch (index) {
                    case DATA_SMELT_PROGRESS -> cart.getSmeltProgress();
                    case DATA_SMELT_TOTAL -> cart.getSmeltTotal();
                    case DATA_PUSH_FUEL -> cart.getPushFuel();
                    case DATA_PUSH_MAX_FUEL -> cart.getPushMaxFuel();
                    case DATA_SMELTING_ACTIVE -> cart.isSmeltingActive() ? 1 : 0;
                    default -> 0;
                };
            }

            @Override
            public void set(int index, int value) {
                switch (index) {
                    case DATA_SMELT_PROGRESS -> cart.setSmeltProgress(value);
                    case DATA_SMELT_TOTAL -> cart.setSmeltTotal(value);
                    case DATA_PUSH_FUEL -> cart.setPushFuel(value);
                    case DATA_PUSH_MAX_FUEL -> cart.setPushMaxFuel(value);
                    case DATA_SMELTING_ACTIVE -> cart.setSmeltingActive(value != 0);
                }
            }

            @Override
            public int getCount() {
                return DATA_COUNT;
            }
        };

        addDataSlots(this.data);
        buildSlots(playerInv);
    }

    // ─── Client constructor (from network) ─────────────────────────────

    public static FurnaceMinecartMenu fromNetwork(int containerId, Inventory playerInv, FriendlyByteBuf buf) {
        int entId = buf.readVarInt();
        return new FurnaceMinecartMenu(containerId, playerInv, entId);
    }

    /** Client-side constructor with a dummy container. */
    private FurnaceMinecartMenu(int containerId, Inventory playerInv, int entityId) {
        super(OOMenus.FURNACE_MINECART_MENU.get(), containerId);
        this.container = new SimpleContainer(OOFurnaceMinecart.SLOT_COUNT);
        this.data = new SimpleContainerData(DATA_COUNT);
        this.entityId = entityId;

        addDataSlots(this.data);
        buildSlots(playerInv);
    }

    private void buildSlots(Inventory playerInv) {
        // Slot 0: Smelt input  — GUI coord (56, 17)
        this.addSlot(new Slot(container, OOFurnaceMinecart.SLOT_INPUT, 56, 17));

        // Slots 1-4: Output 2x2 — output-only slots
        this.addSlot(new OutputSlot(container, OOFurnaceMinecart.SLOT_OUTPUT_TL, 111, 26));
        this.addSlot(new OutputSlot(container, OOFurnaceMinecart.SLOT_OUTPUT_TR, 129, 26));
        this.addSlot(new OutputSlot(container, OOFurnaceMinecart.SLOT_OUTPUT_BL, 111, 44));
        this.addSlot(new OutputSlot(container, OOFurnaceMinecart.SLOT_OUTPUT_BR, 129, 44));

        // Slot 5: Push fuel — bottom-left
        this.addSlot(new FuelSlot(container, OOFurnaceMinecart.SLOT_PUSH_FUEL, 9, 52));

        // Player inventory (3 rows of 9)
        for (int row = 0; row < 3; ++row) {
            for (int col = 0; col < 9; ++col) {
                this.addSlot(new Slot(playerInv, col + row * 9 + 9, 8 + col * 18, 84 + row * 18));
            }
        }

        // Player hotbar (9 slots)
        for (int col = 0; col < 9; ++col) {
            this.addSlot(new Slot(playerInv, col, 8 + col * 18, 142));
        }
    }

    // ─── Data accessors for Screen ─────────────────────────────────────

    public int getSmeltProgress() { return data.get(DATA_SMELT_PROGRESS); }
    public int getSmeltTotal() { return Math.max(1, data.get(DATA_SMELT_TOTAL)); }
    public int getPushFuel() { return data.get(DATA_PUSH_FUEL); }
    public int getPushMaxFuel() { return Math.max(1, data.get(DATA_PUSH_MAX_FUEL)); }
    public boolean isSmeltingActive() { return data.get(DATA_SMELTING_ACTIVE) != 0; }

    // ─── AbstractContainerMenu overrides ───────────────────────────────

    @Override
    public boolean stillValid(Player player) {
        Entity e = player.level().getEntity(entityId);
        return e instanceof OOFurnaceMinecart cart && cart.stillValid(player);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack result = ItemStack.EMPTY;
        Slot slot = this.slots.get(index);
        if (slot == null || !slot.hasItem()) return result;

        ItemStack current = slot.getItem();
        result = current.copy();

        int cartSlots = OOFurnaceMinecart.SLOT_COUNT; // 6
        int invStart = cartSlots;
        int invEnd = invStart + 36;

        if (index < cartSlots) {
            // Moving FROM cart TO player inventory
            if (!this.moveItemStackTo(current, invStart, invEnd, true)) {
                return ItemStack.EMPTY;
            }
        } else {
            // Moving FROM player TO cart
            // Is it fuel?
            if (ForgeHooks.getBurnTime(current, RecipeType.SMELTING) > 0) {
                // Try fuel slot first, then input
                if (!this.moveItemStackTo(current, OOFurnaceMinecart.SLOT_PUSH_FUEL, OOFurnaceMinecart.SLOT_PUSH_FUEL + 1, false)) {
                    if (!this.moveItemStackTo(current, OOFurnaceMinecart.SLOT_INPUT, OOFurnaceMinecart.SLOT_INPUT + 1, false)) {
                        return ItemStack.EMPTY;
                    }
                }
            } else {
                // Non-fuel goes to input
                if (!this.moveItemStackTo(current, OOFurnaceMinecart.SLOT_INPUT, OOFurnaceMinecart.SLOT_INPUT + 1, false)) {
                    return ItemStack.EMPTY;
                }
            }
        }

        if (current.isEmpty()) {
            slot.set(ItemStack.EMPTY);
        } else {
            slot.setChanged();
        }

        if (current.getCount() == result.getCount()) {
            return ItemStack.EMPTY;
        }

        slot.onTake(player, current);
        return result;
    }

    // ─── Inner slot classes ────────────────────────────────────────────

    /** Output-only slot: players can take but not place. */
    private static class OutputSlot extends Slot {
        public OutputSlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return false;
        }
    }

    /** Fuel-only slot: only accepts items with burn time. */
    private static class FuelSlot extends Slot {
        public FuelSlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return ForgeHooks.getBurnTime(stack, RecipeType.SMELTING) > 0;
        }
    }
}
