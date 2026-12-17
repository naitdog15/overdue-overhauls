package com.temog.notminelegacy.overdueoverhauls.minecart.cargo;

import org.jetbrains.annotations.Nullable;

/**
 * What a cart's cargo hold currently contains. One kind at a time; the kind is fixed until the hold is empty.
 * The ordinal is the synced byte, so the order must never change.
 */
public enum CargoKind {
    NONE("none"),
    SOLID("solid"),
    WATER("water"),
    LAVA("lava"),
    POWDER_SNOW("powder_snow");

    private final String id;

    CargoKind(String id) {
        this.id = id;
    }

    /** The NBT / debug name ("none", "solid", "water", "lava", "powder_snow"). */
    public String id() {
        return id;
    }

    public boolean isFluid() {
        return this == WATER || this == LAVA || this == POWDER_SNOW;
    }

    /** Kind for an NBT name, or null when unknown. */
    @Nullable
    public static CargoKind byId(@Nullable String id) {
        if (id == null) return null;
        for (CargoKind k : values()) {
            if (k.id.equals(id)) return k;
        }
        return null;
    }

    /** Kind for a synced ordinal, NONE when out of range. */
    public static CargoKind byOrdinal(int ordinal) {
        CargoKind[] all = values();
        return ordinal >= 0 && ordinal < all.length ? all[ordinal] : NONE;
    }
}
