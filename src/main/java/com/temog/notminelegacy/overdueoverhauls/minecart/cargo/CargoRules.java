package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import com.temog.notminelegacy.overdueoverhauls.minecart.entity.OORideableMinecart;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Rules shared by every cargo package: the accepted-item tag, the kill switch and the "can this cart take it" gate.
 * <p>
 * {@code cargo.enabled=false} restores the plain minecart exactly: no intake, no interaction, no render, no mass
 * term, no logistics, no hooks. A cart that already holds cargo keeps its NBT but behaves as empty.
 */
public final class CargoRules {

    private CargoRules() {}

    /** Items a cart will take: raw iron/copper/gold plus anything in {@code forge:raw_materials}. */
    public static final TagKey<Item> TAG = TagKey.create(Registries.ITEM,
            new ResourceLocation("overdueoverhauls", "wagon_cargo"));

    /** The kill switch (config {@code minecartOverhaul.cargo.enabled}). A config that is not loaded yet reads as on. */
    public static boolean enabled() {
        try {
            return MinecartOverhaulConfig.CARGO_ENABLED.get();
        } catch (IllegalStateException notLoaded) {
            return true;
        }
    }

    /** True for a plain (no NBT) stack of an item in {@link #TAG}. */
    public static boolean isCargoItem(ItemStack stack) {
        return !stack.isEmpty() && !stack.hasTag() && stack.is(TAG);
    }

    /** True for an item in {@link #TAG}; used where only the registry item is known. */
    public static boolean isCargoItem(Item item) {
        return isCargoItem(new ItemStack(item));
    }

    /** Whether the client draws this cart's cargo: the kill switch is on and the hold shows at least one render state. */
    public static boolean shouldRender(OORideableMinecart cart) {
        return enabled() && cart.getCargo().renderState() > 0;
    }

    /** Kill switch plus hold rules: whether this cart would take one more of this stack right now. */
    public static boolean canInsert(OORideableMinecart cart, ItemStack stack) {
        return enabled() && cart.getCargo().canInsertItem(stack);
    }
}
