package com.temog.notminelegacy.overdueoverhauls.minecart;

import com.temog.notminelegacy.overdueoverhauls.minecart.entity.BlastFurnaceMinecartEntity;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOChestMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOFurnaceMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOHopperMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOTNTMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOSpawnerMinecart;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OOCommandBlockMinecart;

import net.minecraft.world.Container;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Per-cart mass system.  Each minecart type has a unique base tare weight,
 * and container carts gain additional mass from their cargo.
 * <p>
 * Used by {@link GravityCoordinator}, {@link TrainManager}, and
 * {@link DirectionController} wherever train weight affects physics.
 * <p>
 * <b>Base tare values</b> (1.0 = empty rideable minecart):
 * <table>
 *   <tr><td>Non-running BF cart</td><td>6.0</td><td>heaviest — cold blast furnace</td></tr>
 *   <tr><td>Running BF cart</td><td>3.0</td><td>lighter when fueled</td></tr>
 *   <tr><td>Loaded furnace cart</td><td>5.0</td><td>items in container — heaviest dead weight</td></tr>
 *   <tr><td>TNT cart</td><td>4.0</td><td>packed explosives</td></tr>
 *   <tr><td>Idle furnace cart</td><td>3.5</td><td>cold empty engine</td></tr>
 *   <tr><td>Running furnace cart</td><td>2.0</td><td>fueled smelting apparatus</td></tr>
 *   <tr><td>Command block cart</td><td>3.0</td><td>tech machinery</td></tr>
 *   <tr><td>Spawner cart</td><td>3.0</td><td>magical cage</td></tr>
 *   <tr><td>Chest cart</td><td>2.5</td><td>reinforced storage</td></tr>
 *   <tr><td>Hopper cart</td><td>2.0</td><td>collection mechanism</td></tr>
 *   <tr><td>Rideable cart</td><td>1.0</td><td>lightest — bare frame</td></tr>
 *   <tr><td>Unknown/vanilla</td><td>1.5</td><td>default for unrecognised carts</td></tr>
 * </table>
 */
public final class CartMass {

    private CartMass() {}

    // ─── Base tare weights ─────────────────────────────────────────────

    private static final double TARE_RIDEABLE      = 1.0;
    private static final double TARE_HOPPER        = 2.0;
    private static final double TARE_CHEST         = 2.5;
    private static final double TARE_COMMAND_BLOCK  = 3.0;
    private static final double TARE_SPAWNER       = 3.0;
    private static final double TARE_FURNACE_RUNNING = 2.0;
    private static final double TARE_FURNACE_LOADED  = 5.0;
    private static final double TARE_FURNACE_IDLE    = 3.5;
    private static final double TARE_TNT             = 4.0;
    private static final double TARE_BF_RUNNING      = 3.0;
    private static final double TARE_BF_IDLE         = 6.0;
    private static final double TARE_UNKNOWN       = 1.5;

    /**
     * Mass contribution per filled item slot in a container cart.
     * A full chest (27 slots × 64 items) → 27 × 64 × 0.002 = 3.456 extra mass.
     */
    private static final double CARGO_MASS_PER_ITEM = 0.002;

    // ─── Public API ────────────────────────────────────────────────────

    /**
     * Compute the total mass of a single cart (base tare + cargo).
     */
    public static double getCartMass(AbstractMinecart cart) {
        double base = getBaseTare(cart);
        double cargo = getCargoMass(cart);
        return base + cargo;
    }

    /**
     * Compute the combined mass of an entire train.
     */
    public static double getTrainMass(List<AbstractMinecart> train) {
        double total = 0;
        for (AbstractMinecart cart : train) {
            total += getCartMass(cart);
        }
        return Math.max(total, TARE_RIDEABLE);
    }

    /**
     * Compute the combined mass of a train from a single cart reference.
     */
    public static double getTrainMass(AbstractMinecart cart) {
        return getTrainMass(TrainManager.getTrainCarts(cart));
    }

    // ─── Internals ─────────────────────────────────────────────────────

    private static double getBaseTare(AbstractMinecart cart) {
        if (cart instanceof BlastFurnaceMinecartEntity bf) {
            return bf.isFueled() ? TARE_BF_RUNNING : TARE_BF_IDLE;
        }
        if (cart instanceof OOTNTMinecart)          return TARE_TNT;
        if (cart instanceof OOFurnaceMinecart fm) {
            if (fm.isPushFueled()) return TARE_FURNACE_RUNNING;
            return fm.isEmpty() ? TARE_FURNACE_IDLE : TARE_FURNACE_LOADED;
        }
        if (cart instanceof OOCommandBlockMinecart) return TARE_COMMAND_BLOCK;
        if (cart instanceof OOSpawnerMinecart)      return TARE_SPAWNER;
        if (cart instanceof OOChestMinecart)        return TARE_CHEST;
        if (cart instanceof OOHopperMinecart)       return TARE_HOPPER;
        if (cart instanceof OORideableMinecart)     return TARE_RIDEABLE;
        return TARE_UNKNOWN;
    }

    /**
     * Sum mass from every occupied item slot.  Each item in a container
     * adds {@link #CARGO_MASS_PER_ITEM} to the cart's total.
     */
    private static double getCargoMass(AbstractMinecart cart) {
        if (!(cart instanceof Container container)) return 0;
        double mass = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty()) {
                mass += stack.getCount() * CARGO_MASS_PER_ITEM;
            }
        }
        return mass;
    }
}
