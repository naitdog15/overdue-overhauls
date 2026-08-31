package com.temog.notminelegacy.overdueoverhauls.mixin.common;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.temog.notminelegacy.overdueoverhauls.compat.SupplementariesCompat;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Prevents painted paintings (those with an assigned variant) from being
 * inserted into the Easel Does It container when Supplementaries is present.
 * <p>
 * The Easel mod uses a container GUI with an input slot (slot 0) where
 * blank paintings go in and painted paintings come out. This mixin intercepts
 * {@link AbstractContainerMenu#clicked} at HEAD to block attempts to place a
 * painting that already has a variant back into that input slot — via normal
 * click, shift-click from inventory, hotbar swap, and drag craft. A TAIL
 * safety pass also ejects any painted painting that somehow slipped into the
 * input slot, preventing bypasses from unusual click sequences.
 */
@Mixin(AbstractContainerMenu.class)
public abstract class EaselPaintingLockMixin {

    /** Fully-qualified class name of the Easel Does It menu (no compile dep). */
    @Unique
    private static final String EASEL_MENU_CLASS =
            "com.dolthhaven.easeldoesit.common.inventory.EaselMenu";

    /** Easel input slot index. */
    @Unique
    private static final int INPUT_SLOT = 0;

    /**
     * First player-inventory slot index inside the EaselMenu.
     * Slots 0 = input, 1 = result, 2–28 = main inv, 29–37 = hotbar.
     */
    @Unique
    private static final int PLAYER_INV_START = 2;

    @Inject(method = "clicked", at = @At("HEAD"), cancellable = true)
    private void temog$blockPaintedPaintingInEasel(int slotId, int button,
            ClickType clickType, Player player, CallbackInfo ci) {

        if (!SupplementariesCompat.isLoaded()) return;

        // Fast class-name check — only applies inside the Easel menu
        if (!this.getClass().getName().equals(EASEL_MENU_CLASS)) return;

        AbstractContainerMenu self = (AbstractContainerMenu) (Object) this;
        boolean block = false;

        switch (clickType) {
            case PICKUP:
                // Normal click on the input slot with a painted painting on the cursor
                if (slotId == INPUT_SLOT && temog$isPaintedPainting(self.getCarried())) {
                    block = true;
                }
                break;

            case QUICK_MOVE:
                // Shift-click from player inventory — Easel routes paintings to slot 0
                // Only block from player inventory (slots 2+), not from
                // input (0) or result (1) slots which should remain freely usable.
                if (slotId >= PLAYER_INV_START && slotId < self.slots.size()) {
                    ItemStack stack = self.getSlot(slotId).getItem();
                    if (temog$isPaintedPainting(stack)) {
                        block = true;
                    }
                }
                break;

            case SWAP:
                // Number-key swap targeting the input slot
                if (slotId == INPUT_SLOT && button >= 0 && button < 9) {
                    ItemStack hotbarStack = player.getInventory().getItem(button);
                    if (temog$isPaintedPainting(hotbarStack)) {
                        block = true;
                    }
                }
                break;

            case QUICK_CRAFT:
                // Drag-crafting can still target slot 0 via multi-step clicks.
                if (temog$isPaintedPainting(self.getCarried())) {
                    block = true;
                }
                break;

            default:
                break;
        }

        if (block) {
            ci.cancel();
        }
    }

    @Inject(method = "clicked", at = @At("TAIL"))
    private void temog$sanitizeEaselInputAfterClick(int slotId, int button,
            ClickType clickType, Player player, CallbackInfo ci) {

        if (!SupplementariesCompat.isLoaded()) return;
        if (!this.getClass().getName().equals(EASEL_MENU_CLASS)) return;
        if (player.level().isClientSide) return;

        AbstractContainerMenu self = (AbstractContainerMenu) (Object) this;
        if (INPUT_SLOT < 0 || INPUT_SLOT >= self.slots.size()) return;

        Slot input = self.getSlot(INPUT_SLOT);
        ItemStack inSlot = input.getItem();
        if (!temog$isPaintedPainting(inSlot)) return;

        ItemStack rejected = inSlot.copy();
        input.set(ItemStack.EMPTY);

        if (self.getCarried().isEmpty()) {
            self.setCarried(rejected);
        } else if (!player.addItem(rejected)) {
            player.drop(rejected, false);
        }

        self.broadcastChanges();
    }

    /**
     * Returns {@code true} if the given stack is a painting with a stored
     * variant (i.e. it has already been assigned a painting on an Easel).
     */
    @Unique
    private static boolean temog$isPaintedPainting(ItemStack stack) {
        if (!stack.is(Items.PAINTING)) return false;
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains("EntityTag")) return false;
        return tag.getCompound("EntityTag").contains("variant");
    }
}
