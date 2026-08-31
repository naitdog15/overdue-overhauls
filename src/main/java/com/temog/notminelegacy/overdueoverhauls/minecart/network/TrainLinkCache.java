package com.temog.notminelegacy.overdueoverhauls.minecart.network;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Client-side cache of minecart link data, populated by
 * {@link MinecartNetwork.LinkSyncPacket LinkSyncPacket}.
 * <p>
 * Maps each cart's entity ID to the entity ID of its back-linked partner.
 * The renderer reads from this cache instead of {@code getPersistentData()},
 * which is not synced to the client.
 */
public final class TrainLinkCache {

    private TrainLinkCache() {}

    /** Cart entity ID → back-linked cart entity ID. */
    private static final Map<Integer, Integer> BACK_LINKS = new ConcurrentHashMap<>();

    /** Set or clear the back link for a cart. Pass {@code -1} to clear. */
    public static void setBackLink(int entityId, int backEntityId) {
        if (backEntityId < 0) {
            BACK_LINKS.remove(entityId);
        } else {
            BACK_LINKS.put(entityId, backEntityId);
        }
    }

    /** @return the entity ID of the back-linked cart, or {@code -1} if none. */
    public static int getBackLink(int entityId) {
        return BACK_LINKS.getOrDefault(entityId, -1);
    }

    /**
     * Derive the front-linked cart from the back-link map.
     * If some other cart X has {@code backLink == entityId}, then X is in
     * front of entityId.
     *
     * @return the entity ID of the front-linked cart, or {@code -1} if none.
     */
    public static int getFrontLink(int entityId) {
        for (Map.Entry<Integer, Integer> entry : BACK_LINKS.entrySet()) {
            if (entry.getValue() == entityId) {
                return entry.getKey();
            }
        }
        return -1;
    }

    /** Remove all entries that reference this entity (as front or back). */
    public static void removeEntity(int entityId) {
        BACK_LINKS.remove(entityId);
        BACK_LINKS.values().removeIf(v -> v == entityId);
    }

    public static void clear() {
        BACK_LINKS.clear();
    }
}
