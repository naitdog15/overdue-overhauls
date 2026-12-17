package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.CrashHandler;
import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Raw items falling into the open top of a cart. Server only, called from {@link CargoTick}.
 * <p>
 * The mouth is the cart's interior footprint (inset {@value #WALL_INSET} from the hitbox) from the interior floor
 * up to the cart top plus {@value #MOUTH_HEIGHT_ABOVE_TOP}. Items are tested in the cart's own frame: the swept
 * segment from where the item was to where it is, against where the cart was and is, so a moving cart keeps up
 * and a fast fall cannot tunnel through the mouth. Items are taken whatever their pickup delay (droppers and
 * thrown items work) except "never pick up". An item lying on the rail under the cart is below the interior floor
 * and is never taken, riders never block (only item entities are looked at). An item above the cart top with a
 * solid block between it and the open top is never taken (see {@link #behindBlock}).
 */
public final class CargoIntake {

    /** Gap between the cart's hitbox wall and the interior footprint. */
    public static final double WALL_INSET = 0.1;
    /** Interior floor above the cart's feet. An item lying on a rail has its bottom about 0.06 above them. */
    public static final double INTERIOR_FLOOR = 0.125;
    /** How far above the cart top an item still counts as falling in (items fall at most about 1.96 blocks per tick). */
    public static final double MOUTH_HEIGHT_ABOVE_TOP = 2.0;
    /** Vanilla's "never pick up" marker. */
    private static final int NEVER_PICK_UP = 32767;
    /** Below this a stored previous position is believed (a fresh entity has none and reads as the origin). */
    private static final double MAX_SWEEP = 4.0;
    /** The query reaches this far below the cart so an item that fell past the floor this tick is still seen. */
    private static final double QUERY_BELOW = 2.5;

    private CargoIntake() {}

    public static void tick(OORideableMinecart cart) {
        Level level = cart.level();
        if (level.isClientSide || !CargoRules.enabled()) return;
        CargoHold hold = cart.getCargo();
        if (hold.kind().isFluid() || hold.amount() >= CargoHold.MAX_ITEMS) return;
        if (CrashHandler.isDoomed(cart)) return;
        int interval = MinecartOverhaulConfig.CARGO_INTAKE_INTERVAL.get();
        if (interval > 1 && (level.getGameTime() + cart.getId()) % interval != 0) return;

        double hw = cart.getBbWidth() / 2.0 - WALL_INSET;
        double top = cart.getBbHeight() + MOUTH_HEIGHT_ABOVE_TOP;
        double minX = Math.min(cart.getX(), cart.xOld) - hw - 0.25;
        double maxX = Math.max(cart.getX(), cart.xOld) + hw + 0.25;
        double minZ = Math.min(cart.getZ(), cart.zOld) - hw - 0.25;
        double maxZ = Math.max(cart.getZ(), cart.zOld) + hw + 0.25;
        double minY = Math.min(cart.getY(), cart.yOld) - QUERY_BELOW;
        double maxY = Math.max(cart.getY(), cart.yOld) + top + 0.5;
        List<ItemEntity> items = level.getEntitiesOfClass(ItemEntity.class, new AABB(minX, minY, minZ, maxX, maxY, maxZ),
                e -> e.isAlive() && !e.isRemoved());
        if (items.isEmpty()) return;

        // The mouth in the cart's frame: the reference point of an item is its bottom centre.
        AABB mouth = new AABB(-hw, INTERIOR_FLOOR, -hw, hw, top, hw);
        boolean changed = false;
        for (ItemEntity e : items) {
            ItemStack stack = e.getItem();
            if (!hold.canInsertItem(stack)) continue;
            if (!inMouth(cart, e, mouth)) continue;
            if (behindBlock(cart, e)) continue;
            if (neverPickUp(e)) continue;
            int count = stack.getCount();
            int accepted = hold.insertItems(stack.getItem(), count);
            if (accepted <= 0) continue;
            changed = true;
            if (accepted >= count) {
                e.discard();
            } else {
                ItemStack rest = stack.copy();
                rest.setCount(count - accepted);
                e.setItem(rest);
            }
            if (hold.amount() >= CargoHold.MAX_ITEMS) break;
        }
        if (changed) {
            cart.cargoChanged();
            level.playSound(null, cart.getX(), cart.getY(), cart.getZ(), SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL,
                    0.2F, 1.0F + (level.random.nextFloat() - level.random.nextFloat()) * 0.4F);
        }
    }

    /** True when the item is now in the mouth, or its path this tick crossed it (cart frame, y gate on the item's bottom). */
    static boolean inMouth(OORideableMinecart cart, ItemEntity e, AABB mouth) {
        Vec3 end = new Vec3(e.getX() - cart.getX(), e.getY() - cart.getY(), e.getZ() - cart.getZ());
        if (mouth.contains(end)) return true;
        Vec3 start = new Vec3(e.xo - cart.xOld, e.yo - cart.yOld, e.zo - cart.zOld);
        if (start.distanceToSqr(end) > MAX_SWEEP * MAX_SWEEP) return false;
        return mouth.contains(start) || mouth.clip(start, end).isPresent();
    }

    /**
     * True when the item hangs above the cart top with a solid block between it and the open top: ore lying on a
     * roof, a floor or in a bridged water channel over the rail must not be pulled through the block. An item whose
     * bottom is within the cart's own height is already inside (or beside) the hold and is never tested.
     */
    private static boolean behindBlock(OORideableMinecart cart, ItemEntity e) {
        double cartTop = cart.getY() + cart.getBbHeight();
        if (e.getY() <= cartTop) return false;
        // Resting items are tested by the same clip, starting a hair below the item so a block it stands on counts;
        // an item resting on the cart's own hitbox has no block under it and is not "behind" anything.
        Level level = cart.level();
        return level.clip(new ClipContext(e.position().add(0.0, -0.02, 0.0), new Vec3(e.getX(), cartTop, e.getZ()),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, e)).getType() != HitResult.Type.MISS;
    }

    /** Pickup delay 32767 marks an item that must never be collected; the field has no getter, so read the NBT. */
    private static boolean neverPickUp(ItemEntity e) {
        if (!e.hasPickUpDelay()) return false;
        CompoundTag tag = e.saveWithoutId(new CompoundTag());
        return tag.getShort("PickupDelay") == NEVER_PICK_UP;
    }
}
