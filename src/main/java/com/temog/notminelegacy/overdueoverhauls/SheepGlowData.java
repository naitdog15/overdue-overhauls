package com.temog.notminelegacy.overdueoverhauls;

import net.minecraft.network.syncher.EntityDataAccessor;

/**
 * Holds the {@link net.minecraft.network.syncher.SynchedEntityData} accessor
 * for the "glowing wool" state on sheep, applied via glow ink sac interaction
 * in {@link com.temog.notminelegacy.overdueoverhauls.events.GlowInkSacHandler}.
 * <p>
 * The accessor is allocated by
 * {@link com.temog.notminelegacy.mixin.common.SheepGlowDataMixin} (which
 * calls {@code SynchedEntityData.defineId} inside the mixin class so the ID
 * is registered during Sheep's own static initialization, avoiding the
 * "defineId called from wrong class" crash).
 */
public final class SheepGlowData {

    /**
     * Synced boolean data accessor for "is this sheep's wool glowing?"
     * <p>
     * Assigned by {@code SheepGlowDataMixin} at class-load time;
     * read/written by the glow-ink-sac handler, soap handler, and renderer.
     */
    public static volatile EntityDataAccessor<Boolean> GLOWING;

    /** NBT key used for disk persistence of the glowing state. */
    public static final String NBT_KEY = "TemogGlowingWool";

    private SheepGlowData() {}
}
