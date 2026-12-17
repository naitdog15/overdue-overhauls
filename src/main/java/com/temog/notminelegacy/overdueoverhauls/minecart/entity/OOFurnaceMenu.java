package com.temog.notminelegacy.overdueoverhauls.minecart.entity;

import com.temog.notminelegacy.overdueoverhauls.registry.OOMenus;

import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeType;

/**
 * GUI menu of the fuel-free OO furnace minecart: a smelt input slot, a take-only output slot and
 * the player inventory. There is no fuel slot at all; the cart's own slot 1 stays dead and
 * invisible. Smelting XP is released by the cart's output watcher when the output count drops.
 * <p>
 * Synced data (from {@code OOFurnaceMinecart#dataAccess}): 0 = lit (&gt; 0 while cooking),
 * 1 = lit duration, 2 = cook progress, 3 = cook total.
 */
public class OOFurnaceMenu extends AbstractContainerMenu {

    public static final int DATA_LIT = 0;
    public static final int DATA_PROGRESS = 2;
    public static final int DATA_TOTAL = 3;
    private static final int DATA_COUNT = 4;

    // Menu slot indices (the cart's container indices are SLOT_INPUT / SLOT_RESULT)
    private static final int MENU_INPUT = 0;
    private static final int MENU_OUTPUT = 1;
    private static final int INV_START = 2;
    private static final int INV_END = 29;
    private static final int HOTBAR_END = 38;

    private final Container container;
    private final ContainerData data;
    private final net.minecraft.world.level.Level level;

    /** Client constructor (MenuType factory). */
    public OOFurnaceMenu(int id, Inventory inv) {
        this(id, inv, new SimpleContainer(OOFurnaceMinecart.SLOT_COUNT), new SimpleContainerData(DATA_COUNT));
    }

    /** Server constructor. */
    public OOFurnaceMenu(int id, Inventory inv, Container container, ContainerData data) {
        super(OOMenus.FURNACE_MINECART_MENU.get(), id);
        checkContainerSize(container, OOFurnaceMinecart.SLOT_COUNT);
        checkContainerDataCount(data, DATA_COUNT);
        this.container = container;
        this.data = data;
        this.level = inv.player.level();

        this.addSlot(new Slot(container, OOFurnaceMinecart.SLOT_INPUT, 56, 17));
        this.addSlot(new FurnaceResultSlot(inv.player, container, OOFurnaceMinecart.SLOT_RESULT, 116, 35));
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(inv, col + row * 9 + 9, 8 + col * 18, 84 + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(inv, col, 8 + col * 18, 142));
        }
        this.addDataSlots(data);
    }

    /** True while the cart is cooking (moving at or above the minimum smelt speed). */
    public boolean isLit() {
        return this.data.get(DATA_LIT) > 0;
    }

    public int getProgress() {
        return this.data.get(DATA_PROGRESS);
    }

    public int getTotal() {
        return this.data.get(DATA_TOTAL);
    }

    private boolean isSmeltable(ItemStack stack) {
        return this.level.getRecipeManager()
                .getRecipeFor(RecipeType.SMELTING, new SimpleContainer(stack), this.level).isPresent();
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack copy = ItemStack.EMPTY;
        Slot slot = this.slots.get(index);
        if (slot != null && slot.hasItem()) {
            ItemStack stack = slot.getItem();
            copy = stack.copy();
            if (index == MENU_OUTPUT) {
                if (!this.moveItemStackTo(stack, INV_START, HOTBAR_END, true)) return ItemStack.EMPTY;
                slot.onQuickCraft(stack, copy);
            } else if (index != MENU_INPUT) {
                if (this.isSmeltable(stack)) {
                    if (!this.moveItemStackTo(stack, MENU_INPUT, MENU_INPUT + 1, false)) return ItemStack.EMPTY;
                } else if (index < INV_END) {
                    if (!this.moveItemStackTo(stack, INV_END, HOTBAR_END, false)) return ItemStack.EMPTY;
                } else if (!this.moveItemStackTo(stack, INV_START, INV_END, false)) {
                    return ItemStack.EMPTY;
                }
            } else if (!this.moveItemStackTo(stack, INV_START, HOTBAR_END, false)) {
                return ItemStack.EMPTY;
            }

            if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
            else slot.setChanged();
            if (stack.getCount() == copy.getCount()) return ItemStack.EMPTY;
            slot.onTake(player, stack);
        }
        return copy;
    }

    @Override
    public boolean stillValid(Player player) {
        return this.container.stillValid(player);
    }
}
