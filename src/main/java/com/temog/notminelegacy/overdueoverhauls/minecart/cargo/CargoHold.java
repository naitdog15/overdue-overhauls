package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import com.temog.notminelegacy.overdueoverhauls.minecart.MinecartOverhaulConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;
import org.jetbrains.annotations.Nullable;

/**
 * What a minecart carries: raw items piled in the open top, or one cauldron-style fluid. Plain data with no level
 * reference and no client imports; the cart owns one and keeps the synced bytes in step with it.
 * <p>
 * Rules: one kind at a time, and the kind is fixed until the hold is empty.
 * <ul>
 *   <li>SOLID: one tagged item identity, 0..{@value #MAX_ITEMS} items, {@value #ITEMS_PER_LEVEL} per render state (4 states).</li>
 *   <li>WATER / POWDER_SNOW: 0..{@value #MAX_FLUID_LEVELS} levels (cauldron levels).</li>
 *   <li>LAVA: full ({@value #MAX_FLUID_LEVELS}) or empty only.</li>
 * </ul>
 */
public final class CargoHold {

    public static final int ITEMS_PER_LEVEL = 8;
    public static final int MAX_ITEMS = 32;
    public static final int MAX_FLUID_LEVELS = 3;

    /** NBT format version written under the {@code OOCargo} key. */
    private static final int NBT_VERSION = 1;

    private CargoKind kind = CargoKind.NONE;
    @Nullable
    private Item item;
    private int amount;

    public CargoKind kind() {
        return kind;
    }

    /** The carried item (SOLID only), else null. */
    @Nullable
    public Item item() {
        return item;
    }

    /** SOLID: items 0..32. Fluids: levels 0..3. */
    public int amount() {
        return amount;
    }

    public boolean isEmpty() {
        return kind == CargoKind.NONE;
    }

    /** SOLID: {@code ceil(n / 8)}, 0..4. Fluids: the level, 0..3. */
    public int renderState() {
        if (kind == CargoKind.SOLID) return (amount + ITEMS_PER_LEVEL - 1) / ITEMS_PER_LEVEL;
        return kind.isFluid() ? amount : 0;
    }

    public void clear() {
        kind = CargoKind.NONE;
        item = null;
        amount = 0;
    }

    public void copyFrom(CargoHold other) {
        kind = other.kind;
        item = other.item;
        amount = other.amount;
    }

    // ─── Solids ────────────────────────────────────────────────────────

    /** Room for more items of this identity (or any, when empty), ignoring the stack's count. */
    private boolean acceptsItem(Item candidate) {
        if (kind == CargoKind.NONE) return true;
        return kind == CargoKind.SOLID && item == candidate && amount < MAX_ITEMS;
    }

    /** True when at least one item of this stack would fit: a plain tagged stack, same identity, with room. */
    public boolean canInsertItem(ItemStack stack) {
        return CargoRules.isCargoItem(stack) && acceptsItem(stack.getItem());
    }

    /** Adds up to {@code count} items and returns how many were accepted (0 when refused). */
    public int insertItems(Item candidate, int count) {
        if (count <= 0 || !CargoRules.isCargoItem(candidate) || !acceptsItem(candidate)) return 0;
        int accepted = Math.min(count, MAX_ITEMS - amount);
        kind = CargoKind.SOLID;
        item = candidate;
        amount += accepted;
        return accepted;
    }

    /** Removes up to {@code count} items and returns how many were removed. */
    public int removeItems(int count) {
        if (kind != CargoKind.SOLID || count <= 0) return 0;
        int removed = Math.min(count, amount);
        amount -= removed;
        if (amount <= 0) clear();
        return removed;
    }

    /** Items that lower the render state by exactly one: {@code ((n - 1) % 8) + 1}, 0 when not SOLID. */
    public int takeLevelItems() {
        if (kind != CargoKind.SOLID || amount <= 0) return 0;
        return ((amount - 1) % ITEMS_PER_LEVEL) + 1;
    }

    // ─── Fluids ────────────────────────────────────────────────────────

    /**
     * True when this many levels of the fluid fit now. Kinds never mix; lava only ever goes in as a full
     * {@value #MAX_FLUID_LEVELS} levels into an empty hold.
     */
    public boolean canAddFluid(CargoKind fluid, int levels) {
        if (!fluid.isFluid() || levels <= 0) return false;
        if (fluid == CargoKind.LAVA) return kind == CargoKind.NONE && levels == MAX_FLUID_LEVELS;
        if (kind != CargoKind.NONE && kind != fluid) return false;
        return amount + levels <= MAX_FLUID_LEVELS;
    }

    /** Adds the levels when {@link #canAddFluid} allows it; returns whether anything changed. */
    public boolean addFluid(CargoKind fluid, int levels) {
        if (!canAddFluid(fluid, levels)) return false;
        kind = fluid;
        item = null;
        amount += levels;
        return true;
    }

    /** Removes up to {@code levels} levels and returns how many were removed. A lava hold only empties whole. */
    public int removeFluid(int levels) {
        if (!kind.isFluid() || levels <= 0) return 0;
        int removed = kind == CargoKind.LAVA ? (levels >= amount ? amount : 0) : Math.min(levels, amount);
        amount -= removed;
        if (amount <= 0) clear();
        return removed;
    }

    // ─── Weight and gauge ──────────────────────────────────────────────

    /** Extra cart mass: SOLID {@code renderState * massPerSolidLevel}; fluids {@code levels * per-level}; empty 0. */
    public double mass() {
        try {
            return switch (kind) {
                case SOLID -> renderState() * MinecartOverhaulConfig.CARGO_MASS_SOLID_LEVEL.get();
                case WATER -> amount * MinecartOverhaulConfig.CARGO_MASS_WATER_LEVEL.get();
                case POWDER_SNOW -> amount * MinecartOverhaulConfig.CARGO_MASS_POWDER_SNOW_LEVEL.get();
                case LAVA -> amount * MinecartOverhaulConfig.CARGO_MASS_LAVA_LEVEL.get();
                case NONE -> 0.0;
            };
        } catch (IllegalStateException notLoaded) {
            return 0.0;
        }
    }

    /** Detector rail gauge: fluids 0/5/10/15; solids 0/4/8/12/15 (the render state out of 4). */
    public int comparatorSignal() {
        if (kind == CargoKind.SOLID) return (15 * renderState() + 3) / 4;
        if (kind.isFluid()) return (15 * amount + 2) / 3;
        return 0;
    }

    // ─── NBT ───────────────────────────────────────────────────────────

    /** An empty tag for an empty hold; otherwise {@code {v:1, kind, item?, n}}. */
    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        if (kind == CargoKind.NONE) return tag;
        tag.putInt("v", NBT_VERSION);
        tag.putString("kind", kind.id());
        if (kind == CargoKind.SOLID && item != null) {
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(item);
            if (key != null) tag.putString("item", key.toString());
        }
        tag.putInt("n", amount);
        return tag;
    }

    /**
     * Reads a hold from NBT without ever throwing: an unknown kind, an unregistered or missing item, a count of
     * zero or less all load as empty; a count over the limit is clamped; lava that is not full loads as full
     * lava when it has anything in it.
     */
    public static CargoHold load(@Nullable CompoundTag tag) {
        CargoHold hold = new CargoHold();
        if (tag == null || tag.isEmpty()) return hold;
        if (!tag.contains("kind", Tag.TAG_STRING) || !tag.contains("n", Tag.TAG_ANY_NUMERIC)) return hold;
        CargoKind k = CargoKind.byId(tag.getString("kind"));
        if (k == null || k == CargoKind.NONE) return hold;
        int n = tag.getInt("n");
        if (n <= 0) return hold;
        if (k == CargoKind.SOLID) {
            Item it = lookupItem(tag.getString("item"));
            if (it == null) return hold;
            hold.kind = k;
            hold.item = it;
            hold.amount = Math.min(n, MAX_ITEMS);
        } else {
            hold.kind = k;
            hold.amount = k == CargoKind.LAVA ? MAX_FLUID_LEVELS : Math.min(n, MAX_FLUID_LEVELS);
        }
        return hold;
    }

    // ─── Synced form (three values the cart keeps in SynchedEntityData) ─

    public byte syncedKind() {
        return (byte) kind.ordinal();
    }

    public byte syncedAmount() {
        return (byte) amount;
    }

    /** The registry id of the carried item, "" when none. */
    public String syncedItem() {
        if (kind != CargoKind.SOLID || item == null) return "";
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(item);
        return key == null ? "" : key.toString();
    }

    /** Rebuilds a hold from the three synced values, tolerating anything the wire could carry. */
    public static CargoHold fromSynced(int kindOrdinal, int amount, @Nullable String itemId) {
        CargoHold hold = new CargoHold();
        CargoKind k = CargoKind.byOrdinal(kindOrdinal);
        if (k == CargoKind.NONE || amount <= 0) return hold;
        if (k == CargoKind.SOLID) {
            Item it = lookupItem(itemId);
            if (it == null) return hold;
            hold.kind = k;
            hold.item = it;
            hold.amount = Math.min(amount, MAX_ITEMS);
        } else {
            hold.kind = k;
            hold.amount = Math.min(amount, MAX_FLUID_LEVELS);
        }
        return hold;
    }

    @Nullable
    private static Item lookupItem(@Nullable String id) {
        if (id == null || id.isEmpty()) return null;
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null || !ForgeRegistries.ITEMS.containsKey(key)) return null;
        Item it = ForgeRegistries.ITEMS.getValue(key);
        return it == null || it == Items.AIR ? null : it;
    }
}
