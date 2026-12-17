package com.temog.notminelegacy.overdueoverhauls.compat;

import net.minecraftforge.fml.ModList;

public final class NekomasFixedCompat {

    public static final String MOD_ID = "nekomasfixed";

    private static Boolean loaded;

    private NekomasFixedCompat() {}

    public static boolean isLoaded() {
        if (loaded == null) {
            loaded = ModList.get() != null && ModList.get().isLoaded(MOD_ID);
        }
        return loaded;
    }
}
