package com.temog.notminelegacy.overdueoverhauls.minecart.physics;

import com.temog.notminelegacy.overdueoverhauls.minecart.TrainManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.util.*;

/**
 * Bridges the implicit linked-list train model in {@link TrainManager}
 * with the new physics parameter system.
 * <p>
 * Profile ID and modifiers are synced to <b>every</b> cart in the train
 * so that splits, merges, and lead-cart destruction do not lose data.
 * The authoritative copy is read via a fallback scan: lead first, then
 * each cart in order.
 * <p>
 * Usage:  {@code TrainPhysicsParams params = TrainPhysicsManager.getParams(cart);}
 */
public final class TrainPhysicsManager {

    private TrainPhysicsManager() {}

    private static final Logger LOGGER = LoggerFactory.getLogger("OO_PhysicsMgr");

    // ── NBT keys (synced onto every cart in the train) ─────────────────
    private static final String KEY_PROFILE_ID  = "OO_PhysicsProfile";
    private static final String KEY_MODIFIERS   = "OO_PhysicsModifiers";

    // ── Per-tick cache ─────────────────────────────────────────────────
    // Cleared at the start of each server tick (or lazily invalidated).
    // Key = lead cart UUID.
    private static final Map<UUID, CachedParams> CACHE = new HashMap<>();
    private static long lastCacheTickId = -1;

    private record CachedParams(TrainPhysicsParams params, long tickId) {}

    // ── Public API ─────────────────────────────────────────────────────

    /**
     * Get the effective physics parameters for the train containing this
     * cart.  Computes and caches on first access per tick.
     *
     * @return effective params, never null (falls back to defaults for solo carts)
     */
    public static TrainPhysicsParams getParams(AbstractMinecart cart) {
        if (cart.level().isClientSide()) return fallbackParams(cart);

        List<AbstractMinecart> train = TrainManager.getTrainCarts(cart);
        AbstractMinecart lead = train.get(0);
        UUID leadId = lead.getUUID();

        long currentTick = cart.level().getGameTime();
        // Invalidate stale cache
        if (currentTick != lastCacheTickId) {
            CACHE.clear();
            lastCacheTickId = currentTick;
        }

        CachedParams cached = CACHE.get(leadId);
        if (cached != null && cached.tickId == currentTick) {
            return cached.params;
        }

        TrainPhysicsParams params = computeParams(lead, train);
        CACHE.put(leadId, new CachedParams(params, currentTick));
        return params;
    }

    /**
     * Force recomputation of physics params for this train.
     * Call after link changes, cargo changes, or profile/modifier updates.
     */
    public static void invalidate(AbstractMinecart anyCartInTrain) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(anyCartInTrain);
        if (!train.isEmpty()) {
            CACHE.remove(train.get(0).getUUID());
        }
    }

    /** Clear all cached params (called on server shutdown / dimension unload). */
    public static void clearCache() {
        CACHE.clear();
    }

    // ── Profile / modifier persistence ─────────────────────────────────

    /**
     * Get the profile ID for this train.
     * Checks lead first, then scans all carts (fallback for lead loss/split).
     * If found on a non-lead cart, syncs it onto the whole train.
     */
    public static String getProfileId(AbstractMinecart lead) {
        return getProfileIdFromTrain(List.of(lead));
    }

    /** Multi-cart overload: scan the ordered train list. */
    static String getProfileIdFromTrain(List<AbstractMinecart> train) {
        // First pass: find the first cart that has the key
        for (AbstractMinecart cart : train) {
            CompoundTag data = cart.getPersistentData();
            if (data.contains(KEY_PROFILE_ID)) {
                String id = data.getString(KEY_PROFILE_ID);
                // Sync onto all other carts in the train
                syncProfileId(train, id);
                return id;
            }
        }
        return TrainPhysicsRegistry.DEFAULT_PROFILE_ID;
    }

    /** Set the profile ID on every cart in the train. Invalidates cache. */
    public static void setProfileId(AbstractMinecart anyCart, String profileId) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(anyCart);
        syncProfileId(train, profileId);
        if (!train.isEmpty()) CACHE.remove(train.get(0).getUUID());
    }

    /**
     * Get modifiers for this train.
     * Checks lead first, then scans all carts.
     */
    public static TrainPhysicsModifiers getModifiers(AbstractMinecart lead) {
        return getModifiersFromTrain(List.of(lead));
    }

    /** Multi-cart overload: scan the ordered train list. */
    static TrainPhysicsModifiers getModifiersFromTrain(List<AbstractMinecart> train) {
        for (AbstractMinecart cart : train) {
            CompoundTag data = cart.getPersistentData();
            if (data.contains(KEY_MODIFIERS)) {
                TrainPhysicsModifiers mods = TrainPhysicsModifiers.load(data.getCompound(KEY_MODIFIERS));
                syncModifiers(train, mods);
                return mods;
            }
        }
        return new TrainPhysicsModifiers();
    }

    /** Set modifiers on every cart in the train. Invalidates cache. */
    public static void setModifiers(AbstractMinecart anyCart, TrainPhysicsModifiers modifiers) {
        List<AbstractMinecart> train = TrainManager.getTrainCarts(anyCart);
        syncModifiers(train, modifiers);
        if (!train.isEmpty()) CACHE.remove(train.get(0).getUUID());
    }

    // ── Sync helpers ───────────────────────────────────────────────────

    private static void syncProfileId(List<AbstractMinecart> train, String profileId) {
        for (AbstractMinecart cart : train) {
            CompoundTag data = cart.getPersistentData();
            // Only write if value differs (avoids per-tick NBT mutation in steady state)
            if (!profileId.equals(data.getString(KEY_PROFILE_ID))) {
                data.putString(KEY_PROFILE_ID, profileId);
            }
        }
    }

    private static void syncModifiers(List<AbstractMinecart> train, TrainPhysicsModifiers modifiers) {
        // Pre-compute the tag once (or null for default) to avoid per-cart allocation
        CompoundTag newTag = modifiers.isDefault() ? null : modifiers.save();
        for (AbstractMinecart cart : train) {
            CompoundTag data = cart.getPersistentData();
            if (newTag == null) {
                // Default modifiers — remove tag only if still present
                if (data.contains(KEY_MODIFIERS)) {
                    data.remove(KEY_MODIFIERS);
                }
            } else {
                // Non-default — only write if tag differs from what's stored
                if (!data.contains(KEY_MODIFIERS) || !newTag.equals(data.getCompound(KEY_MODIFIERS))) {
                    data.put(KEY_MODIFIERS, newTag);
                }
            }
        }
    }

    // ── Internal ───────────────────────────────────────────────────────

    private static TrainPhysicsParams computeParams(AbstractMinecart lead,
                                                    List<AbstractMinecart> train) {
        String profileId = getProfileIdFromTrain(train);
        TrainPhysicsProfile profile = TrainPhysicsRegistry.get(profileId);
        TrainPhysicsModifiers modifiers = getModifiersFromTrain(train);
        TrainPhysicsState state = TrainPhysicsState.aggregate(train, profile);
        return TrainPhysicsParams.compute(profile, state, modifiers);
    }

    /** Fallback for client-side or solo carts with no train data. */
    private static TrainPhysicsParams fallbackParams(AbstractMinecart cart) {
        TrainPhysicsProfile profile = TrainPhysicsRegistry.get(TrainPhysicsRegistry.DEFAULT_PROFILE_ID);
        TrainPhysicsState state = TrainPhysicsState.aggregate(List.of(cart), profile);
        return TrainPhysicsParams.compute(profile, state, null);
    }
}
