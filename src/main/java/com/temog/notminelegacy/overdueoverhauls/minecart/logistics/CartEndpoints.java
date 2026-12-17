package com.temog.notminelegacy.overdueoverhauls.minecart.logistics;

import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoHold;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoKind;
import com.temog.notminelegacy.overdueoverhauls.minecart.cargo.CargoRules;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOChestMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOHopperMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOMinecartUtil;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ForgeHooks;

/**
 * What a hopper cart's neighbours accept, and the no-dupe transaction that moves one item.
 * Server thread only.
 */
public final class CartEndpoints {

    private CartEndpoints() {}

    /** Stack classes. An item that is both smeltable and fuel is SMELTABLE. */
    public enum Cls { IGNITER, SMELTABLE, FUEL, PLAIN }

    /** Reused smelting lookup; goes by recipe id, so a /reload is safe. */
    private static final RecipeManager.CachedCheck<Container, SmeltingRecipe> SMELT_CHECK =
            RecipeManager.createCheck(RecipeType.SMELTING);
    private static final SimpleContainer SMELT_PROBE = new SimpleContainer(1);

    // ── Classification ─────────────────────────────────────────────────

    public static boolean isIgniter(ItemStack stack) {
        return TntIgnition.isIgniter(stack);
    }

    public static Cls classify(ItemStack stack, Level level) {
        if (stack.isEmpty()) return Cls.PLAIN;
        if (MinecartOverhaulConfig.LOGISTICS_TNT_PRIMING.get() && TntIgnition.isIgniter(stack)) return Cls.IGNITER;
        if (OOMinecartUtil.isGuiOnlyFuelStack(stack)) return Cls.PLAIN; // after the igniter check: flint and steel is damageable
        if (isSmeltable(stack, level)) return Cls.SMELTABLE;
        if (isFuel(stack)) return Cls.FUEL;
        return Cls.PLAIN;
    }

    private static boolean isSmeltable(ItemStack stack, Level level) {
        ItemStack probe = stack.copy();
        probe.setCount(1);
        SMELT_PROBE.setItem(0, probe);
        try {
            return SMELT_CHECK.getRecipeFor(SMELT_PROBE, level).isPresent();
        } finally {
            SMELT_PROBE.setItem(0, ItemStack.EMPTY);
        }
    }

    private static boolean isFuel(ItemStack stack) {
        return ForgeHooks.getBurnTime(stack, RecipeType.SMELTING) > 0
                && !OOMinecartUtil.isGuiOnlyFuelStack(stack);
    }

    // ── Acceptance (push) ──────────────────────────────────────────────

    /**
     * Whether {@code neighbour} would take one item of {@code stack} from {@code h}.
     * TNT and everything unlisted never accept here (TNT is primed only by {@link TntIgnition}).
     */
    public static boolean accepts(OOHopperMinecart h, AbstractMinecart neighbour, boolean isFrontNeighbour,
                                  ItemStack stack, Cls cls) {
        if (stack.isEmpty() || cls == Cls.IGNITER) return false;
        if (neighbour instanceof OOFurnaceMinecart) {
            if (isPulledFrom(h, neighbour, stack)) return false;
            return furnaceSlot(neighbour, stack, cls) >= 0;
        }
        if (neighbour instanceof BlastFurnaceMinecartEntity bf) {
            return cls == Cls.FUEL && bf.canAcceptAutoFuel(stack);
        }
        if (neighbour instanceof OOChestMinecart) {
            return containerSlot((Container) neighbour, stack) >= 0;
        }
        if (neighbour instanceof OOHopperMinecart nh) {
            boolean coupledOnward = isFrontNeighbour ? TrainManager.hasFrontLink(nh) : TrainManager.hasBackLink(nh);
            if (!coupledOnward) return false;
            // Never hand anything straight back to the hopper it came from while travel is unchanged
            // (any item type, so two or more types cannot cycle); a reversal re-opens the route.
            if (nh.getUUID().equals(h.getLastReceivedFrom())
                    && h.isLastReceivedFromBehind() == isBehind(h, nh, h.getDeltaMovement())) {
                return false;
            }
            return containerSlot(nh, stack) >= 0;
        }
        if (neighbour instanceof OORideableMinecart rc) {
            // Cargo: the single offered neighbour is BEHIND the hopper by its travel vector, so no direction test here;
            // never back into the cart this hopper just pulled the same item from.
            if (!CargoRules.enabled()) return false;
            if (isPulledFrom(h, rc, stack)) return false;
            return rc.getCargo().canInsertItem(stack);
        }
        return false;
    }

    /** True when {@code other} lies behind {@code self} relative to the motion {@code v}. */
    private static boolean isBehind(AbstractMinecart self, AbstractMinecart other, Vec3 v) {
        return (other.getX() - self.getX()) * v.x + (other.getZ() - self.getZ()) * v.z < 0.0;
    }

    /** True when {@code h} pulled this item type out of {@code furnace} (so it must not go straight back in). */
    private static boolean isPulledFrom(OOHopperMinecart h, AbstractMinecart furnace, ItemStack stack) {
        return furnace.getUUID().equals(h.getLastPulledFrom()) && stack.getItem() == h.getLastPulledItem();
    }

    /** Destination slot in a furnace cart for one item of this class (smeltables only), or -1. */
    private static int furnaceSlot(AbstractMinecart cart, ItemStack stack, Cls cls) {
        OOFurnaceMinecart f = (OOFurnaceMinecart) cart;
        if (cls == Cls.SMELTABLE) {
            int slot = f.getSlotsForFace(Direction.UP)[0];
            return hasRoom(f, slot, stack) && f.canPlaceItemThroughFace(slot, stack, Direction.UP) ? slot : -1;
        }
        // The furnace cart takes no fuel (motion is the fuel): only smeltables go in
        return -1;
    }

    /** Empty slot, or the same item+tags below min(stack max, container max). */
    private static boolean hasRoom(Container c, int slot, ItemStack stack) {
        ItemStack cur = c.getItem(slot);
        if (cur.isEmpty()) return true;
        return ItemStack.isSameItemSameTags(cur, stack)
                && cur.getCount() < Math.min(cur.getMaxStackSize(), c.getMaxStackSize());
    }

    /** Merge first, then the first empty slot; -1 when full. */
    private static int containerSlot(Container c, ItemStack stack) {
        int size = c.getContainerSize();
        int firstEmpty = -1;
        for (int i = 0; i < size; i++) {
            ItemStack cur = c.getItem(i);
            if (cur.isEmpty()) {
                if (firstEmpty < 0 && c.canPlaceItem(i, stack)) firstEmpty = i;
            } else if (ItemStack.isSameItemSameTags(cur, stack)
                    && cur.getCount() < Math.min(cur.getMaxStackSize(), c.getMaxStackSize())
                    && c.canPlaceItem(i, stack)) {
                return i;
            }
        }
        return firstEmpty;
    }

    /** True when a container-type cart (the hopper itself) has room for one of {@code stack}. */
    static boolean hasContainerRoom(Container c, ItemStack stack) {
        return containerSlot(c, stack) >= 0;
    }

    // ── Transaction ────────────────────────────────────────────────────

    private static boolean usable(AbstractMinecart src, AbstractMinecart dst) {
        return dst.isAlive() && !dst.isRemoved() && !CrashHandler.isDoomed(dst) && dst.level() == src.level();
    }

    /**
     * Moves exactly one item from {@code srcCart}'s slot into {@code dst}, or changes nothing.
     * {@code cls} is how the stack was classified (it picks the furnace slot). Every removed item
     * is either committed or restored, never voided and never duplicated.
     */
    public static boolean move(AbstractMinecart srcCart, int srcSlot, ItemStack expected,
                               AbstractMinecart dst, Cls cls) {
        if (!(srcCart instanceof Container src) || expected.isEmpty()) return false;
        if (!usable(srcCart, dst) || !srcCart.isAlive() || srcCart.isRemoved()) return false;
        if (dst instanceof BlastFurnaceMinecartEntity bf) {
            return moveToBf(src, srcCart, srcSlot, expected, bf);
        }
        if (dst instanceof OORideableMinecart rc) {
            return moveToCargo(src, srcCart, srcSlot, expected, rc);
        }

        if (dst instanceof OOFurnaceMinecart && srcCart instanceof OOHopperMinecart sh
                && isPulledFrom(sh, dst, expected)) {
            return false;
        }

        int dSlot;
        if (dst instanceof OOFurnaceMinecart) {
            dSlot = furnaceSlot(dst, expected, cls);
        } else if (dst instanceof OOChestMinecart || dst instanceof OOHopperMinecart) {
            dSlot = containerSlot((Container) dst, expected);
        } else {
            dSlot = -1;
        }
        if (dSlot < 0) return false;

        ItemStack probe = expected.copy();
        probe.setCount(1);
        ItemStack taken = src.removeItem(srcSlot, 1);
        if (taken.isEmpty()) return false;
        if (!ItemStack.isSameItemSameTags(taken, probe)) {
            restore(src, srcCart, srcSlot, taken);
            src.setChanged();
            return false;
        }

        Container dc = (Container) dst;
        ItemStack cur = dc.getItem(dSlot);
        boolean committed;
        if (cur.isEmpty()) {
            dc.setItem(dSlot, taken);
            committed = true;
        } else if (ItemStack.isSameItemSameTags(cur, taken)
                && cur.getCount() < Math.min(cur.getMaxStackSize(), dc.getMaxStackSize())) {
            cur.grow(1);
            committed = true;
        } else {
            committed = false;
        }
        if (!committed) {
            restore(src, srcCart, srcSlot, taken);
            src.setChanged();
            return false;
        }
        dc.setChanged();
        src.setChanged();

        if (dst instanceof OOHopperMinecart dh) {
            long now = dst.level().getGameTime();
            dh.setLogisticsNextTick(Math.max(dh.getLogisticsNextTick(),
                    now + MinecartOverhaulConfig.LOGISTICS_INTERVAL.get()));
            if (srcCart instanceof OOHopperMinecart) {
                // src is behind dst relative to src's motion exactly when dst lies ahead of src
                boolean fromBehind = isBehind(dst, srcCart, srcCart.getDeltaMovement());
                dh.setLastReceived(srcCart.getUUID(), probe.getItem(), fromBehind);
            }
        }
        return true;
    }

    /**
     * One raw item from a container cart into a cargo hold: the slot is validated against the hold first, the item
     * is taken, checked against what was expected, inserted exactly once, and otherwise put back in its slot.
     */
    private static boolean moveToCargo(Container src, AbstractMinecart srcCart, int srcSlot, ItemStack expected,
                                       OORideableMinecart dst) {
        if (!CargoRules.enabled()) return false;
        CargoHold hold = dst.getCargo();
        if (!hold.canInsertItem(expected)) return false;
        ItemStack probe = expected.copy();
        probe.setCount(1);
        ItemStack taken = src.removeItem(srcSlot, 1);
        if (taken.isEmpty()) return false;
        if (!ItemStack.isSameItemSameTags(taken, probe) || hold.insertItems(taken.getItem(), 1) != 1) {
            restore(src, srcCart, srcSlot, taken);
            src.setChanged();
            return false;
        }
        dst.cargoChanged();
        src.setChanged();
        return true;
    }

    /**
     * One raw item out of a cargo cart's hold into a hopper cart's container (the hopper pull), or nothing changes.
     * On any failure the hold is put back exactly as it was; nothing is ever dropped.
     */
    public static boolean moveFromCargo(AbstractMinecart srcCart, AbstractMinecart dst) {
        if (!(srcCart instanceof OORideableMinecart rs) || !CargoRules.enabled()) return false;
        if (!usable(srcCart, dst) || !srcCart.isAlive() || srcCart.isRemoved()) return false;
        CargoHold hold = rs.getCargo();
        Item item = hold.item();
        if (hold.kind() != CargoKind.SOLID || item == null || hold.amount() <= 0) return false;
        ItemStack probe = new ItemStack(item);
        if (!(dst instanceof OOHopperMinecart dh)) return false;
        int dSlot = containerSlot(dh, probe);
        if (dSlot < 0) return false;

        CargoHold backup = new CargoHold();
        backup.copyFrom(hold);
        if (hold.removeItems(1) != 1) {
            hold.copyFrom(backup);
            return false;
        }
        boolean committed;
        ItemStack cur = dh.getItem(dSlot);
        if (cur.isEmpty()) {
            dh.setItem(dSlot, new ItemStack(item));
            committed = true;
        } else if (ItemStack.isSameItemSameTags(cur, probe)
                && cur.getCount() < Math.min(cur.getMaxStackSize(), dh.getMaxStackSize())) {
            cur.grow(1);
            committed = true;
        } else {
            committed = false;
        }
        if (committed) dh.setChanged();
        if (!committed) {
            hold.copyFrom(backup);
        }
        rs.cargoChanged();
        if (!committed) return false;
        stampReceiver(dst);
        return true;
    }

    /** A hopper cart that just received an item is not allowed to hand anything on until the logistics interval has passed. */
    private static void stampReceiver(AbstractMinecart dst) {
        long next = dst.level().getGameTime() + MinecartOverhaulConfig.LOGISTICS_INTERVAL.get();
        if (dst instanceof OOHopperMinecart dh) {
            dh.setLogisticsNextTick(Math.max(dh.getLogisticsNextTick(), next));
        }
    }

    /** Fuel into a Blast Furnace cart: committed only when the cart reports it consumed exactly one. */
    private static boolean moveToBf(Container src, AbstractMinecart srcCart, int srcSlot, ItemStack expected,
                                    BlastFurnaceMinecartEntity bf) {
        if (!bf.canAcceptAutoFuel(expected)) return false;
        ItemStack probe = expected.copy();
        probe.setCount(1);
        ItemStack taken = src.removeItem(srcSlot, 1);
        if (taken.isEmpty()) return false;
        if (!ItemStack.isSameItemSameTags(taken, probe)) {
            restore(src, srcCart, srcSlot, taken);
            src.setChanged();
            return false;
        }
        if (bf.consumeFuelAuto(taken) != 1) {
            restore(src, srcCart, srcSlot, taken);
            src.setChanged();
            return false;
        }
        src.setChanged();
        return true;
    }

    /** Puts a taken item back: same slot (merge), else any free slot, else drops it at the cart. */
    private static void restore(Container src, AbstractMinecart srcCart, int slot, ItemStack taken) {
        if (taken.isEmpty()) return;
        ItemStack cur = src.getItem(slot);
        if (cur.isEmpty()) {
            src.setItem(slot, taken);
            return;
        }
        if (ItemStack.isSameItemSameTags(cur, taken)
                && cur.getCount() + taken.getCount() <= Math.min(cur.getMaxStackSize(), src.getMaxStackSize())) {
            cur.grow(taken.getCount());
            return;
        }
        for (int i = 0; i < src.getContainerSize(); i++) {
            if (src.getItem(i).isEmpty() && src.canPlaceItem(i, taken)) {
                src.setItem(i, taken);
                return;
            }
        }
        srcCart.spawnAtLocation(taken);
    }
}
